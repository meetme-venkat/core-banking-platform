package com.corebanking.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PII governance for schemas: every property is classified with x-pii, personal data never appears,
 * and sensitive identifiers only in masked form (docs/architecture/02-security.md).
 */
public final class PiiRules {

    static final Set<String> ALLOWED = Set.of("none", "reference", "masked");
    static final Pattern FORBIDDEN_NAME = Pattern.compile(
            "(?i).*(name|email|phone|mobile|address|postcode|dateofbirth|dob|iban|pan|cardnumber|password|secret|token).*");
    static final Pattern MASKED_SHAPE = Pattern.compile("^\\^\\\\\\*\\{4,}.*");

    private PiiRules() {
    }

    public static List<String> violations(JsonNode schema) {
        List<String> out = new ArrayList<>();
        walk("$", schema, out);
        return out;
    }

    private static void walk(String path, JsonNode node, List<String> out) {
        for (Iterator<Map.Entry<String, JsonNode>> it = node.path("properties").fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> p = it.next();
            String name = p.getKey();
            JsonNode prop = p.getValue();
            String where = path + "." + name;
            String pii = prop.path("x-pii").asText("");
            if (!ALLOWED.contains(pii)) {
                out.add(where + ": missing or unknown x-pii classification '" + pii + "'");
            }
            boolean maskedField = name.toLowerCase().startsWith("masked");
            if (FORBIDDEN_NAME.matcher(name).matches() && !maskedField && !name.endsWith("Id")
                    && !"templateId".equals(name)) {
                out.add(where + ": field name looks like personal or secret data");
            }
            if (name.toLowerCase().contains("accountnumber") && !maskedField) {
                out.add(where + ": account numbers must be published as maskedAccountNumber");
            }
            if ("masked".equals(pii) && !MASKED_SHAPE.matcher(prop.path("pattern").asText("")).matches()) {
                out.add(where + ": masked field must have a pattern that only allows the masked form");
            }
            walk(where, prop, out);
            if (prop.has("items")) {
                walk(where + "[]", prop.get("items"), out);
            }
        }
    }
}
