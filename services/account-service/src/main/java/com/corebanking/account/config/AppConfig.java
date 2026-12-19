package com.corebanking.account.config;

import com.corebanking.account.application.AccountService;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class AppConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** W3C traceparent of the current span, or null when tracing is off. */
    @Bean
    AccountService.TraceContext traceContext(ObjectProvider<Tracer> tracer) {
        return () -> {
            Tracer t = tracer.getIfAvailable();
            Span span = t == null ? null : t.currentSpan();
            if (span == null) {
                return null;
            }
            return "00-" + span.context().traceId() + "-" + span.context().spanId() + "-"
                    + (Boolean.TRUE.equals(span.context().sampled()) ? "01" : "00");
        };
    }
}
