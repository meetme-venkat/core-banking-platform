package com.corebanking.account.adapter.in.web;

import com.corebanking.account.application.AccountService;
import com.corebanking.account.application.AccountView;
import com.corebanking.account.application.Caller;
import com.corebanking.account.application.Idempotency;
import com.corebanking.account.application.OpenAccountCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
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
@RequestMapping("/api/v1/accounts")
class AccountController {

    private final AccountService service;

    AccountController(AccountService service) {
        this.service = service;
    }

    record OpenAccountRequest(@NotNull UUID partyId,
                              @NotNull @Pattern(regexp = "CURRENT|SAVINGS") String accountType,
                              @NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {
    }

    record ReasonRequest(@NotNull @Pattern(regexp = "[A-Z][A-Z0-9_]{2,63}") String reasonCode) {
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_accounts:write') or hasAuthority('SCOPE_accounts:admin')")
    ResponseEntity<AccountView> open(@AuthenticationPrincipal Jwt jwt,
                                     @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                     @Valid @RequestBody OpenAccountRequest body) {
        Idempotency.Result<AccountView> r = service.open(Callers.from(jwt), key,
                new OpenAccountCommand(body.partyId(), body.accountType(), body.currency()));
        return respond(r, URI.create("/api/v1/accounts/" + r.value().accountId()));
    }

    @GetMapping("/{accountId}")
    @PreAuthorize("hasAuthority('SCOPE_accounts:read') or hasAuthority('SCOPE_accounts:admin')")
    AccountView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID accountId) {
        return service.get(Callers.from(jwt), accountId);
    }

    @GetMapping("/{accountId}/status")
    @PreAuthorize("hasAuthority('SCOPE_accounts:read-status') or hasAuthority('SCOPE_accounts:read') or hasAuthority('SCOPE_accounts:admin')")
    AccountService.StatusView status(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID accountId) {
        return service.status(Callers.from(jwt), accountId);
    }

    @PostMapping("/{accountId}/activate")
    @PreAuthorize("hasAuthority('SCOPE_accounts:manage') or hasAuthority('SCOPE_accounts:admin')")
    ResponseEntity<AccountView> activate(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID accountId,
                                         @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return respond(service.activate(Callers.from(jwt), key, accountId), null);
    }

    @PostMapping("/{accountId}/block")
    @PreAuthorize("hasAuthority('SCOPE_accounts:manage') or hasAuthority('SCOPE_accounts:admin')")
    ResponseEntity<AccountView> block(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID accountId,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                      @Valid @RequestBody ReasonRequest body) {
        return respond(service.block(Callers.from(jwt), key, accountId, body.reasonCode()), null);
    }

    @PostMapping("/{accountId}/unblock")
    @PreAuthorize("hasAuthority('SCOPE_accounts:manage') or hasAuthority('SCOPE_accounts:admin')")
    ResponseEntity<AccountView> unblock(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID accountId,
                                        @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return respond(service.unblock(Callers.from(jwt), key, accountId), null);
    }

    @PostMapping("/{accountId}/close")
    @PreAuthorize("hasAuthority('SCOPE_accounts:manage') or hasAuthority('SCOPE_accounts:admin')")
    ResponseEntity<AccountView> close(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID accountId,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                      @Valid @RequestBody ReasonRequest body) {
        return respond(service.close(Callers.from(jwt), key, accountId, body.reasonCode()), null);
    }

    private static ResponseEntity<AccountView> respond(Idempotency.Result<AccountView> r, URI location) {
        ResponseEntity.BodyBuilder b = ResponseEntity.status(r.httpStatus());
        if (location != null) {
            b.location(location);
        }
        if (r.replayed()) {
            b.header("Idempotent-Replayed", "true");
        }
        return b.body(r.value());
    }
}
