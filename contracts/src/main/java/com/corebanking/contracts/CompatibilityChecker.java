package com.corebanking.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Backward-compatibility rules for a payload schema kept at the same eventVersion (see COMPATIBILITY.md).
 * A change that breaks an existing consumer or producer must ship as a new eventVersion file instead.
 */
public final class CompatibilityChecker {

    private CompatibilityChecker() {
    }

    /** Returns breaking changes from {@code before} to {@code after}; empty means compatible. */
    public static List<String> breakingChanges(JsonNode before, JsonNode after) {
        List<String> problems = new ArrayList<>();
        if (before.path("x-event-version").asInt() != after.path("x-event-version").asInt()) {
            problems.add("x-event-version changed in place; add a new file instead");
        }
        compare("$", before, after, problems);
        return problems;
    }

    private static void compare(String path, JsonNode before, JsonNode after, List<String> problems) {
        if (!before.path("type").equals(after.path("type"))) {
            problems.add(path + ": type changed from " + before.path("type") + " to " + after.path("type"));
            return;
        }
        // Required fields: adding one breaks producers that don't send it yet.
        Set<String> oldRequired = strings(before.path("required"));
        for (String r : strings(after.path("required"))) {
            if (!oldRequired.contains(r)) {
                problems.add(path + ": new required field '" + r + "'");
            }
        }
        // Properties: removing or renaming one breaks consumers that read it.
        JsonNode oldProps = before.path("properties");
        JsonNode newProps = after.path("properties");
        for (Iterator<Map.Entry<String, JsonNode>> it = oldProps.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> p = it.next();
            if (!newProps.has(p.getKey())) {
                problems.add(path + ": property '" + p.getKey() + "' removed");
            } else {
                compare(path + "." + p.getKey(), p.getValue(), newProps.get(p.getKey()), problems);
            }
        }
        // Enums: removing a value breaks producers; adding one is allowed only if consumers handle unknowns.
        if (before.has("enum")) {
            Set<String> now = strings(after.path("enum"));
            for (String v : strings(before.path("enum"))) {
                if (!now.contains(v)) {
                    problems.add(path + ": enum value '" + v + "' removed");
                }
            }
        }
        // Constraints may only get looser.
        tighter(path, "maxLength", before, after, true, problems);
        tighter(path, "maxItems", before, after, true, problems);
        tighter(path, "minimum", before, after, false, problems);
        tighter(path, "minLength", before, after, false, problems);
        tighter(path, "minItems", before, after, false, problems);
        if (!before.path("pattern").equals(after.path("pattern")) && after.has("pattern")) {
            problems.add(path + ": pattern changed");
        }
        if (!before.path("format").equals(after.path("format"))) {
            problems.add(path + ": format changed");
        }
        if (!before.path("const").equals(after.path("const"))) {
            problems.add(path + ": const changed");
        }
        if (before.has("items")) {
            compare(path + "[]", before.get("items"), after.path("items"), problems);
        }
    }

    private static void tighter(String path, String key, JsonNode before, JsonNode after, boolean upperBound,
                                List<String> problems) {
        if (!after.has(key)) {
            return;
        }
        if (!before.has(key)) {
            problems.add(path + ": new " + key + " constraint");
            return;
        }
        double b = before.get(key).asDouble();
        double a = after.get(key).asDouble();
        if (upperBound ? a < b : a > b) {
            problems.add(path + ": " + key + " tightened from " + before.get(key) + " to " + after.get(key));
        }
    }

    private static Set<String> strings(JsonNode array) {
        Set<String> out = new HashSet<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }
}
