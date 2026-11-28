package org.uj777.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.concurrent.atomic.AtomicInteger;

// Boots the real application against real Postgres, Mongo and Redis containers, started once per JVM and shared by
// every integration test class (they all share one cached Spring context). Users are unique per test, so tests
// never interfere through shared data.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
public abstract class IntegrationTestBase {

    static final long RING_TIMEOUT_SECONDS = 2;

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:7");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    private static final AtomicInteger USER_SEQ = new AtomicInteger();

    static {
        if (org.testcontainers.DockerClientFactory.instance().isDockerAvailable()) {
            POSTGRES.start();
            MONGO.start();
            REDIS.start();
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.mongodb.uri", () -> MONGO.getReplicaSetUrl("vidchat_it"));
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("jwt.secret", () -> "integration-test-secret-at-least-32-characters");
        registry.add("calls.ring-timeout-seconds", () -> RING_TIMEOUT_SECONDS);
    }

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper objectMapper;

    TestClient client() {
        return new TestClient(port, objectMapper);
    }

    // phone numbers are unique per JVM run and per user: "+9199" + 4 digits of time + 4-digit sequence
    TestClient.User newUser(String tag) {
        int seq = USER_SEQ.incrementAndGet();
        String phone = String.format("+9199%04d%04d", (System.currentTimeMillis() / 1000) % 10_000, seq);
        return client().register(phone, tag + "_" + seq + "_" + (System.nanoTime() % 100_000));
    }
}
