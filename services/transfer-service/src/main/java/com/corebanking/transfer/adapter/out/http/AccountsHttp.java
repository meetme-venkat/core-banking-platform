package com.corebanking.transfer.adapter.out.http;

import com.corebanking.transfer.application.Ports;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class AccountsHttp implements Ports.Accounts {

    private final RestClient http;
    private final CircuitBreaker breaker;
    private final ServiceTokens tokens;

    AccountsHttp(HttpClients clients, ServiceTokens tokens, @Value("${transfer.clients.account-url}") String baseUrl) {
        this.http = clients.client(baseUrl);
        this.breaker = clients.breaker("account-service");
        this.tokens = tokens;
    }

    @Override
    public Optional<Ports.AccountState> debitAccount(String customerToken, UUID accountId) {
        return read("/api/v1/accounts/" + accountId, "Bearer " + customerToken, accountId);
    }

    @Override
    public Optional<Ports.AccountState> creditAccount(UUID accountId) {
        return read("/api/v1/accounts/" + accountId + "/status", null, accountId);
    }

    private Optional<Ports.AccountState> read(String path, String auth, UUID accountId) {
        try {
            return breaker.executeSupplier(() -> {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> body = http.get().uri(path)
                            .header("Authorization", auth != null ? auth : tokens.bearer())
                            .retrieve().body(Map.class);
                    String status = String.valueOf(body.get("status"));
                    boolean debits = body.get("debitsAllowed") instanceof Boolean b ? b : "ACTIVE".equals(status);
                    return Optional.of(new Ports.AccountState(accountId, status, String.valueOf(body.get("currency")), debits));
                } catch (HttpClientErrorException.NotFound e) {
                    return Optional.<Ports.AccountState>empty(); // also what a non-owner sees
                }
            });
        } catch (HttpClientErrorException e) {
            // 401/403 from account-service: our credentials or the customer's token are wrong. Not a dependency outage.
            throw new Ports.DependencyUnavailable("account-service refused the call: " + e.getStatusCode(), e);
        } catch (RestClientException | CallNotPermittedException e) {
            throw new Ports.DependencyUnavailable("account-service unavailable", e);
        }
    }
}
