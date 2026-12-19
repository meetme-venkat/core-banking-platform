package com.corebanking.account.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class AccountTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    static Account fresh() {
        return Account.open(UUID.randomUUID(), AccountNumber.generate(new SecureRandom()), UUID.randomUUID(),
                AccountType.CURRENT, Currency.getInstance("GBP"), T0);
    }

    @Test
    void happyLifecycle() {
        Account a = fresh();
        assertThat(a.status()).isEqualTo(AccountStatus.PENDING_ACTIVATION);
        assertThat(a.activate(T0)).isEqualTo(AccountStatus.PENDING_ACTIVATION);
        assertThat(a.block(T0)).isEqualTo(AccountStatus.ACTIVE);
        assertThat(a.status().allowsDebits()).isFalse();
        assertThat(a.unblock(T0)).isEqualTo(AccountStatus.BLOCKED);
        Instant later = T0.plusSeconds(60);
        a.close(later);
        assertThat(a.status()).isEqualTo(AccountStatus.CLOSED);
        assertThat(a.closedAt()).isEqualTo(later);
    }

    static Stream<Arguments> invalid() {
        Consumer<Account> none = a -> { };
        Consumer<Account> activate = a -> a.activate(T0);
        Consumer<Account> block = a -> { a.activate(T0); a.block(T0); };
        Consumer<Account> close = a -> { a.activate(T0); a.close(T0); };
        return Stream.of(
                Arguments.of("block pending", none, (Consumer<Account>) a -> a.block(T0)),
                Arguments.of("close pending", none, (Consumer<Account>) a -> a.close(T0)),
                Arguments.of("unblock active", activate, (Consumer<Account>) a -> a.unblock(T0)),
                Arguments.of("activate active", activate, (Consumer<Account>) a -> a.activate(T0)),
                Arguments.of("activate blocked", block, (Consumer<Account>) a -> a.activate(T0)),
                Arguments.of("block closed", close, (Consumer<Account>) a -> a.block(T0)),
                Arguments.of("activate closed", close, (Consumer<Account>) a -> a.activate(T0)),
                Arguments.of("close closed", close, (Consumer<Account>) a -> a.close(T0)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalid")
    void invalidTransitionsAreRejectedAndLeaveStateUnchanged(String name, Consumer<Account> setup, Consumer<Account> action) {
        Account a = fresh();
        setup.accept(a);
        AccountStatus before = a.status();
        assertThatThrownBy(() -> action.accept(a))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.ACCOUNT_STATE_TRANSITION_INVALID));
        assertThat(a.status()).isEqualTo(before);
    }
}
