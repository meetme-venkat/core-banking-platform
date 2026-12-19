package com.corebanking.ledger.adapter.in.web;

import com.corebanking.ledger.application.Caller;
import com.corebanking.ledger.application.LedgerService;
import com.corebanking.ledger.application.PostingView;
import com.corebanking.ledger.domain.AccountKind;
import com.corebanking.ledger.domain.Leg;
import com.corebanking.ledger.domain.Side;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class LedgerController {

    private final LedgerService ledger;

    LedgerController(LedgerService ledger) {
        this.ledger = ledger;
    }

    record OpenRequest(@NotNull AccountKind kind, @NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {
    }

    record LegRequest(@NotNull UUID accountId, @NotNull Side side, @Positive long amountMinor,
                      @NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {
    }

    record PostRequest(@NotNull @Pattern(regexp = "[A-Za-z0-9._:-]{1,64}") String postingKey,
                       @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
                       LocalDate valueDate,
                       @NotEmpty @Size(min = 2, max = 50) List<@Valid LegRequest> legs) {
    }

    record ReverseRequest(@NotNull @Pattern(regexp = "[A-Za-z0-9._:-]{1,64}") String reversalKey,
                          @NotNull @Pattern(regexp = "[A-Z][A-Z0-9_]{2,63}") String reasonCode) {
    }

    @PutMapping("/accounts/{accountId}")
    @PreAuthorize("hasAuthority('SCOPE_ledger:admin')")
    ResponseEntity<LedgerService.BalanceView> open(@PathVariable UUID accountId, @Valid @RequestBody OpenRequest body) {
        LedgerService.Result<LedgerService.BalanceView> r = ledger.openAccount(accountId, body.kind(), body.currency());
        return ResponseEntity.status(r.created() ? 201 : 200).body(r.value());
    }

    @GetMapping("/accounts/{accountId}/balance")
    @PreAuthorize("hasAuthority('SCOPE_ledger:read') or hasAuthority('SCOPE_ledger:admin')")
    LedgerService.BalanceView balance(@PathVariable UUID accountId) {
        return ledger.balance(accountId);
    }

    @PostMapping("/postings")
    @PreAuthorize("hasAuthority('SCOPE_ledger:post') or hasAuthority('SCOPE_ledger:admin')")
    ResponseEntity<PostingView> post(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PostRequest body) {
        List<Leg> legs = body.legs().stream().map(l -> new Leg(l.accountId(), l.side(), l.amountMinor(), l.currency())).toList();
        return respond(ledger.post(caller(jwt), new LedgerService.PostCommand(body.postingKey(), body.currency(), body.valueDate(), legs)));
    }

    @PostMapping("/postings/{postingId}/reversals")
    @PreAuthorize("hasAuthority('SCOPE_ledger:admin')")
    ResponseEntity<PostingView> reverse(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postingId,
                                        @Valid @RequestBody ReverseRequest body) {
        return respond(ledger.reverse(caller(jwt), postingId, body.reversalKey(), body.reasonCode()));
    }

    @GetMapping("/postings/{postingId}")
    @PreAuthorize("hasAuthority('SCOPE_ledger:read') or hasAuthority('SCOPE_ledger:post') or hasAuthority('SCOPE_ledger:admin')")
    PostingView posting(@PathVariable UUID postingId) {
        return ledger.posting(postingId);
    }

    @GetMapping("/postings")
    @PreAuthorize("hasAuthority('SCOPE_ledger:read') or hasAuthority('SCOPE_ledger:post') or hasAuthority('SCOPE_ledger:admin')")
    PostingView byKey(@RequestParam @Pattern(regexp = "[A-Za-z0-9._:-]{1,64}") String postingKey) {
        return ledger.postingByKey(postingKey);
    }

    private static ResponseEntity<PostingView> respond(LedgerService.Result<PostingView> r) {
        ResponseEntity.BodyBuilder b = ResponseEntity.status(r.created() ? 201 : 200);
        if (r.created()) {
            b.location(URI.create("/api/v1/postings/" + r.value().postingId()));
        } else {
            b.header("Idempotent-Replayed", "true");
        }
        return b.body(r.value());
    }

    private static Caller caller(Jwt jwt) {
        Set<String> scopes = new HashSet<>();
        Object scope = jwt.getClaims().get("scope");
        if (scope instanceof String s) {
            scopes.addAll(Arrays.asList(s.split(" ")));
        }
        String client = jwt.getClaimAsString("azp") != null ? jwt.getClaimAsString("azp") : jwt.getSubject();
        return new Caller(jwt.getSubject() != null ? jwt.getSubject() : "client:" + client, client, Set.copyOf(scopes));
    }
}
