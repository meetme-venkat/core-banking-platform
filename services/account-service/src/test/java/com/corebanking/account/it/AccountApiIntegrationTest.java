package com.corebanking.account.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AccountApiIntegrationTest extends IntegrationTestBase {

    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;

    private static String openBody(UUID party, String currency) {
        return "{\"partyId\":\"" + party + "\",\"accountType\":\"CURRENT\",\"currency\":\"" + currency + "\"}";
    }

    private MvcResult open(UUID party, String key) throws Exception {
        return mvc.perform(post("/api/v1/accounts").with(Tokens.customer(party, "accounts:write"))
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(openBody(party, "GBP")))
                .andReturn();
    }

    private JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString());
    }

    @Test
    void customerOpensAccountAndReadsItWithoutFullNumber() throws Exception {
        UUID party = UUID.randomUUID();
        MvcResult created = open(party, "open-" + UUID.randomUUID());
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        JsonNode a = body(created);
        assertThat(a.get("accountNumber").asText()).matches("40\\d{10}");
        assertThat(a.get("status").asText()).isEqualTo("PENDING_ACTIVATION");
        assertThat(created.getResponse().getHeader("Location")).endsWith(a.get("accountId").asText());
        assertThat(created.getResponse().getHeader("X-Correlation-Id")).isNotBlank();

        mvc.perform(get("/api/v1/accounts/" + a.get("accountId").asText()).with(Tokens.customer(party, "accounts:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountNumber").doesNotExist())
                .andExpect(jsonPath("$.maskedAccountNumber").value("********" + a.get("accountNumber").asText().substring(8)));
    }

    @Test
    void sameKeySameBodyReplaysWithoutSecondAccount() throws Exception {
        UUID party = UUID.randomUUID();
        String key = "replay-" + UUID.randomUUID();
        JsonNode first = body(open(party, key));
        MvcResult second = open(party, key);
        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        assertThat(second.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(body(second).get("accountId")).isEqualTo(first.get("accountId"));
        assertThat(countAccounts(party)).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentBodyIsRejected() throws Exception {
        UUID party = UUID.randomUUID();
        String key = "reuse-" + UUID.randomUUID();
        open(party, key);
        mvc.perform(post("/api/v1/accounts").with(Tokens.customer(party, "accounts:write"))
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(openBody(party, "EUR")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void concurrentDuplicatesCreateExactlyOneAccount() throws Exception {
        UUID party = UUID.randomUUID();
        String key = "race-" + UUID.randomUUID();
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> open(party, key).getResponse().getStatus());
        }
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : pool.invokeAll(calls)) {
            statuses.add(f.get());
        }
        pool.shutdown();
        assertThat(statuses).allMatch(s -> s == 201 || s == 409);
        assertThat(statuses).contains(201);
        assertThat(countAccounts(party)).isEqualTo(1);
    }

    @Test
    void missingOrBadIdempotencyKey() throws Exception {
        UUID party = UUID.randomUUID();
        mvc.perform(post("/api/v1/accounts").with(Tokens.customer(party, "accounts:write"))
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(party, "GBP")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_MISSING"));
        mvc.perform(post("/api/v1/accounts").with(Tokens.customer(party, "accounts:write")).header("Idempotency-Key", "bad key!")
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(party, "GBP")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_INVALID"));
    }

    @Test
    void validationErrorsAreProblemDetails() throws Exception {
        UUID party = UUID.randomUUID();
        mvc.perform(post("/api/v1/accounts").with(Tokens.customer(party, "accounts:write")).header("Idempotency-Key", "v-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"partyId\":\"" + party + "\",\"accountType\":\"LOAN\",\"currency\":\"GBP\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(jsonPath("$.errorCode").value("REQUEST_INVALID"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
        mvc.perform(post("/api/v1/accounts").with(Tokens.customer(party, "accounts:write")).header("Idempotency-Key", "c-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(party, "JPY")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("ACCOUNT_CURRENCY_UNSUPPORTED"));
    }

    @Test
    void securityRules() throws Exception {
        UUID party = UUID.randomUUID();
        String id = body(open(party, "sec-" + UUID.randomUUID())).get("accountId").asText();

        mvc.perform(get("/api/v1/accounts/" + id))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
        mvc.perform(get("/api/v1/accounts/" + id).with(Tokens.customer(party, "accounts:write")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
        // another customer gets 404, not 403: existence of the account is not revealed
        mvc.perform(get("/api/v1/accounts/" + id).with(Tokens.customer(UUID.randomUUID(), "accounts:read")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_NOT_FOUND"));
        // customer cannot open an account for somebody else
        mvc.perform(post("/api/v1/accounts").with(Tokens.customer(party, "accounts:write")).header("Idempotency-Key", "x-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(UUID.randomUUID(), "GBP")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_PARTY_MISMATCH"));
        // customers cannot run lifecycle operations
        mvc.perform(post("/api/v1/accounts/" + id + "/activate").with(Tokens.customer(party, "accounts:read", "accounts:write"))
                        .header("Idempotency-Key", "a-" + UUID.randomUUID()))
                .andExpect(status().isForbidden());
        // a service with read-status sees the status only
        mvc.perform(get("/api/v1/accounts/" + id + "/status").with(Tokens.service("transfer-service", "accounts:read-status")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.debitsAllowed").value(false))
                .andExpect(jsonPath("$.partyId").doesNotExist());
        mvc.perform(get("/api/v1/accounts/" + id).with(Tokens.service("transfer-service", "accounts:read-status")))
                .andExpect(status().isForbidden());
    }

    @Test
    void lifecycleThroughApi() throws Exception {
        UUID party = UUID.randomUUID();
        String id = body(open(party, "life-" + UUID.randomUUID())).get("accountId").asText();
        lifecycle(id, "activate", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        lifecycle(id, "block", "FRAUD_SUSPECTED").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
        lifecycle(id, "activate", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ACCOUNT_STATE_TRANSITION_INVALID"));
        lifecycle(id, "unblock", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        lifecycle(id, "close", "CUSTOMER_REQUEST").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.closedAt").isNotEmpty());
        lifecycle(id, "block", "FRAUD_SUSPECTED").andExpect(status().isConflict());
        lifecycle(UUID.randomUUID().toString(), "activate", null).andExpect(status().isNotFound());

        List<String> audit = jdbc.sql("SELECT action FROM account_audit WHERE account_id = :id ORDER BY occurred_at, id")
                .param("id", UUID.fromString(id)).query(String.class).list();
        assertThat(audit).containsExactly("OPEN", "ACTIVATE", "BLOCK", "UNBLOCK", "CLOSE");
    }

    private org.springframework.test.web.servlet.ResultActions lifecycle(String id, String action, String reason) throws Exception {
        var req = post("/api/v1/accounts/" + id + "/" + action).with(Tokens.operator("accounts:manage"))
                .header("Idempotency-Key", action + "-" + UUID.randomUUID());
        if (reason != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content("{\"reasonCode\":\"" + reason + "\"}");
        }
        return mvc.perform(req);
    }

    @Test
    void actuatorHealthAndMetricsAreOpenButNothingElse() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk());
        mvc.perform(get("/actuator/env")).andExpect(status().is4xxClientError());
    }

    private int countAccounts(UUID party) {
        return jdbc.sql("SELECT count(*) FROM accounts WHERE party_id = :p").param("p", party).query(Integer.class).single();
    }
}
