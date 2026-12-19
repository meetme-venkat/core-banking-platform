package com.corebanking.transfer.it;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.Arrays;
import java.util.UUID;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;

/** Synthetic callers. Party ids are random UUIDs; no real customer data anywhere. */
final class Tokens {

    private Tokens() {
    }

    static JwtRequestPostProcessor customer(UUID partyId, String... scopes) {
        return token("cust-" + partyId, "mobile-app", partyId, scopes);
    }

    static JwtRequestPostProcessor operator(String... scopes) {
        return token("ops-user-1", "ops-console", null, scopes);
    }

    static JwtRequestPostProcessor service(String clientId, String... scopes) {
        return token(clientId, clientId, null, scopes);
    }

    private static JwtRequestPostProcessor token(String sub, String client, UUID partyId, String... scopes) {
        return jwt().jwt(j -> {
            j.subject(sub).claim("azp", client).claim("scope", String.join(" ", scopes));
            if (partyId != null) {
                j.claim("party_id", partyId.toString()).tokenValue("party:" + partyId);
            }
        }).authorities(Arrays.stream(scopes).<org.springframework.security.core.GrantedAuthority>map(s -> new SimpleGrantedAuthority("SCOPE_" + s)).toList());
    }
}
