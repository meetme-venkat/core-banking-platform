package com.corebanking.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Proves the checker catches each kind of breaking change, so a green build means something. */
class CompatibilityCheckerTest {

    final JsonNode base = EventValidator.read(Path.of("schemas/transfer/TransferCompleted.v1.json"));

    ObjectNode copy() {
        return base.deepCopy();
    }

    @Test
    void identicalSchemaIsCompatible() {
        assertThat(CompatibilityChecker.breakingChanges(base, copy())).isEmpty();
    }

    @Test
    void addingAnOptionalFieldIsCompatible() {
        ObjectNode s = copy();
        ((ObjectNode) s.get("properties")).set("channel", new ObjectMapper().createObjectNode().put("type", "string").put("x-pii", "none"));
        assertThat(CompatibilityChecker.breakingChanges(base, s)).isEmpty();
    }

    @Test
    void removingAFieldBreaks() {
        ObjectNode s = copy();
        ((ObjectNode) s.get("properties")).remove("postingId");
        assertThat(CompatibilityChecker.breakingChanges(base, s)).anyMatch(m -> m.contains("'postingId' removed"));
    }

    @Test
    void addingARequiredFieldBreaks() {
        ObjectNode s = copy();
        ((ObjectNode) s.get("properties")).set("channel", new ObjectMapper().createObjectNode().put("type", "string"));
        ((ArrayNode) s.get("required")).add("channel");
        assertThat(CompatibilityChecker.breakingChanges(base, s)).anyMatch(m -> m.contains("new required field 'channel'"));
    }

    @Test
    void changingATypeBreaks() {
        ObjectNode s = copy();
        ((ObjectNode) s.at("/properties/amount/properties/amountMinor")).put("type", "number");
        assertThat(CompatibilityChecker.breakingChanges(base, s)).anyMatch(m -> m.contains("amountMinor: type changed"));
    }

    @Test
    void tighteningAConstraintBreaks() {
        JsonNode risk = EventValidator.read(Path.of("schemas/risk/RiskDecisionMade.v1.json"));
        ObjectNode s = risk.deepCopy();
        ((ObjectNode) s.at("/properties/policyVersion")).put("maxLength", 8);
        assertThat(CompatibilityChecker.breakingChanges(risk, s)).anyMatch(m -> m.contains("maxLength tightened"));
    }

    @Test
    void removingAnEnumValueBreaks() {
        JsonNode risk = EventValidator.read(Path.of("schemas/risk/RiskDecisionMade.v1.json"));
        ObjectNode s = risk.deepCopy();
        ArrayNode values = (ArrayNode) s.at("/properties/decision/enum");
        values.remove(1); // REVIEW
        assertThat(CompatibilityChecker.breakingChanges(risk, s)).anyMatch(m -> m.contains("enum value 'REVIEW' removed"));
    }

    @Test
    void bumpingTheVersionInPlaceIsRejected() {
        ObjectNode s = copy();
        s.put("x-event-version", 2);
        assertThat(CompatibilityChecker.breakingChanges(base, s)).anyMatch(m -> m.contains("add a new file"));
    }
}
