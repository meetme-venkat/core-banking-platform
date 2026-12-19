package com.corebanking.transfer.adapter.out.http;

import com.corebanking.transfer.application.Ports;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ledger-service: one posting with both legs, postingKey = transferId. 2xx = posted, 4xx = refused (nothing posted),
 * anything else = unknown. An open circuit is the one failure known to have sent nothing, but it is still reported
 * as unknown so a single path settles every unclear posting.
 */
@Component
class LedgerHttp implements Ports.Ledger {

    private final RestClient http;
    private final CircuitBreaker breaker;
    private final ServiceTokens tokens;
    private final JsonMapper json;

    LedgerHttp(HttpClients clients, ServiceTokens tokens, JsonMapper json, @Value("${transfer.clients.ledger-url}") String baseUrl) {
        this.http = clients.client(baseUrl);
        this.breaker = clients.breaker("ledger-service");
        this.tokens = tokens;
        this.json = json;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Ports.PostingOutcome post(UUID transferId, UUID debit, UUID credit, long amountMinor, String currency) {
        Map<String, Object> request = Map.of("postingKey", transferId.toString(), "currency", currency, "legs", List.of(
                Map.of("accountId", debit.toString(), "side", "DEBIT", "amountMinor", amountMinor, "currency", currency),
                Map.of("accountId", credit.toString(), "side", "CREDIT", "amountMinor", amountMinor, "currency", currency)));
        try {
            Map<String, Object> body = breaker.executeSupplier(() -> http.post().uri("/api/v1/postings")
                    .header("Authorization", tokens.bearer()).contentType(MediaType.APPLICATION_JSON).body(request)
                    .retrieve().body(Map.class));
            return new Ports.PostingOutcome.Posted(UUID.fromString(String.valueOf(body.get("postingId"))));
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().value() == 401 || e.getStatusCode().value() == 403 || e.getStatusCode().value() == 429) {
                return new Ports.PostingOutcome.Unknown("ledger " + e.getStatusCode().value()); // retryable, nothing proven
            }
            return new Ports.PostingOutcome.Refused(errorCode(e));
        } catch (RestClientException | CallNotPermittedException | Ports.DependencyUnavailable e) {
            return new Ports.PostingOutcome.Unknown(e.getClass().getSimpleName());
        }
    }

    private String errorCode(HttpClientErrorException e) {
        try {
            JsonNode n = json.readTree(e.getResponseBodyAsString());
            return n.path("errorCode").asString("LEDGER_" + e.getStatusCode().value());
        } catch (RuntimeException ex) {
            return "LEDGER_" + e.getStatusCode().value();
        }
    }
}
