package com.corebanking.transfer.adapter.out.http;

import com.corebanking.transfer.application.Ports;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** OAuth2 client-credentials token for service-to-service calls, cached until shortly before expiry. */
@Component
class ServiceTokens {

    private final RestClient http;
    private final String tokenUri;
    private final String clientId;
    private final String clientSecret;
    private final String scope;
    private final Clock clock;
    private volatile String token;
    private volatile Instant expiresAt = Instant.EPOCH;

    ServiceTokens(HttpClients clients, Clock clock,
                  @Value("${transfer.auth.token-uri}") String tokenUri,
                  @Value("${transfer.auth.client-id}") String clientId,
                  @Value("${transfer.auth.client-secret}") String clientSecret,
                  @Value("${transfer.auth.scope:accounts:read-status risk:assess ledger:post}") String scope) {
        this.http = clients.plain();
        this.clock = clock;
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.scope = scope;
    }

    String bearer() {
        if (token == null || clock.instant().isAfter(expiresAt)) {
            refresh();
        }
        return "Bearer " + token;
    }

    private synchronized void refresh() {
        if (token != null && clock.instant().isBefore(expiresAt)) {
            return;
        }
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("scope", scope);
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> body = http.post().uri(tokenUri).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .headers(h -> h.setBasicAuth(clientId, clientSecret)).body(form).retrieve().body(Map.class);
            if (body == null || body.get("access_token") == null) {
                throw new Ports.DependencyUnavailable("token endpoint returned no access_token", null);
            }
            long ttl = body.get("expires_in") instanceof Number n ? n.longValue() : 300;
            token = body.get("access_token").toString();
            expiresAt = clock.instant().plusSeconds(Math.max(10, ttl - 30));
        } catch (RestClientException e) {
            throw new Ports.DependencyUnavailable("token endpoint unavailable", e);
        }
    }
}
