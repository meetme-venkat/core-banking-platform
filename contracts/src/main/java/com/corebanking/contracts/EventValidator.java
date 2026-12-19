package com.corebanking.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Validates a complete event (envelope + payload) against the contracts in this folder.
 * Producers use it in their own tests by pointing it at a copy of this folder; nothing here is a domain model.
 */
public final class EventValidator {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path contractsRoot;
    private final JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    private final SchemaValidatorsConfig config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();
    private final Map<Path, JsonSchema> cache = new ConcurrentHashMap<>();

    public EventValidator(Path contractsRoot) {
        this.contractsRoot = contractsRoot;
    }

    /** Returns the list of violations; empty means the event is valid. */
    public List<String> validate(JsonNode event) {
        List<String> errors = new ArrayList<>();
        schema(contractsRoot.resolve("schemas/envelope/EventEnvelope.v1.json"))
                .validate(event)
                .stream().map(m -> "envelope: " + m.getMessage()).forEach(errors::add);
        if (!event.hasNonNull("eventType") || !event.hasNonNull("eventVersion") || !event.has("payload")) {
            return errors;
        }
        Path payloadSchema = Catalog.load(contractsRoot)
                .schemaFor(event.get("eventType").asText(), event.get("eventVersion").asInt())
                .map(contractsRoot::resolve)
                .orElse(null);
        if (payloadSchema == null) {
            errors.add("catalog: unknown event " + event.get("eventType").asText() + " v" + event.get("eventVersion").asText());
            return errors;
        }
        for (ValidationMessage m : schema(payloadSchema).validate(event.get("payload"))) {
            errors.add("payload: " + m.getMessage());
        }
        errors.addAll(SemanticRules.check(event));
        return errors;
    }

    private JsonSchema schema(Path file) {
        return cache.computeIfAbsent(file, f -> factory.getSchema(read(f), config));
    }

    static JsonNode read(Path file) {
        try {
            return MAPPER.readTree(Files.readString(file));
        } catch (IOException e) {
            throw new UncheckedIOException("Can't read " + file, e);
        }
    }
}
