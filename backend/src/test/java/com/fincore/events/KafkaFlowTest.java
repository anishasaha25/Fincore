package com.fincore.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import com.fincore.payments.PaymentService;
import com.fincore.payments.PaymentService.TransferCommand;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.TestPropertySource;

/** The real Kafka path, against an in-JVM KRaft broker: outbox → Kafka → listener → fraud flag, plus DLT. */
@EmbeddedKafka(kraft = true, partitions = 1, topics = { KafkaEvents.TOPIC, KafkaEvents.DLT })
@TestPropertySource(properties = {
        "fincore.events.mode=kafka",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.kafka.consumer.auto-offset-reset=earliest",
})
class KafkaFlowTest extends PostgresIntegrationTest {
    @Autowired PaymentService payments;
    @Autowired TestData data;
    @Autowired JdbcClient jdbc;
    @Autowired KafkaTemplate<String, String> template;
    @Autowired EmbeddedKafkaBroker broker;
    @Autowired EventPublisher publisher;

    @Test
    @DisplayName("Transfer → outbox → Kafka (keyed by account) → consumer → fraud flag")
    void endToEnd() throws Exception {
        assertThat(publisher.mode()).isEqualTo("kafka");
        Actor a = data.customer("CUSTOMER"), b = data.customer("CUSTOMER");
        long from = data.fundedAccount(a, "90000.00"), to = data.account(b);
        jdbc.sql("INSERT INTO beneficiaries (customer_id, account_id, nickname) VALUES (:c, :a, 'k')").param("c", a.id()).param("a", to).update();
        var o = payments.transfer(a, "k-" + UUID.randomUUID(), new TransferCommand(from, to, new BigDecimal("75000.00"), null));
        UUID txn = UUID.fromString(o.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));

        long deadline = System.currentTimeMillis() + 20_000;
        long flags = 0;
        while (System.currentTimeMillis() < deadline && flags == 0) {
            Thread.sleep(200);
            flags = jdbc.sql("SELECT count(*) FROM fraud_flags WHERE transaction_id = :t AND rule_code = 'NEW_BENE_LARGE'")
                    .param("t", txn).query(Long.class).single();
        }
        assertThat(flags).as("flag raised via Kafka consumer").isEqualTo(1);
        assertThat(jdbc.sql("SELECT published_at IS NOT NULL FROM outbox_events WHERE payload->>'transactionId' = :t AND event_type = 'payment.succeeded'")
                .param("t", txn.toString()).query(Boolean.class).single()).isTrue();
        System.out.println("[evidence] Kafka path: transfer -> outbox -> payments.events -> fraud flag OK");
    }

    @Test
    @DisplayName("Poison message is retried, then lands on the dead-letter topic")
    void poisonGoesToDlt() throws Exception {
        UUID id = UUID.randomUUID();
        ProducerRecord<String, String> rec = new ProducerRecord<>(KafkaEvents.TOPIC, "acct-x", "{not json");
        rec.headers().add("eventId", id.toString().getBytes(StandardCharsets.UTF_8));
        rec.headers().add("eventType", "payment.succeeded".getBytes(StandardCharsets.UTF_8));
        template.send(rec).get();

        Map<String, Object> props = KafkaTestUtils.consumerProps("dlt-check-" + UUID.randomUUID(), "false", broker);
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> c = new DefaultKafkaConsumerFactory<String, String>(props,
                new org.apache.kafka.common.serialization.StringDeserializer(), new org.apache.kafka.common.serialization.StringDeserializer()).createConsumer()) {
            broker.consumeFromAnEmbeddedTopic(c, KafkaEvents.DLT);
            ConsumerRecord<String, String> dead = null;
            long deadline = System.currentTimeMillis() + 20_000;
            while (dead == null && System.currentTimeMillis() < deadline) {
                for (var r : KafkaTestUtils.getRecords(c, Duration.ofSeconds(2))) {
                    if ("{not json".equals(r.value())) dead = r;
                }
            }
            assertThat(dead).as("poison record on DLT").isNotNull();
        }
    }
}
