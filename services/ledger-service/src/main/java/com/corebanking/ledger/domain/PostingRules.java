package com.corebanking.ledger.domain;

import java.util.List;
import java.util.regex.Pattern;

/** Ledger invariant 1 in code: checked before anything touches the database (the database checks again). */
public final class PostingRules {

    public static final int MAX_LEGS = 50;
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private PostingRules() {
    }

    public static void validate(String postingKey, String currency, List<Leg> legs) {
        if (postingKey == null || !KEY.matcher(postingKey).matches()) {
            throw new DomainException(ErrorCode.POSTING_INVALID, "postingKey must be 1-64 characters [A-Za-z0-9._:-]");
        }
        if (currency == null || !CURRENCY.matcher(currency).matches()) {
            throw new DomainException(ErrorCode.POSTING_INVALID, "currency must be ISO 4217");
        }
        if (legs == null || legs.size() < 2 || legs.size() > MAX_LEGS) {
            throw new DomainException(ErrorCode.POSTING_INVALID, "a posting needs 2 to " + MAX_LEGS + " legs");
        }
        long debits = 0;
        long credits = 0;
        for (Leg leg : legs) {
            if (leg.accountId() == null || leg.side() == null) {
                throw new DomainException(ErrorCode.POSTING_INVALID, "every leg needs accountId and side");
            }
            if (leg.amountMinor() <= 0) {
                throw new DomainException(ErrorCode.POSTING_INVALID, "leg amounts must be positive");
            }
            if (!currency.equals(leg.currency())) {
                throw new DomainException(ErrorCode.POSTING_INVALID, "every leg must be in the posting currency " + currency);
            }
            try {
                if (leg.side() == Side.DEBIT) {
                    debits = Math.addExact(debits, leg.amountMinor());
                } else {
                    credits = Math.addExact(credits, leg.amountMinor());
                }
            } catch (ArithmeticException e) {
                throw new DomainException(ErrorCode.POSTING_INVALID, "amounts overflow");
            }
        }
        if (debits != credits) {
            throw new DomainException(ErrorCode.POSTING_UNBALANCED, "debits " + debits + " != credits " + credits);
        }
        if (legs.stream().map(Leg::accountId).distinct().count() < 2) {
            throw new DomainException(ErrorCode.POSTING_INVALID, "a posting must move money between at least two accounts");
        }
    }
}
