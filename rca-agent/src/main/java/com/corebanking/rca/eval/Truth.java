package com.corebanking.rca.eval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The sealed answer key. Only the scorer reads it; investigators go through {@code Bundle}, which refuses sealed/. */
public record Truth(String scenario, String category, String component, Instant faultStart, List<String> notTheCause) {

    public static Truth load(Path bundleDir) {
        Path f = bundleDir.resolve("sealed").resolve("truth.json");
        try {
            JsonNode n = JsonMapper.builder().build().readTree(Files.readString(f));
            List<String> not = new ArrayList<>();
            n.path("not_the_cause").forEach(x -> not.add(x.asString()));
            n.path("red_herrings").forEach(x -> not.add(x.asString()));
            String start = n.path("fault").path("start").asString(null);
            return new Truth(n.path("scenario").asString(bundleDir.getFileName().toString()), n.path("category").asString(),
                    n.path("component").asString(), start == null || start.isBlank() ? null : Instant.parse(start), not);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
