package com.fincore.common;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.regex.Pattern;

/** Logback converter that masks e-mail addresses and long digit runs (account/phone numbers). */
public class PiiMaskingConverter extends MessageConverter {
    private static final Pattern EMAIL = Pattern.compile("([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+)");
    private static final Pattern DIGITS = Pattern.compile("\\b\\d{6,}(\\d{4})\\b");

    @Override
    public String convert(ILoggingEvent event) {
        return mask(super.convert(event));
    }

    public static String mask(String s) {
        if (s == null) return null;
        String out = EMAIL.matcher(s).replaceAll("$1***@$2");
        return DIGITS.matcher(out).replaceAll("******$1");
    }
}
