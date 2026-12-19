package com.corebanking.ledger.domain;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PostingRulesTest {

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    private void rejects(ErrorCode code, String key, String ccy, List<Leg> legs) {
        assertThatThrownBy(() -> PostingRules.validate(key, ccy, legs))
                .isInstanceOfSatisfying(DomainException.class, e -> org.assertj.core.api.Assertions.assertThat(e.code()).isEqualTo(code));
    }

    @Test
    void balancedTwoLegPostingIsValid() {
        assertThatCode(() -> PostingRules.validate("t-1", "GBP",
                List.of(new Leg(a, Side.DEBIT, 1000, "GBP"), new Leg(b, Side.CREDIT, 1000, "GBP")))).doesNotThrowAnyException();
    }

    @Test
    void multiLegBalancedIsValid() {
        UUID fee = UUID.randomUUID();
        assertThatCode(() -> PostingRules.validate("t-2", "GBP", List.of(new Leg(a, Side.DEBIT, 1050, "GBP"),
                new Leg(b, Side.CREDIT, 1000, "GBP"), new Leg(fee, Side.CREDIT, 50, "GBP")))).doesNotThrowAnyException();
    }

    @Test
    void rejectsBrokenPostings() {
        rejects(ErrorCode.POSTING_UNBALANCED, "k", "GBP", List.of(new Leg(a, Side.DEBIT, 1000, "GBP"), new Leg(b, Side.CREDIT, 999, "GBP")));
        rejects(ErrorCode.POSTING_INVALID, "k", "GBP", List.of(new Leg(a, Side.DEBIT, 1000, "GBP")));
        rejects(ErrorCode.POSTING_INVALID, "k", "GBP", List.of(new Leg(a, Side.DEBIT, 0, "GBP"), new Leg(b, Side.CREDIT, 0, "GBP")));
        rejects(ErrorCode.POSTING_INVALID, "k", "GBP", List.of(new Leg(a, Side.DEBIT, -5, "GBP"), new Leg(b, Side.CREDIT, -5, "GBP")));
        rejects(ErrorCode.POSTING_INVALID, "k", "GBP", List.of(new Leg(a, Side.DEBIT, 10, "GBP"), new Leg(b, Side.CREDIT, 10, "EUR")));
        rejects(ErrorCode.POSTING_INVALID, "k", "GBP", List.of(new Leg(a, Side.DEBIT, 10, "GBP"), new Leg(a, Side.CREDIT, 10, "GBP")));
        rejects(ErrorCode.POSTING_INVALID, "bad key!", "GBP", List.of(new Leg(a, Side.DEBIT, 10, "GBP"), new Leg(b, Side.CREDIT, 10, "GBP")));
        rejects(ErrorCode.POSTING_INVALID, "k", "gbp", List.of(new Leg(a, Side.DEBIT, 10, "gbp"), new Leg(b, Side.CREDIT, 10, "gbp")));
        rejects(ErrorCode.POSTING_INVALID, "k", "GBP", List.of(new Leg(a, Side.DEBIT, Long.MAX_VALUE, "GBP"),
                new Leg(b, Side.DEBIT, 1, "GBP"), new Leg(b, Side.CREDIT, 1, "GBP")));
    }
}
