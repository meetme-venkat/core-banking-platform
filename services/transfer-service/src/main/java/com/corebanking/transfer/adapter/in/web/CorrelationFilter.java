package com.corebanking.transfer.adapter.in.web;

import com.corebanking.transfer.support.RequestContext;
import com.corebanking.transfer.support.UuidV7;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Accepts a well-formed X-Correlation-Id or creates one; gives every request its own request id. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationFilter extends OncePerRequestFilter {

    static final String HEADER = "X-Correlation-Id";
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9-]{8,64}");
    private final Clock clock;

    CorrelationFilter(Clock clock) {
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String incoming = req.getHeader(HEADER);
        String correlationId = incoming != null && SAFE.matcher(incoming).matches() ? incoming : UuidV7.next(clock).toString();
        MDC.put(RequestContext.CORRELATION_ID, correlationId);
        MDC.put(RequestContext.REQUEST_ID, UuidV7.next(clock).toString());
        res.setHeader(HEADER, correlationId);
        try {
            chain.doFilter(req, res);
        } finally {
            MDC.remove(RequestContext.CORRELATION_ID);
            MDC.remove(RequestContext.REQUEST_ID);
            MDC.remove(RequestContext.OPERATION);
            MDC.remove(RequestContext.ERROR_CODE);
        }
    }
}
