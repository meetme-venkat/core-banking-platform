package com.corebanking.ledger.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.corebanking.ledger.adapter.out.persistence.InvariantMonitor;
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

class LedgerIntegrationTest extends IntegrationTestBase {

    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired InvariantMonitor invariants;

    record Resp(int status, JsonNode body, MvcResult raw) {
    }

    private Resp open(UUID id, String kind, String ccy) throws Exception {
        MvcResult r = mvc.perform(put("/api/v1/accounts/" + id).with(Tokens.service("ops-admin", "ledger:admin"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"" + kind + "\",\"currency\":\"" + ccy + "\"}")).andReturn();
        return resp(r);
    }

    private Resp resp(MvcResult r) throws Exception {
        String s = r.getResponse().getContentAsString();
        return new Resp(r.getResponse().getStatus(), s.isEmpty() ? null : json.readTree(s), r);
    }

    static String legs(UUID debit, UUID credit, long amount, String ccy) {
        return "[{\"accountId\":\"" + debit + "\",\"side\":\"DEBIT\",\"amountMinor\":" + amount + ",\"currency\":\"" + ccy + "\"},"
                + "{\"accountId\":\"" + credit + "\",\"side\":\"CREDIT\",\"amountMinor\":" + amount + ",\"currency\":\"" + ccy + "\"}]";
    }

    private Resp postRaw(String key, String ccy, String legsJson) throws Exception {
        return resp(mvc.perform(post("/api/v1/postings").with(Tokens.service("transfer-service", "ledger:post"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"postingKey\":\"" + key + "\",\"currency\":\"" + ccy + "\",\"valueDate\":\"2026-12-19\",\"legs\":" + legsJson + "}"))
                .andReturn());
    }

    private Resp transfer(String key, UUID from, UUID to, long amount) throws Exception {
        return postRaw(key, "GBP", legs(from, to, amount, "GBP"));
    }

    private long balance(UUID id) throws Exception {
        return resp(mvc.perform(get("/api/v1/accounts/" + id + "/balance").with(Tokens.service("recon", "ledger:read"))).andReturn())
                .body().get("balanceMinor").asLong();
    }

    /** A funding account (INTERNAL, may go negative) and a customer funded with the given amount. */
    private UUID[] fundedCustomer(long amount) throws Exception {
        UUID funding = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        assertThat(open(funding, "INTERNAL", "GBP").status()).isEqualTo(201);
        assertThat(open(customer, "CUSTOMER", "GBP").status()).isEqualTo(201);
        if (amount > 0) {
            assertThat(transfer("fund-" + UUID.randomUUID(), funding, customer, amount).status()).isEqualTo(201);
        }
        return new UUID[] {funding, customer};
    }

    @Test
    void openAccountIsIdempotentAndRejectsConflicts() throws Exception {
        UUID id = UUID.randomUUID();
        assertThat(open(id, "CUSTOMER", "GBP").status()).isEqualTo(201);
        assertThat(open(id, "CUSTOMER", "GBP").status()).isEqualTo(200);
        Resp conflict = open(id, "CUSTOMER", "EUR");
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.body().get("errorCode").asText()).isEqualTo("LEDGER_ACCOUNT_CONFLICT");
    }

    @Test
    void postingMovesBalancesAndIsReadableByIdAndKey() throws Exception {
        UUID[] f = fundedCustomer(10_000);
        UUID payee = UUID.randomUUID();
        open(payee, "CUSTOMER", "GBP");
        String key = "tr-" + UUID.randomUUID();
        Resp r = transfer(key, f[1], payee, 2_550);
        assertThat(r.status()).isEqualTo(201);
        assertThat(balance(f[1])).isEqualTo(7_450);
        assertThat(balance(payee)).isEqualTo(2_550);
        assertThat(balance(f[0])).isEqualTo(-10_000);

        String id = r.body().get("postingId").asText();
        Resp byId = resp(mvc.perform(get("/api/v1/postings/" + id).with(Tokens.service("recon", "ledger:read"))).andReturn());
        assertThat(byId.body().get("postingKey").asText()).isEqualTo(key);
        assertThat(byId.body().get("legs")).hasSize(2);
        Resp byKey = resp(mvc.perform(get("/api/v1/postings").param("postingKey", key).with(Tokens.service("transfer-service", "ledger:post"))).andReturn());
        assertThat(byKey.body().get("postingId").asText()).isEqualTo(id);
        Resp missing = resp(mvc.perform(get("/api/v1/postings").param("postingKey", "nope-" + UUID.randomUUID()).with(Tokens.service("transfer-service", "ledger:post"))).andReturn());
        assertThat(missing.status()).isEqualTo(404);
    }

    @Test
    void duplicatePostingKeyReplaysAndDifferentContentIsRejected() throws Exception {
        UUID[] f = fundedCustomer(5_000);
        UUID payee = UUID.randomUUID();
        open(payee, "CUSTOMER", "GBP");
        String key = "dup-" + UUID.randomUUID();
        Resp first = transfer(key, f[1], payee, 1_000);
        Resp again = transfer(key, f[1], payee, 1_000);
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.raw().getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(again.body().get("postingId")).isEqualTo(first.body().get("postingId"));
        assertThat(balance(f[1])).isEqualTo(4_000);

        Resp reused = transfer(key, f[1], payee, 2_000);
        assertThat(reused.status()).isEqualTo(409);
        assertThat(reused.body().get("errorCode").asText()).isEqualTo("POSTING_KEY_REUSED");
        assertThat(balance(f[1])).isEqualTo(4_000);
    }

    @Test
    void insufficientFundsLeavesNothingBehind() throws Exception {
        UUID[] f = fundedCustomer(500);
        UUID payee = UUID.randomUUID();
        open(payee, "CUSTOMER", "GBP");
        String key = "nsf-" + UUID.randomUUID();
        Resp r = transfer(key, f[1], payee, 501);
        assertThat(r.status()).isEqualTo(422);
        assertThat(r.body().get("errorCode").asText()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(balance(f[1])).isEqualTo(500);
        assertThat(jdbc.sql("SELECT count(*) FROM postings WHERE posting_key = :k").param("k", key).query(Integer.class).single()).isZero();
        // the same key can be used again once funds arrive: a rejected posting never consumed it
        transfer("top-" + UUID.randomUUID(), f[0], f[1], 1);
        assertThat(transfer(key, f[1], payee, 501).status()).isEqualTo(201);
    }

    @Test
    void rejectsUnknownAccountsCurrencyMismatchAndUnbalanced() throws Exception {
        UUID[] f = fundedCustomer(1_000);
        Resp unknown = transfer("u-" + UUID.randomUUID(), f[1], UUID.randomUUID(), 10);
        assertThat(unknown.body().get("errorCode").asText()).isEqualTo("LEDGER_ACCOUNT_NOT_FOUND");
        UUID eur = UUID.randomUUID();
        open(eur, "CUSTOMER", "EUR");
        Resp mismatch = transfer("m-" + UUID.randomUUID(), f[1], eur, 10);
        assertThat(mismatch.body().get("errorCode").asText()).isEqualTo("LEDGER_CURRENCY_MISMATCH");
        Resp unbalanced = postRaw("x-" + UUID.randomUUID(), "GBP", "[{\"accountId\":\"" + f[1] + "\",\"side\":\"DEBIT\",\"amountMinor\":10,\"currency\":\"GBP\"},"
                + "{\"accountId\":\"" + f[0] + "\",\"side\":\"CREDIT\",\"amountMinor\":9,\"currency\":\"GBP\"}]");
        assertThat(unbalanced.status()).isEqualTo(422);
        assertThat(unbalanced.body().get("errorCode").asText()).isEqualTo("POSTING_UNBALANCED");
        assertThat(balance(f[1])).isEqualTo(1_000);
    }

    @Test
    void concurrentDebitsNeverOverdrawAndKeepTheBooksBalanced() throws Exception {
        UUID[] f = fundedCustomer(10_000);
        List<UUID> payees = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            UUID p = UUID.randomUUID();
            open(p, "CUSTOMER", "GBP");
            payees.add(p);
        }
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            UUID payee = payees.get(i % payees.size());
            calls.add(() -> transfer("c-" + UUID.randomUUID(), f[1], payee, 700).status());
        }
        ExecutorService pool = Executors.newFixedThreadPool(16);
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> fut : pool.invokeAll(calls)) {
            statuses.add(fut.get());
        }
        pool.shutdown();
        long ok = statuses.stream().filter(s -> s == 201).count();
        assertThat(ok).isEqualTo(14); // 14 x 700 = 9,800 <= 10,000 < 15 x 700
        assertThat(statuses).allMatch(s -> s == 201 || s == 422);
        assertThat(balance(f[1])).isEqualTo(10_000 - ok * 700);
        long payeeTotal = 0;
        for (UUID p : payees) {
            payeeTotal += balance(p);
        }
        assertThat(payeeTotal).isEqualTo(ok * 700);
        invariants.check();
        assertThat(invariants.unbalancedPostings()).isZero();
        assertThat(invariants.balanceDrift()).isZero();
    }

    @Test
    void concurrentSamePostingKeyCreatesOnePosting() throws Exception {
        UUID[] f = fundedCustomer(10_000);
        UUID payee = UUID.randomUUID();
        open(payee, "CUSTOMER", "GBP");
        String key = "race-" + UUID.randomUUID();
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> transfer(key, f[1], payee, 1_000).status());
        }
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> fut : pool.invokeAll(calls)) {
            statuses.add(fut.get());
        }
        pool.shutdown();
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(9);
        assertThat(balance(f[1])).isEqualTo(9_000);
    }

    @Test
    void reversalRestoresBalancesOnceOnly() throws Exception {
        UUID[] f = fundedCustomer(3_000);
        UUID payee = UUID.randomUUID();
        open(payee, "CUSTOMER", "GBP");
        String original = transfer("rv-" + UUID.randomUUID(), f[1], payee, 1_200).body().get("postingId").asText();
        String rkey = "rev-" + UUID.randomUUID();
        Resp rev = reverse(original, rkey);
        assertThat(rev.status()).isEqualTo(201);
        assertThat(rev.body().get("reversesPostingId").asText()).isEqualTo(original);
        assertThat(balance(f[1])).isEqualTo(3_000);
        assertThat(balance(payee)).isZero();
        assertThat(reverse(original, rkey).status()).isEqualTo(200); // same key: replay
        Resp twice = reverse(original, "rev-" + UUID.randomUUID());
        assertThat(twice.status()).isEqualTo(409);
        assertThat(twice.body().get("errorCode").asText()).isEqualTo("POSTING_ALREADY_REVERSED");
        Resp revOfRev = reverse(rev.body().get("postingId").asText(), "rr-" + UUID.randomUUID());
        assertThat(revOfRev.body().get("errorCode").asText()).isEqualTo("POSTING_INVALID");
        // reversals need ledger:admin
        assertThat(resp(mvc.perform(post("/api/v1/postings/" + original + "/reversals").with(Tokens.service("transfer-service", "ledger:post"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reversalKey\":\"z-1\",\"reasonCode\":\"CUSTOMER_DISPUTE\"}")).andReturn()).status())
                .isEqualTo(403);
    }

    private Resp reverse(String postingId, String key) throws Exception {
        return resp(mvc.perform(post("/api/v1/postings/" + postingId + "/reversals").with(Tokens.service("ops-admin", "ledger:admin"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reversalKey\":\"" + key + "\",\"reasonCode\":\"CUSTOMER_DISPUTE\"}")).andReturn());
    }

    @Test
    void databaseRefusesUnbalancedOrEditedJournalEvenWithoutTheApp() throws Exception {
        UUID[] f = fundedCustomer(1_000);
        UUID pid = UUID.randomUUID();
        assertThatThrownBy(() -> jdbc.sql("""
                WITH p AS (INSERT INTO postings (posting_id, posting_key, posting_sequence, currency, value_date, fingerprint, created_by, correlation_id, created_at)
                           VALUES (:id, :k, nextval('posting_sequence'), 'GBP', current_date, repeat('0', 64), 'sql', 'sql', now()) RETURNING posting_id)
                INSERT INTO ledger_entries (posting_id, leg_no, account_id, side, amount_minor, currency)
                SELECT posting_id, 1, :a, 'DEBIT', 100, 'GBP' FROM p""")
                .param("id", pid).param("k", "sql-" + pid).param("a", f[1]).update())
                .hasMessageContaining("ledger_posting_unbalanced");
        assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_entries SET amount_minor = 1 WHERE account_id = :a").param("a", f[1]).update())
                .hasMessageContaining("ledger_immutable");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM postings").update()).hasMessageContaining("ledger_immutable");
        assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_accounts SET balance_minor = -1 WHERE account_id = :a").param("a", f[1]).update())
                .hasMessageContaining("ck_customer_not_negative");
    }

    @Test
    void securityRules() throws Exception {
        UUID id = UUID.randomUUID();
        assertThat(mvc.perform(get("/api/v1/accounts/" + id + "/balance")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(post("/api/v1/postings").with(Tokens.service("recon", "ledger:read"))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(put("/api/v1/accounts/" + id).with(Tokens.service("transfer-service", "ledger:post"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"INTERNAL\",\"currency\":\"GBP\"}")).andReturn().getResponse().getStatus()).isEqualTo(403);
    }
}
