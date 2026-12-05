package com.fincore.banking;

import java.math.BigDecimal;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Defaults applied to accounts without an explicit account_limits row. */
@ConfigurationProperties(prefix = "fincore.banking")
public record BankingProperties(BigDecimal defaultDailyLimit, BigDecimal defaultPerTxnLimit, ZoneId businessZone) {
    public BankingProperties {
        if (defaultDailyLimit == null) defaultDailyLimit = new BigDecimal("200000.00");
        if (defaultPerTxnLimit == null) defaultPerTxnLimit = new BigDecimal("100000.00");
        if (businessZone == null) businessZone = ZoneId.of("Asia/Kolkata");
    }
}
