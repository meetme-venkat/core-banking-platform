package com.corebanking.transfer.adapter.in.web;

import com.corebanking.transfer.application.TransferService;
import com.corebanking.transfer.application.TransferView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/transfers")
class TransferController {

    private final TransferService transfers;

    TransferController(TransferService transfers) {
        this.transfers = transfers;
    }

    record CreateRequest(@NotNull UUID debitAccountId, @NotNull UUID creditAccountId, @Positive long amountMinor,
                         @NotNull @Pattern(regexp = "[A-Z]{3}") String currency, @Size(max = 140) String reference) {
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_transfers:write')")
    ResponseEntity<TransferView> create(@AuthenticationPrincipal Jwt jwt,
                                        @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                        @Valid @RequestBody CreateRequest body) {
        TransferService.Result r = transfers.create(caller(jwt), key, new TransferService.CreateCommand(body.debitAccountId(),
                body.creditAccountId(), body.amountMinor(), body.currency(), body.reference()));
        ResponseEntity.BodyBuilder b = ResponseEntity.status(r.httpStatus())
                .location(URI.create("/api/v1/transfers/" + r.view().transferId()));
        if (r.replayed()) {
            b.header("Idempotent-Replayed", "true");
        }
        return b.body(r.view());
    }

    @GetMapping("/{transferId}")
    @PreAuthorize("hasAuthority('SCOPE_transfers:read') or hasAuthority('SCOPE_transfers:read-all')")
    TransferView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID transferId) {
        return transfers.get(caller(jwt), transferId);
    }

    private static TransferService.Caller caller(Jwt jwt) {
        Set<String> scopes = new HashSet<>();
        if (jwt.getClaims().get("scope") instanceof String s) {
            scopes.addAll(Arrays.asList(s.split(" ")));
        }
        String client = jwt.getClaimAsString("azp") != null ? jwt.getClaimAsString("azp") : jwt.getSubject();
        Optional<UUID> party = Optional.ofNullable(jwt.getClaimAsString("party_id")).flatMap(v -> {
            try {
                return Optional.of(UUID.fromString(v));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        });
        return new TransferService.Caller(jwt.getSubject() != null ? jwt.getSubject() : "client:" + client, client, party, Set.copyOf(scopes), jwt.getTokenValue());
    }
}
