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
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** fraud-risk-service: POST /api/v1/risk-decisions with decisionKey = transferId (idempotent). Fails closed. */
@Component
class RiskHttp implements Ports.Risk {

    private final RestClient http;
    private final CircuitBreaker breaker;
    private final ServiceTokens tokens;

    RiskHttp(HttpClients clients, ServiceTokens tokens, @Value("${transfer.clients.risk-url}") String baseUrl) {
        this.http = clients.client(baseUrl);
        this.breaker = clients.breaker("fraud-risk-service");
        this.tokens = tokens;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Ports.RiskDecision assess(UUID transferId, UUID debit, UUID credit, long amountMinor, String currency) {
        Map<String, Object> request = Map.of("decisionKey", transferId.toString(), "subjectType", "TRANSFER",
                "subjectId", transferId.toString(), "debitAccountId", debit.toString(), "creditAccountId", credit.toString(),
                "amount", Map.of("amountMinor", amountMinor, "currency", currency));
        try {
            Map<String, Object> body = breaker.executeSupplier(() -> http.post().uri("/api/v1/risk-decisions")
                    .header("Authorization", tokens.bearer()).contentType(MediaType.APPLICATION_JSON).body(request)
                    .retrieve().body(Map.class));
            String decision = String.valueOf(body.get("decision"));
            if (!List.of("APPROVE", "REVIEW", "REJECT").contains(decision)) {
                throw new Ports.DependencyUnavailable("risk returned unknown decision " + decision, null);
            }
            List<String> reasons = body.get("reasonCodes") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
            return new Ports.RiskDecision(decision, reasons, String.valueOf(body.get("policyVersion")));
        } catch (RestClientException | CallNotPermittedException e) {
            throw new Ports.DependencyUnavailable("fraud-risk-service unavailable", e);
        }
    }
}
