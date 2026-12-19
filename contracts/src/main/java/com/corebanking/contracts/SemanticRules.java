package com.corebanking.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Rules JSON Schema can't express. Each returns a readable violation. */
final class SemanticRules {

    private SemanticRules() {
    }

    static List<String> check(JsonNode event) {
        List<String> errors = new ArrayList<>();
        if ("PostingRecorded".equals(event.path("eventType").asText())) {
            errors.addAll(balanced(event.path("payload")));
        }
        return errors;
    }

    /** Ledger invariant 1: debits equal credits, every leg in the posting's currency. */
    private static List<String> balanced(JsonNode payload) {
        List<String> errors = new ArrayList<>();
        String currency = payload.path("currency").asText();
        Map<String, Long> totals = new HashMap<>();
        for (JsonNode leg : payload.path("entries")) {
            String legCurrency = leg.path("amount").path("currency").asText();
            if (!legCurrency.equals(currency)) {
                errors.add("payload: leg currency " + legCurrency + " differs from posting currency " + currency);
            }
            totals.merge(leg.path("side").asText(), leg.path("amount").path("amountMinor").asLong(), Math::addExact);
        }
        long debit = totals.getOrDefault("DEBIT", 0L);
        long credit = totals.getOrDefault("CREDIT", 0L);
        if (debit != credit) {
            errors.add("payload: debits " + debit + " != credits " + credit);
        }
        return errors;
    }
}
