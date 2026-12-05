package com.fincore.events;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Kafka mode: the relay publishes outbox rows to {@code payments.events}, keyed by account id
 * so one account's events stay ordered within a partition. The consumer retries 3 times and
 * then sends the record to {@code payments.events.DLT}.
 */
@Configuration
@ConditionalOnProperty(name = "fincore.events.mode", havingValue = "kafka")
public class KafkaEvents {
    public static final String TOPIC = "payments.events";
    public static final String DLT = TOPIC + ".DLT";

    @Bean
    NewTopic paymentsTopic() { return TopicBuilder.name(TOPIC).partitions(6).replicas(1).build(); }

    @Bean
    NewTopic paymentsDlt() { return TopicBuilder.name(DLT).partitions(1).replicas(1).build(); }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (rec, ex) -> new org.apache.kafka.common.TopicPartition(DLT, 0));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(500L, 3));
    }

    @Component
    @ConditionalOnProperty(name = "fincore.events.mode", havingValue = "kafka")
    public static class Publisher implements EventPublisher {
        private final KafkaTemplate<String, String> template;

        public Publisher(KafkaTemplate<String, String> template) { this.template = template; }

        @Override
        public void publish(EventEnvelope e) throws Exception {
            ProducerRecord<String, String> rec = new ProducerRecord<>(TOPIC, e.aggregateId(), e.payload());
            rec.headers().add("eventId", e.id().toString().getBytes(StandardCharsets.UTF_8));
            rec.headers().add("eventType", e.type().getBytes(StandardCharsets.UTF_8));
            if (e.correlationId() != null) rec.headers().add("correlationId", e.correlationId().getBytes(StandardCharsets.UTF_8));
            template.send(rec).get(10, TimeUnit.SECONDS); // relay marks published only after the broker acks
        }

        @Override
        public String mode() { return "kafka"; }
    }

    @Component
    @ConditionalOnProperty(name = "fincore.events.mode", havingValue = "kafka")
    public static class Consumer {
        private final EventDispatcher dispatcher;

        public Consumer(EventDispatcher dispatcher) { this.dispatcher = dispatcher; }

        @KafkaListener(topics = TOPIC, groupId = "fincore-handlers")
        public void onMessage(ConsumerRecord<String, String> rec) {
            String cid = header(rec, "correlationId");
            if (cid != null) MDC.put("cid", cid);
            try {
                dispatcher.dispatch(new EventEnvelope(UUID.fromString(header(rec, "eventId")), rec.key(),
                        header(rec, "eventType"), rec.value(), cid));
            } finally {
                MDC.remove("cid");
            }
        }

        private static String header(ConsumerRecord<String, String> rec, String name) {
            Header h = rec.headers().lastHeader(name);
            return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
        }
    }

}
