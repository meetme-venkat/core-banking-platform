package com.corebanking.ledger.config;

import com.corebanking.ledger.domain.ErrorCode;
import com.corebanking.ledger.support.RequestContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/** JWT resource server. Only health and Prometheus are open; everything else needs a valid token and a scope. */
@Configuration
@EnableMethodSecurity
class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health/**", "/actuator/prometheus").permitAll()
                        // scope checks before body validation, so callers without the scope learn nothing about the API
                        .requestMatchers(HttpMethod.POST, "/api/v1/postings/*/reversals").hasAuthority("SCOPE_ledger:admin")
                        .requestMatchers(HttpMethod.POST, "/api/v1/postings").hasAnyAuthority("SCOPE_ledger:post", "SCOPE_ledger:admin")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/accounts/*").hasAuthority("SCOPE_ledger:admin")
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> { })
                        .authenticationEntryPoint((req, res, ex) -> write(res, ErrorCode.UNAUTHENTICATED, "A valid bearer token is required"))
                        .accessDeniedHandler((req, res, ex) -> write(res, ErrorCode.ACCESS_DENIED, "Missing permission for this operation")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> write(res, ErrorCode.UNAUTHENTICATED, "A valid bearer token is required"))
                        .accessDeniedHandler((req, res, ex) -> write(res, ErrorCode.ACCESS_DENIED, "Missing permission for this operation")));
        return http.build();
    }

    private static void write(HttpServletResponse res, ErrorCode code, String detail) throws IOException {
        res.setStatus(code.httpStatus());
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        String cid = RequestContext.correlationId();
        res.getWriter().write("{\"type\":\"https://errors.core-banking.example/" + code.name().toLowerCase().replace('_', '-')
                + "\",\"title\":\"" + code.title() + "\",\"status\":" + code.httpStatus()
                + ",\"detail\":\"" + detail + "\",\"errorCode\":\"" + code.name() + "\",\"correlationId\":"
                + (cid == null ? "null" : "\"" + cid + "\"") + "}");
    }
}
