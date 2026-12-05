package com.fincore.invest;

import java.util.Random;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Simulated live prices: a small random step for every instrument every few seconds. */
@Component
@ConditionalOnProperty(name = "fincore.market.feed-enabled", havingValue = "true", matchIfMissing = true)
public class PriceFeed {
    private final MarketService market;
    private final Random rnd = new Random();

    public PriceFeed(MarketService market) { this.market = market; }

    @Scheduled(fixedDelayString = "${fincore.market.feed-interval-ms:4000}", initialDelay = 4000)
    public void tick() {
        market.tick(rnd);
    }
}
