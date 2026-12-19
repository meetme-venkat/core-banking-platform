package com.corebanking.account.domain;

import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * Immutable, sensitive business identifier: 12 digits, the last one a Luhn check digit.
 * {@link #toString()} is masked on purpose so the full number can't leak into logs by accident.
 */
public final class AccountNumber {

    private static final String PREFIX = "40";
    private final String value;

    private AccountNumber(String value) {
        this.value = value;
    }

    public static AccountNumber of(String value) {
        if (value == null || !value.matches("\\d{12}") || !luhnValid(value)) {
            throw new IllegalArgumentException("Not a valid account number");
        }
        return new AccountNumber(value);
    }

    public static AccountNumber generate(RandomGenerator random) {
        StringBuilder digits = new StringBuilder(PREFIX);
        while (digits.length() < 11) {
            digits.append(random.nextInt(10));
        }
        digits.append(checkDigit(digits.toString()));
        return new AccountNumber(digits.toString());
    }

    /** The full number. Only for persistence and the owner's create response. */
    public String reveal() {
        return value;
    }

    public String masked() {
        return "********" + value.substring(value.length() - 4);
    }

    @Override
    public String toString() {
        return masked();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof AccountNumber other && other.value.equals(value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(value);
    }

    static int checkDigit(String payload) {
        int sum = 0;
        boolean dbl = true;
        for (int i = payload.length() - 1; i >= 0; i--) {
            int d = payload.charAt(i) - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            dbl = !dbl;
        }
        return (10 - sum % 10) % 10;
    }

    static boolean luhnValid(String number) {
        return checkDigit(number.substring(0, number.length() - 1)) == number.charAt(number.length() - 1) - '0';
    }
}
