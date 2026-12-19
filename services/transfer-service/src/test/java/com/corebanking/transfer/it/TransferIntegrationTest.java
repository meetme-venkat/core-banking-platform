package com.corebanking.transfer.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class TransferIntegrationTest extends IntegrationTestBase {

    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;

    record Resp(int status, JsonNode body, MvcResult raw) {
    }

    @AfterEach
    void reset() {
        FAKE.ledgerMode = FakeDependencies.LedgerMode.NORMAL;
        FAKE.riskDown = false;
    }

    private Resp transfer(UUID party, String key, UUID from, UUID to, long amount, String ccy) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/transfers").with(Tokens.customer(party, "transfers:write", "transfers:read"))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"debitAccountId\":\"" + from + "\",\"creditAccountId\":\"" + to + "\",\"amountMinor\":" + amount
                        + ",\"currency\":\"" + ccy + "\",\"reference\":\"Rent December\"}")).andReturn();
        String s = r.getResponse().getContentAsString();
        return new Resp(r.getResponse().getStatus(), s.isEmpty() ? null : json.readTree(s), r);
    }

    private Resp read(UUID party, String id) throws Exception {
        MvcResult r = mvc.perform(get("/api/v1/transfers/" + id).with(Tokens.customer(party, "transfers:read"))).andReturn();
        return new Resp(r.getResponse().getStatus(), json.readTree(r.getResponse().getContentAsString()), r);
    }

    private List<String> history(String id) {
        return jdbc.sql("SELECT to_status FROM transfer_state_log WHERE transfer_id = :id ORDER BY id")
                .param("id", UUID.fromString(id)).query(String.class).list();
    }

    @Test
    void happyPathCompletesWithOnePosting() throws Exception {
        UUID party = UUID.randomUUID();
        UUID from = FAKE.account(party, "ACTIVE", "GBP", 50_000);
        UUID to = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 0);
        Resp r = transfer(party, "k-" + UUID.randomUUID(), from, to, 12_345, "GBP");
        assertThat(r.status()).isEqualTo(201);
        assertThat(r.body().get("status").asText()).isEqualTo("COMPLETED");
        String id = r.body().get("transferId").asText();
        assertThat(r.body().get("postingId").asText()).isEqualTo(FAKE.postingsByKey.get(id));
        assertThat(FAKE.balances.get(from)).isEqualTo(37_655);
        assertThat(FAKE.balances.get(to)).isEqualTo(12_345);
        assertThat(history(id)).containsExactly("REQUESTED", "VALIDATED", "RISK_APPROVED", "POSTED", "COMPLETED");
        assertThat(read(party, id).body().get("status").asText()).isEqualTo("COMPLETED");
        assertThat(read(UUID.randomUUID(), id).status()).isEqualTo(404); // someone else's transfer
    }

    @Test
    void retryWithSameKeyNeverPostsTwice() throws Exception {
        UUID party = UUID.randomUUID();
        UUID from = FAKE.account(party, "ACTIVE", "GBP", 10_000);
        UUID to = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 0);
        String key = "k-" + UUID.randomUUID();
        Resp first = transfer(party, key, from, to, 1_000, "GBP");
        Resp again = transfer(party, key, from, to, 1_000, "GBP");
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.raw().getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(again.body().get("transferId")).isEqualTo(first.body().get("transferId"));
        assertThat(FAKE.balances.get(from)).isEqualTo(9_000);
        Resp reused = transfer(party, key, from, to, 2_000, "GBP");
        assertThat(reused.status()).isEqualTo(409);
        assertThat(reused.body().get("errorCode").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void accountChecksRejectBeforeAnyMoneyMoves() throws Exception {
        UUID party = UUID.randomUUID();
        UUID blocked = FAKE.account(party, "BLOCKED", "GBP", 10_000);
        UUID active = FAKE.account(party, "ACTIVE", "GBP", 10_000);
        UUID closedPayee = FAKE.account(UUID.randomUUID(), "CLOSED", "GBP", 0);
        UUID eurPayee = FAKE.account(UUID.randomUUID(), "ACTIVE", "EUR", 0);
        UUID strangers = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 10_000);
        int calls = FAKE.ledgerCalls.get();
        assertThat(code(transfer(party, "a-" + UUID.randomUUID(), blocked, active, 10, "GBP"))).isEqualTo("TRANSFER_DEBIT_ACCOUNT_NOT_ACTIVE");
        assertThat(code(transfer(party, "b-" + UUID.randomUUID(), active, closedPayee, 10, "GBP"))).isEqualTo("TRANSFER_CREDIT_ACCOUNT_NOT_ACTIVE");
        assertThat(code(transfer(party, "c-" + UUID.randomUUID(), active, eurPayee, 10, "GBP"))).isEqualTo("TRANSFER_CURRENCY_MISMATCH");
        assertThat(code(transfer(party, "d-" + UUID.randomUUID(), strangers, active, 10, "GBP"))).isEqualTo("TRANSFER_DEBIT_ACCOUNT_NOT_FOUND");
        assertThat(code(transfer(party, "e-" + UUID.randomUUID(), active, UUID.randomUUID(), 10, "GBP"))).isEqualTo("TRANSFER_CREDIT_ACCOUNT_NOT_FOUND");
        assertThat(FAKE.ledgerCalls.get()).isEqualTo(calls);
        Resp same = transfer(party, "f-" + UUID.randomUUID(), active, active, 10, "GBP");
        assertThat(same.status()).isEqualTo(400);
        assertThat(same.body().get("errorCode").asText()).isEqualTo("TRANSFER_SAME_ACCOUNT");
    }

    private static String code(Resp r) {
        assertThat(r.status()).isEqualTo(201);
        assertThat(r.body().get("status").asText()).isEqualTo("REJECTED");
        return r.body().get("failureCode").asText();
    }

    @Test
    void riskDecisionsAndRiskOutageFailClosed() throws Exception {
        UUID party = UUID.randomUUID();
        UUID from = FAKE.account(party, "ACTIVE", "GBP", 100_000_000);
        UUID to = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 0);
        Resp review = transfer(party, "r-" + UUID.randomUUID(), from, to, 2_000_000, "GBP");
        assertThat(review.status()).isEqualTo(202);
        assertThat(review.body().get("status").asText()).isEqualTo("IN_REVIEW");
        assertThat(code(transfer(party, "r-" + UUID.randomUUID(), from, to, 9_000_000, "GBP"))).isEqualTo("TRANSFER_RISK_REJECTED");
        FAKE.riskDown = true;
        Resp down = transfer(party, "r-" + UUID.randomUUID(), from, to, 100, "GBP");
        assertThat(down.body().get("status").asText()).isEqualTo("FAILED");
        assertThat(down.body().get("failureCode").asText()).isEqualTo("TRANSFER_RISK_UNAVAILABLE");
        assertThat(FAKE.balances.get(from)).isEqualTo(100_000_000);
    }

    @Test
    void insufficientFundsIsRejectedByTheLedger() throws Exception {
        UUID party = UUID.randomUUID();
        UUID from = FAKE.account(party, "ACTIVE", "GBP", 500);
        UUID to = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 0);
        assertThat(code(transfer(party, "n-" + UUID.randomUUID(), from, to, 501, "GBP"))).isEqualTo("TRANSFER_INSUFFICIENT_FUNDS");
    }

    @Test
    void ledgerTimeoutAfterCommitEndsCompletedWithExactlyOnePosting() throws Exception {
        UUID party = UUID.randomUUID();
        UUID from = FAKE.account(party, "ACTIVE", "GBP", 10_000);
        UUID to = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 0);
        FAKE.ledgerMode = FakeDependencies.LedgerMode.SLOW_THEN_COMMIT;
        Resp r = transfer(party, "t-" + UUID.randomUUID(), from, to, 2_500, "GBP");
        assertThat(r.status()).isEqualTo(202);
        assertThat(r.body().get("status").asText()).isEqualTo("POSTING_UNKNOWN");
        String id = r.body().get("transferId").asText();
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(read(party, id).body().get("status").asText()).isEqualTo("COMPLETED"));
        assertThat(FAKE.balances.get(from)).isEqualTo(7_500); // posted once, not twice
        assertThat(history(id)).containsExactly("REQUESTED", "VALIDATED", "RISK_APPROVED", "POSTING_UNKNOWN", "POSTED", "COMPLETED");
    }

    @Test
    void ledgerOutageKeepsTransferUnknownUntilTheLedgerAnswers() throws Exception {
        UUID party = UUID.randomUUID();
        UUID from = FAKE.account(party, "ACTIVE", "GBP", 10_000);
        UUID to = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 0);
        FAKE.ledgerMode = FakeDependencies.LedgerMode.ERROR_500;
        Resp r = transfer(party, "o-" + UUID.randomUUID(), from, to, 1_000, "GBP");
        assertThat(r.body().get("status").asText()).isEqualTo("POSTING_UNKNOWN");
        String id = r.body().get("transferId").asText();
        Thread.sleep(2_500);
        assertThat(read(party, id).body().get("status").asText()).isEqualTo("POSTING_UNKNOWN"); // never guessed as failed
        FAKE.ledgerMode = FakeDependencies.LedgerMode.NORMAL;
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(read(party, id).body().get("status").asText()).isEqualTo("COMPLETED"));
        assertThat(FAKE.balances.get(from)).isEqualTo(9_000);
    }

    @Test
    void crashedTransfersAreSettledSafely() throws Exception {
        UUID party = UUID.randomUUID();
        UUID from = FAKE.account(party, "ACTIVE", "GBP", 10_000);
        UUID to = FAKE.account(UUID.randomUUID(), "ACTIVE", "GBP", 0);
        UUID approved = UUID.randomUUID();
        UUID validated = UUID.randomUUID();
        insertStale(approved, "RISK_APPROVED", party, from, to, 700);
        insertStale(validated, "VALIDATED", party, from, to, 900);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(status(approved)).isEqualTo("COMPLETED"); // may have reached the ledger: re-posted with the same key
            assertThat(status(validated)).isEqualTo("FAILED");   // never reached the ledger: safe to fail
        });
        assertThat(FAKE.postingsByKey).containsKey(approved.toString()).doesNotContainKey(validated.toString());
        assertThat(FAKE.balances.get(from)).isEqualTo(9_300);
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM transfers WHERE transfer_id = :id").param("id", id).query(String.class).single();
    }

    private void insertStale(UUID id, String status, UUID party, UUID from, UUID to, long amount) {
        jdbc.sql("""
                INSERT INTO transfers (transfer_id, client_id, idem_key, fingerprint, initiator, initiator_party_id, debit_account_id,
                    credit_account_id, amount_minor, currency, status, created_at, updated_at)
                VALUES (:id, 'mobile-app', :key, repeat('a', 64), 'test', :party, :from, :to, :amt, 'GBP', :st,
                    now() - interval '10 minutes', now() - interval '10 minutes')""")
                .param("id", id).param("key", "stale-" + id).param("party", party).param("from", from).param("to", to)
                .param("amt", amount).param("st", status).update();
    }

    @Test
    void securityRules() throws Exception {
        assertThat(mvc.perform(post("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(post("/api/v1/transfers").with(Tokens.customer(UUID.randomUUID(), "transfers:read"))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse().getStatus()).isEqualTo(403);
        MvcResult r = mvc.perform(post("/api/v1/transfers").with(Tokens.customer(UUID.randomUUID(), "transfers:write"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"debitAccountId\":\"" + UUID.randomUUID() + "\",\"creditAccountId\":\"" + UUID.randomUUID()
                        + "\",\"amountMinor\":1,\"currency\":\"GBP\"}")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(r.getResponse().getContentAsString()).contains("IDEMPOTENCY_KEY_MISSING");
    }
}
