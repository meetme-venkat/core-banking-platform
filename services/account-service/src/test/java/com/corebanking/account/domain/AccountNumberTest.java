package com.corebanking.account.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class AccountNumberTest {

    private final SecureRandom random = new SecureRandom();

    @RepeatedTest(200)
    void generatedNumbersAreTwelveDigitsWithPrefixAndValidCheckDigit() {
        AccountNumber n = AccountNumber.generate(random);
        assertThat(n.reveal()).matches("40\\d{10}");
        assertThat(AccountNumber.of(n.reveal())).isEqualTo(n);
    }

    @Test
    void toStringAndMaskedNeverShowMoreThanLastFour() {
        AccountNumber n = AccountNumber.generate(random);
        String last4 = n.reveal().substring(8);
        assertThat(n.masked()).isEqualTo("********" + last4);
        assertThat(n.toString()).doesNotContain(n.reveal().substring(0, 8));
    }

    @Test
    void rejectsBadCheckDigitAndWrongShape() {
        AccountNumber n = AccountNumber.generate(random);
        String raw = n.reveal();
        int last = raw.charAt(11) - '0';
        String broken = raw.substring(0, 11) + ((last + 1) % 10);
        assertThatThrownBy(() -> AccountNumber.of(broken)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> AccountNumber.of("12345")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> AccountNumber.of("41" + raw.substring(2))).isInstanceOf(RuntimeException.class);
    }
}
