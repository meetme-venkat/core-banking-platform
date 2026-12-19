package com.corebanking.transfer.adapter.out.http;

import com.corebanking.transfer.support.RequestContext;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Outbound HTTP with the platform's rules: 1 s connect / 3 s read timeouts, correlation id forwarded, and one circuit
 * breaker per dependency (resilience4j, metrics exported as resilience4j_circuitbreaker_*).
 */
@Component
class HttpClients {

    private final RestClient.Builder builder;
    private final CircuitBreakerRegistry breakers;

    HttpClients(RestClient.Builder builder, MeterRegistry meters,
                @Value("${transfer.http.connect-timeout:1s}") Duration connect,
                @Value("${transfer.http.read-timeout:3s}") Duration read) {
        HttpClient jdk = HttpClient.newBuilder().connectTimeout(connect).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
        factory.setReadTimeout(read);
        this.builder = builder.clone().requestFactory(factory)
                .requestInterceptor((req, body, exec) -> {
                    req.getHeaders().set("X-Correlation-Id", RequestContext.correlationId());
                    return exec.execute(req, body);
                });
        this.breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(20).minimumNumberOfCalls(10).failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(10)).permittedNumberOfCallsInHalfOpenState(3)
                .build());
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(meters);
    }

    RestClient client(String baseUrl) {
        return builder.clone().baseUrl(baseUrl).build();
    }

    RestClient plain() {
        return builder.clone().build();
    }

    CircuitBreaker breaker(String name) {
        return breakers.circuitBreaker(name);
    }
}
