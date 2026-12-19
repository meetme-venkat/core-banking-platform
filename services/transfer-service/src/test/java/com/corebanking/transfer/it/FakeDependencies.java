package com.corebanking.transfer.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stand-ins for the OAuth server, account-service, fraud-risk-service and ledger-service, speaking their real API
 * shapes. Each test programs the behaviour it needs, including slow and failing answers.
 */
final class FakeDependencies {

    private static final ObjectMapper JSON = new ObjectMapper();

    enum LedgerMode { NORMAL, DOWN, SLOW_THEN_COMMIT, ERROR_500 }

    record Account(UUID partyId, String status, String currency) {
    }

    final Map<UUID, Account> accounts = new ConcurrentHashMap<>();
    final Map<UUID, Long> balances = new ConcurrentHashMap<>();
    final Map<String, String> postingsByKey = new ConcurrentHashMap<>();
    final AtomicInteger ledgerCalls = new AtomicInteger();
    final AtomicInteger riskCalls = new AtomicInteger();
    final AtomicInteger tokenCalls = new AtomicInteger();
    volatile LedgerMode ledgerMode = LedgerMode.NORMAL;
    volatile boolean riskDown;
    volatile long riskReviewAbove = 1_000_000;
    volatile long riskRejectAbove = 5_000_000;

    private final HttpServer server;

    FakeDependencies() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/oauth2/token", this::token);
        server.createContext("/api/v1/accounts/", this::account);
        server.createContext("/api/v1/risk-decisions", this::risk);
        server.createContext("/api/v1/postings", this::ledger);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void stop() {
        server.stop(0);
    }

    UUID account(UUID party, String status, String currency, long balance) {
        UUID id = UUID.randomUUID();
        accounts.put(id, new Account(party, status, currency));
        balances.put(id, balance);
        return id;
    }

    private void token(HttpExchange ex) throws IOException {
        tokenCalls.incrementAndGet();
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Basic ")) {
            send(ex, 401, "{\"error\":\"invalid_client\"}");
            return;
        }
        send(ex, 200, "{\"access_token\":\"svc-token\",\"token_type\":\"Bearer\",\"expires_in\":300}");
    }

    private static final Pattern ACCOUNT = Pattern.compile("/api/v1/accounts/([0-9a-f-]{36})(/status)?");

    private void account(HttpExchange ex) throws IOException {
        Matcher m = ACCOUNT.matcher(ex.getRequestURI().getPath());
        String auth = String.valueOf(ex.getRequestHeaders().getFirst("Authorization"));
        if (!m.matches()) {
            send(ex, 404, "{}");
            return;
        }
        Account a = accounts.get(UUID.fromString(m.group(1)));
        boolean statusCall = m.group(2) != null;
        if (statusCall && !auth.equals("Bearer svc-token")) {
            send(ex, 403, "{\"errorCode\":\"ACCESS_DENIED\"}");
            return;
        }
        // customer call: the token value carries the party in tests ("party:<uuid>"); non-owners get 404 like the real service
        if (a == null || (!statusCall && !auth.equals("Bearer party:" + a.partyId()))) {
            send(ex, 404, "{\"errorCode\":\"ACCOUNT_NOT_FOUND\"}");
            return;
        }
        send(ex, 200, "{\"accountId\":\"" + m.group(1) + "\",\"status\":\"" + a.status() + "\",\"currency\":\"" + a.currency()
                + "\",\"debitsAllowed\":" + "ACTIVE".equals(a.status()) + "}");
    }

    private void risk(HttpExchange ex) throws IOException {
        riskCalls.incrementAndGet();
        if (riskDown) {
            send(ex, 503, "{}");
            return;
        }
        long amount = JSON.readTree(ex.getRequestBody().readAllBytes()).get("amount").get("amountMinor").asLong();
        String decision = amount > riskRejectAbove ? "REJECT" : amount > riskReviewAbove ? "REVIEW" : "APPROVE";
        String reasons = decision.equals("APPROVE") ? "[]" : "[\"AMOUNT_ABOVE_LIMIT\"]";
        send(ex, 200, "{\"decisionId\":\"" + UUID.randomUUID() + "\",\"decision\":\"" + decision + "\",\"reasonCodes\":" + reasons
                + ",\"policyVersion\":\"test-1\"}");
    }


    private void ledger(HttpExchange ex) throws IOException {
        ledgerCalls.incrementAndGet();
        if (!"Bearer svc-token".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            send(ex, 401, "{}");
            return;
        }
        switch (ledgerMode) {
            case DOWN -> {
                ex.close(); // connection dropped
                return;
            }
            case ERROR_500 -> {
                send(ex, 500, "{\"errorCode\":\"INTERNAL_ERROR\"}");
                return;
            }
            default -> { }
        }
        JsonNode body = JSON.readTree(ex.getRequestBody().readAllBytes());
        String key = body.get("postingKey").asText();
        String result = applyPosting(key, body);
        if (ledgerMode == LedgerMode.SLOW_THEN_COMMIT) {
            ledgerMode = LedgerMode.NORMAL; // committed, but the caller times out before hearing back
            sleep(4_500);
        }
        if (result.startsWith("INSUFFICIENT")) {
            send(ex, 422, "{\"errorCode\":\"INSUFFICIENT_FUNDS\"}");
            return;
        }
        boolean replay = result.startsWith("REPLAY:");
        send(ex, replay ? 200 : 201, "{\"postingId\":\"" + result.substring(result.indexOf(':') + 1) + "\",\"postingKey\":\"" + key + "\"}");
    }

    private synchronized String applyPosting(String key, JsonNode body) {
        if (postingsByKey.containsKey(key)) {
            return "REPLAY:" + postingsByKey.get(key);
        }
        UUID debit = null;
        UUID credit = null;
        long amount = 0;
        for (JsonNode leg : body.get("legs")) {
            if ("DEBIT".equals(leg.get("side").asText())) {
                debit = UUID.fromString(leg.get("accountId").asText());
                amount = leg.get("amountMinor").asLong();
            } else {
                credit = UUID.fromString(leg.get("accountId").asText());
            }
        }
        if (balances.getOrDefault(debit, 0L) < amount) {
            return "INSUFFICIENT";
        }
        balances.merge(debit, -amount, Long::sum);
        balances.merge(credit, amount, Long::sum);
        String id = UUID.randomUUID().toString();
        postingsByKey.put(key, id);
        return "NEW:" + id;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", status >= 400 ? "application/problem+json" : "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
