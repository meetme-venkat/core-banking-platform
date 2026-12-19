package com.corebanking.ledger.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Posting and reversal events reach Kafka, match the contracts, and balance (debits = credits). */
class LedgerEventsIntegrationTest extends IntegrationTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonSchemaFactory FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    private static final SchemaValidatorsConfig CONFIG = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();

    @Autowired MockMvc mvc;

    private JsonNode call(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, String scope, String body) throws Exception {
        var r = mvc.perform(req.with(Tokens.service("ops-admin", scope)).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isBetween(200, 201);
        return JSON.readTree(r.getResponse().getContentAsString());
    }

    @Test
    void postingAndReversalEventsMatchContracts() throws Exception {
        UUID funding = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        call(put("/api/v1/accounts/" + funding), "ledger:admin", "{\"kind\":\"INTERNAL\",\"currency\":\"INR\"}");
        call(put("/api/v1/accounts/" + customer), "ledger:admin", "{\"kind\":\"CUSTOMER\",\"currency\":\"INR\"}");
        JsonNode posting = call(post("/api/v1/postings"), "ledger:post", "{\"postingKey\":\"ev-" + UUID.randomUUID()
                + "\",\"currency\":\"INR\",\"legs\":" + LedgerIntegrationTest.legs(funding, customer, 125_000, "INR") + "}");
        String postingId = posting.get("postingId").asText();
        JsonNode reversal = call(post("/api/v1/postings/" + postingId + "/reversals"), "ledger:admin",
                "{\"reversalKey\":\"evr-" + UUID.randomUUID() + "\",\"reasonCode\":\"POSTED_IN_ERROR\"}");

        List<JsonNode> events = consume(postingId, 3, Duration.ofSeconds(30));
        assertThat(events).extracting(e -> e.get("eventType").asText())
                .containsExactly("PostingRecorded", "PostingRecorded", "PostingReversed");
        for (JsonNode e : events) {
            assertThat(validate(e)).as(e.toString()).isEmpty();
        }
        JsonNode first = events.get(0).get("payload");
        assertThat(first.get("postingId").asText()).isEqualTo(postingId);
        assertThat(first.get("postingSequence").asLong()).isEqualTo(posting.get("postingSequence").asLong());
        JsonNode reversed = events.get(2).get("payload");
        assertThat(reversed.get("reversedPostingId").asText()).isEqualTo(postingId);
        assertThat(reversed.get("postingId").asText()).isEqualTo(reversal.get("postingId").asText());
    }

    private List<JsonNode> consume(String key, int expected, Duration timeout) throws Exception {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<JsonNode> out = new ArrayList<>();
        try (KafkaConsumer<String, String> c = new KafkaConsumer<>(props)) {
            c.subscribe(List.of("banking.ledger.events.v1"));
            long deadline = System.nanoTime() + timeout.toNanos();
            while (out.size() < expected && System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> r : c.poll(Duration.ofMillis(500))) {
                    if (key.equals(r.key())) {
                        out.add(JSON.readTree(r.value()));
                    }
                }
            }
        }
        return out;
    }

    private static List<String> validate(JsonNode event) throws Exception {
        List<String> errors = new ArrayList<>();
        schema("contracts/envelope/EventEnvelope.v1.json").validate(event).forEach(m -> errors.add("envelope: " + m.getMessage()));
        schema("contracts/ledger/" + event.get("eventType").asText() + ".v1.json").validate(event.get("payload"))
                .forEach(m -> errors.add("payload: " + m.getMessage()));
        if ("PostingRecorded".equals(event.get("eventType").asText())) {
            long debit = 0;
            long credit = 0;
            for (JsonNode leg : event.get("payload").get("entries")) {
                long amt = leg.get("amount").get("amountMinor").asLong();
                if ("DEBIT".equals(leg.get("side").asText())) {
                    debit += amt;
                } else {
                    credit += amt;
                }
            }
            if (debit != credit) {
                errors.add("semantic: debits " + debit + " != credits " + credit);
            }
        }
        return errors;
    }

    private static com.networknt.schema.JsonSchema schema(String resource) throws Exception {
        try (InputStream in = LedgerEventsIntegrationTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return FACTORY.getSchema(JSON.readTree(in), CONFIG);
        }
    }
}
