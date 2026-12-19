package com.corebanking.rca.validate;

import java.util.regex.Pattern;

/** Masks customer-identifying values before evidence reaches a model, and detects any that slip into a report. */
public final class Pii {

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern IBAN = Pattern.compile("\\b[A-Z]{2}\\d{2}[A-Z0-9]{11,30}\\b");
    /** 8+ digit runs: account numbers, card numbers, sort-code+account. Sequence numbers in logs are masked too. */
    private static final Pattern LONG_DIGITS = Pattern.compile("(?<![\\w-])\\d{8,19}(?![\\w-])");
    private static final Pattern NAME_FIELD = Pattern.compile("(?i)(\"?(?:holderName|fullName|name|email|phone|dateOfBirth)\"?\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^,\\s}]+)");

    private Pii() {
    }

    public static String mask(String s) {
        if (s == null) {
            return null;
        }
        String m = EMAIL.matcher(s).replaceAll("<email>");
        m = IBAN.matcher(m).replaceAll("<iban>");
        m = NAME_FIELD.matcher(m).replaceAll("$1<redacted>");
        return LONG_DIGITS.matcher(m).replaceAll("<number>");
    }

    public static boolean containsPii(String s) {
        return s != null && (EMAIL.matcher(s).find() || IBAN.matcher(s).find() || LONG_DIGITS.matcher(s).find());
    }
}
