package com.corebanking.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

class ContractsTest {

    static final Path ROOT = Path.of(".");
    final EventValidator validator = new EventValidator(ROOT);
    final Catalog catalog = Catalog.load(ROOT);

    static List<Path> files(String dir, String suffix) throws IOException {
        try (Stream<Path> s = Files.walk(ROOT.resolve(dir))) {
            return s.filter(p -> p.toString().endsWith(suffix)).sorted().toList();
        }
    }

    @TestFactory
    Stream<DynamicTest> everyPayloadSchemaIsValidAndNamedForItsEvent() throws IOException {
        return files("schemas", ".json").stream().filter(p -> !p.toString().contains("envelope")).map(p -> DynamicTest.dynamicTest(
                ROOT.relativize(p).toString(), () -> {
                    JsonNode s = EventValidator.read(p);
                    var meta = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
                            .getSchema(EventValidator.read(p)); // throws on malformed schema
                    assertThat(meta).isNotNull();
                    String file = p.getFileName().toString();
                    assertThat(file).isEqualTo(s.path("x-event-type").asText() + ".v" + s.path("x-event-version").asInt() + ".json");
                    assertThat(s.path("$schema").asText()).isEqualTo("https://json-schema.org/draft/2020-12/schema");
                    assertThat(s.path("additionalProperties").asBoolean(true)).as("payloads are closed").isFalse();
                    assertThat(s.path("$id").asText()).endsWith("/" + p.getParent().getFileName() + "/" + file);
                }));
    }

    @Test
    void catalogAndSchemaFilesMatchExactly() throws IOException {
        Set<String> onDisk = files("schemas", ".json").stream().map(p -> ROOT.relativize(p).toString().replace('\\', '/'))
                .filter(p -> !p.startsWith("schemas/envelope/")).collect(Collectors.toSet());
        Set<String> inCatalog = catalog.entries().stream().map(Catalog.Entry::schema).collect(Collectors.toSet());
        assertThat(inCatalog).isEqualTo(onDisk);
        for (Catalog.Entry e : catalog.entries()) {
            JsonNode s = EventValidator.read(ROOT.resolve(e.schema()));
            assertThat(e.topic()).matches("banking\\.[a-z]+\\.[a-z]+\\.v\\d+");
            assertThat(s.path("x-topic").asText()).isEqualTo(e.topic());
            assertThat(s.path("x-producer").asText()).isEqualTo(e.producer());
            assertThat(s.path("properties").has(e.partitionKey()) || e.partitionKey().equals("decisionId"))
                    .as(e.eventType() + " carries its partition key").isTrue();
        }
    }

    @TestFactory
    Stream<DynamicTest> everyValidExampleValidates() throws IOException {
        List<Path> examples = files("examples/valid", ".json");
        assertThat(examples).hasSize(catalog.entries().size());
        return examples.stream().map(p -> DynamicTest.dynamicTest(p.getFileName().toString(),
                () -> assertThat(validator.validate(EventValidator.read(p))).isEmpty()));
    }

    @TestFactory
    Stream<DynamicTest> everyInvalidExampleIsRejected() throws IOException {
        return files("examples/invalid", ".json").stream().map(p -> DynamicTest.dynamicTest(p.getFileName().toString(), () -> {
            JsonNode c = EventValidator.read(p);
            assertThat(validator.validate(c.get("event"))).as(c.path("reason").asText())
                    .anyMatch(m -> m.contains(c.path("expectMessageContaining").asText()));
        }));
    }

    @TestFactory
    Stream<DynamicTest> everySchemaFollowsPiiRules() throws IOException {
        return files("schemas", ".json").stream().map(p -> DynamicTest.dynamicTest(ROOT.relativize(p).toString(),
                () -> assertThat(PiiRules.violations(EventValidator.read(p))).isEmpty()));
    }

    @TestFactory
    Stream<DynamicTest> everySchemaIsBackwardCompatibleWithItsReleasedBaseline() throws IOException {
        return files("schemas", ".json").stream().map(p -> DynamicTest.dynamicTest(ROOT.relativize(p).toString(), () -> {
            Path baseline = ROOT.resolve("baseline").resolve(ROOT.resolve("schemas").relativize(p));
            if (Files.exists(baseline)) {
                assertThat(CompatibilityChecker.breakingChanges(EventValidator.read(baseline), EventValidator.read(p))).isEmpty();
            }
        }));
    }

    @Test
    void releasedSchemasAreNeverDeleted() throws IOException {
        for (Path b : files("baseline", ".json")) {
            assertThat(ROOT.resolve("schemas").resolve(ROOT.resolve("baseline").relativize(b)))
                    .as("released schema still present").exists();
        }
    }

    @Test
    void unbalancedPostingIsRejectedEvenWhenTheSchemaPasses() throws IOException {
        JsonNode e = EventValidator.read(ROOT.resolve("examples/valid/PostingRecorded.v1.json")).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) e.get("payload").get("entries").get(1).get("amount")).put("amountMinor", 12400);
        assertThat(validator.validate(e)).anyMatch(m -> m.contains("debits 12500 != credits 12400"));
    }

    @Test
    void unknownEventTypeIsRejected() throws IOException {
        JsonNode e = EventValidator.read(ROOT.resolve("examples/valid/TransferCompleted.v1.json")).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) e).put("eventVersion", 9);
        assertThat(validator.validate(e)).anyMatch(m -> m.startsWith("catalog: unknown event"));
    }

}
