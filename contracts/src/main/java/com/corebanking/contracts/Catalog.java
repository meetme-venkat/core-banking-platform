package com.corebanking.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The event catalogue: which event, which version, which topic, which schema. */
public record Catalog(List<Entry> entries) {

    public record Entry(String eventType, int eventVersion, String domain, String producer, String topic,
                        String aggregateType, String partitionKey, String schema) {
    }

    public static Catalog load(Path contractsRoot) {
        JsonNode root = EventValidator.read(contractsRoot.resolve("catalog.json"));
        List<Entry> entries = new ArrayList<>();
        for (JsonNode e : root.path("events")) {
            entries.add(new Entry(e.path("eventType").asText(), e.path("eventVersion").asInt(), e.path("domain").asText(),
                    e.path("producer").asText(), e.path("topic").asText(), e.path("aggregateType").asText(),
                    e.path("partitionKey").asText(), e.path("schema").asText()));
        }
        return new Catalog(List.copyOf(entries));
    }

    public Optional<String> schemaFor(String eventType, int version) {
        return entries.stream()
                .filter(e -> e.eventType().equals(eventType) && e.eventVersion() == version)
                .map(Entry::schema)
                .findFirst();
    }
}
