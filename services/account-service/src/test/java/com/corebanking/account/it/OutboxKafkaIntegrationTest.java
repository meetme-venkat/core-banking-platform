package com.corebanking.account.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** The outbox reaches Kafka, every event matches the published contract, and a broker outage loses nothing. */
@ExtendWith(OutputCaptureExtension.class)
class OutboxKafkaIntegrationTest extends IntegrationTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonSchemaFactory FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    private static final SchemaValidatorsConfig CONFIG = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    private JsonNode call(String path, UUID party, String scope, String body) throws Exception {
        var req = post(path).header("Idempotency-Key", "k-" + UUID.randomUUID());
        req = party != null ? req.with(Tokens.customer(party, scope)) : req.with(Tokens.operator(scope));
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        MvcResult r = mvc.perform(req).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isBetween(200, 201);
        return JSON.readTree(r.getResponse().getContentAsString());
    }

    private String openAccount(UUID party) throws Exception {
        return call("/api/v1/accounts", party, "accounts:write",
                "{\"partyId\":\"" + party + "\",\"accountType\":\"SAVINGS\",\"currency\":\"INR\"}").get("accountId").asText();
    }

    @Test
    void everyLifecycleEventIsPublishedInOrderAndMatchesItsContract(CapturedOutput output) throws Exception {
        UUID party = UUID.randomUUID();
        JsonNode opened = call("/api/v1/accounts", party, "accounts:write",
                "{\"partyId\":\"" + party + "\",\"accountType\":\"CURRENT\",\"currency\":\"GBP\"}");
        String id = opened.get("accountId").asText();
        call("/api/v1/accounts/" + id + "/activate", null, "accounts:manage", null);
        call("/api/v1/accounts/" + id + "/block", null, "accounts:manage", "{\"reasonCode\":\"FRAUD_SUSPECTED\"}");
        call("/api/v1/accounts/" + id + "/unblock", null, "accounts:manage", null);
        call("/api/v1/accounts/" + id + "/close", null, "accounts:manage", "{\"reasonCode\":\"CUSTOMER_REQUEST\"}");

        List<ConsumerRecord<String, String>> records = consume(id, 5, Duration.ofSeconds(30));
        assertThat(records).extracting(r -> eventType(r.value()))
                .containsExactly("AccountCreated", "AccountActivated", "AccountBlocked", "AccountUnblocked", "AccountClosed");
        long lastVersion = 0;
        for (ConsumerRecord<String, String> r : records) {
            assertThat(r.key()).isEqualTo(id);
            JsonNode event = JSON.readTree(r.value());
            assertThat(validate(event)).as(r.value()).isEmpty();
            assertThat(event.get("aggregateVersion").asLong()).isGreaterThan(lastVersion);
            lastVersion = event.get("aggregateVersion").asLong();
            assertThat(r.value()).doesNotContain(opened.get("accountNumber").asText());
        }

        // PII: the full account number never appears in logs
        assertThat(output.getAll()).doesNotContain(opened.get("accountNumber").asText());
        assertThat(output.getAll()).contains(opened.get("maskedAccountNumber").asText());
    }

    @Test
    void brokerOutageDelaysButNeverLosesEvents() throws Exception {
        var docker = KAFKA.getDockerClient();
        docker.pauseContainerCmd(KAFKA.getContainerId()).exec();
        List<String> ids = new ArrayList<>();
        try {
            for (int i = 0; i < 3; i++) {
                ids.add(openAccount(UUID.randomUUID())); // the API keeps working: the outbox decouples it from Kafka
            }
            Thread.sleep(7_000);
            int pending = jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND aggregate_id IN (:ids)")
                    .param("ids", ids.stream().map(UUID::fromString).toList()).query(Integer.class).single();
            assertThat(pending).isEqualTo(3);
        } finally {
            docker.unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }
        // Delivery is at-least-once: a send that timed out during the outage can still land, then the relay
        // retries it. Nothing is lost, and every copy carries the same eventId so consumers dedupe (inbox, ADR-003).
        for (String id : ids) {
            List<ConsumerRecord<String, String>> got = consume(id, 1, Duration.ofSeconds(60));
            assertThat(got).isNotEmpty();
            assertThat(got.stream().map(r -> eventId(r.value())).distinct()).hasSize(1);
        }
        int stillPending = jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND aggregate_id IN (:ids)")
                .param("ids", ids.stream().map(UUID::fromString).toList()).query(Integer.class).single();
        assertThat(stillPending).isZero();
    }

    private List<ConsumerRecord<String, String>> consume(String key, int expected, Duration timeout) {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<ConsumerRecord<String, String>> out = new ArrayList<>();
        try (KafkaConsumer<String, String> c = new KafkaConsumer<>(props)) {
            c.subscribe(List.of("banking.account.events.v1"));
            long deadline = System.nanoTime() + timeout.toNanos();
            while (out.size() < expected && System.nanoTime() < deadline) {
                c.poll(Duration.ofMillis(500)).forEach(r -> {
                    if (key.equals(r.key())) {
                        out.add(r);
                    }
                });
            }
        }
        return out;
    }

    private static String eventId(String value) {
        try {
            return JSON.readTree(value).get("eventId").asText();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String eventType(String value) {
        try {
            return JSON.readTree(value).get("eventType").asText();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Set<String> validate(JsonNode event) {
        Set<String> errors = schema("contracts/envelope/EventEnvelope.v1.json").validate(event).stream()
                .map(m -> "envelope: " + m.getMessage()).collect(Collectors.toSet());
        String type = event.get("eventType").asText();
        schema("contracts/account/" + type + ".v" + event.get("eventVersion").asInt() + ".json")
                .validate(event.get("payload")).forEach(m -> errors.add("payload: " + m.getMessage()));
        return errors;
    }

    private static JsonSchema schema(String resource) {
        try (InputStream in = OutboxKafkaIntegrationTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return FACTORY.getSchema(JSON.readTree(in), CONFIG);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
