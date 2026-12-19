package com.corebanking.ledger.it;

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
        "ledger.outbox.poll-interval=200ms", "ledger.invariants.initial-delay=1h",
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://issuer.invalid"
})
abstract class IntegrationTestBase {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");

    static {
        POSTGRES.start();
        KAFKA.start();
    }
}
