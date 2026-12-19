package com.corebanking.account.adapter.in.web;

import com.corebanking.account.application.Caller;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/** Builds the caller only from the validated token: scopes, subject, client and the party_id claim. */
final class Callers {

    private Callers() {
    }

    static Caller from(Jwt jwt) {
        Set<String> scopes = new HashSet<>();
        Object scope = jwt.getClaims().get("scope");
        if (scope instanceof String s) {
            scopes.addAll(Arrays.asList(s.split(" ")));
        } else if (scope instanceof java.util.Collection<?> c) {
            c.forEach(x -> scopes.add(String.valueOf(x)));
        }
        String client = Optional.ofNullable(jwt.getClaimAsString("azp")).orElse(Optional.ofNullable(jwt.getClaimAsString("client_id")).orElse(jwt.getSubject()));
        Optional<UUID> party = Optional.ofNullable(jwt.getClaimAsString("party_id")).flatMap(Callers::uuid);
        String subject = jwt.getSubject() != null ? jwt.getSubject() : "client:" + client; // service tokens may carry no sub
        return new Caller(subject, client, party, Set.copyOf(scopes));
    }

    private static Optional<UUID> uuid(String v) {
        try {
            return Optional.of(UUID.fromString(v));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
