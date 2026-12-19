package com.corebanking.transfer.it;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL and Kafka, shared by every integration test class (started once per JVM). */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "transfer.outbox.poll-interval=200ms",
        "transfer.recovery.interval=300ms", "transfer.recovery.unknown-retry-after=1s", "transfer.recovery.stale-after=3s",
        "transfer.auth.client-secret=test-secret",
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://issuer.invalid"
})
abstract class IntegrationTestBase {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");

    static final FakeDependencies FAKE;

    static {
        POSTGRES.start();
        KAFKA.start();
        try {
            FAKE = new FakeDependencies();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @org.springframework.test.context.DynamicPropertySource
    static void dependencies(org.springframework.test.context.DynamicPropertyRegistry r) {
        r.add("transfer.clients.account-url", FAKE::url);
        r.add("transfer.clients.risk-url", FAKE::url);
        r.add("transfer.clients.ledger-url", FAKE::url);
        r.add("transfer.auth.token-uri", () -> FAKE.url() + "/oauth2/token");
    }
}
