package com.corebanking.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class PiiRulesTest {

    final ObjectMapper mapper = new ObjectMapper();

    ObjectNode schemaWith(String field, ObjectNode prop) {
        ObjectNode s = mapper.createObjectNode();
        s.putObject("properties").set(field, prop);
        return s;
    }

    @Test
    void personalDataFieldIsRejected() {
        ObjectNode s = schemaWith("customerEmail", mapper.createObjectNode().put("type", "string").put("x-pii", "none"));
        assertThat(PiiRules.violations(s)).anyMatch(m -> m.contains("personal or secret"));
    }

    @Test
    void clearAccountNumberIsRejected() {
        ObjectNode s = schemaWith("accountNumber", mapper.createObjectNode().put("type", "string").put("x-pii", "masked"));
        assertThat(PiiRules.violations(s)).anyMatch(m -> m.contains("maskedAccountNumber"));
    }

    @Test
    void unclassifiedFieldIsRejected() {
        ObjectNode s = schemaWith("reference", mapper.createObjectNode().put("type", "string"));
        assertThat(PiiRules.violations(s)).anyMatch(m -> m.contains("x-pii"));
    }

    @Test
    void maskedFieldWithoutMaskPatternIsRejected() {
        ObjectNode s = schemaWith("maskedAccountNumber", mapper.createObjectNode().put("type", "string").put("x-pii", "masked"));
        assertThat(PiiRules.violations(s)).anyMatch(m -> m.contains("pattern"));
    }

    @Test
    void realAccountCreatedSchemaPasses() {
        assertThat(PiiRules.violations(EventValidator.read(Path.of("schemas/account/AccountCreated.v1.json")))).isEmpty();
    }
}
