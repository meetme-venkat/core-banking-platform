package com.corebanking.transfer.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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

/** Transfer events reach Kafka keyed by transferId and match the published contracts. */
class TransferEventsIntegrationTest extends IntegrationTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonSchemaFactory FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    private static final SchemaValidatorsConfig CONFIG = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();

    @Autowired MockMvc mvc;

    private String transfer(UUID party, UUID from, UUID to, long amount) throws Exception {
        var r = mvc.perform(post("/api/v1/transfers").with(Tokens.customer(party, "transfers:write"))
                .header("Idempotency-Key", "ev-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"debitAccountId\":\"" + from + "\",\"creditAccountId\":\"" + to + "\",\"amountMinor\":" + amount
                        + ",\"currency\":\"GBP\"}")).andReturn();
        return JSON.readTree(r.getResponse().getContentAsString()).get("transferId").asText();
    }

    @Test
    void completedAndRejectedTransfersEmitValidEvents() throws Exception {
        UUID party = UUID.randomUUID();
        UUID from = FAKE.account(party, "ACTIVE", "GBP", 1_000);
        UUID to = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 0);
        String ok = transfer(party, from, to, 400);
        String nsf = transfer(party, from, to, 5_000);

        List<JsonNode> okEvents = consume(ok, 2, Duration.ofSeconds(30));
        assertThat(okEvents).extracting(e -> e.get("eventType").asText()).containsExactly("TransferRequested", "TransferCompleted");
        List<JsonNode> nsfEvents = consume(nsf, 2, Duration.ofSeconds(30));
        assertThat(nsfEvents).extracting(e -> e.get("eventType").asText()).containsExactly("TransferRequested", "TransferFailed");
        assertThat(nsfEvents.get(1).get("payload").get("failureCode").asText()).isEqualTo("TRANSFER_INSUFFICIENT_FUNDS");
        assertThat(nsfEvents.get(1).get("payload").get("posted").asBoolean()).isFalse();
        for (JsonNode e : concat(okEvents, nsfEvents)) {
            assertThat(validate(e)).as(e.toString()).isEmpty();
        }
        assertThat(okEvents.get(1).get("aggregateVersion").asLong()).isGreaterThan(okEvents.get(0).get("aggregateVersion").asLong());
    }

    private static List<JsonNode> concat(List<JsonNode> a, List<JsonNode> b) {
        List<JsonNode> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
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
            c.subscribe(List.of("banking.transfer.events.v1"));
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
        schema("contracts/transfer/" + event.get("eventType").asText() + ".v1.json").validate(event.get("payload"))
                .forEach(m -> errors.add("payload: " + m.getMessage()));
        return errors;
    }

    private static com.networknt.schema.JsonSchema schema(String resource) throws Exception {
        try (InputStream in = TransferEventsIntegrationTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return FACTORY.getSchema(JSON.readTree(in), CONFIG);
        }
    }
}
