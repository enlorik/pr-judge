package com.prjudge.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(properties = {
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(named = "TEST_POSTGRES_URL", matches = ".+")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class WebhookDeliveryPostgresTest {
    @Autowired WebhookDeliveryRepository deliveries;
    @Autowired PlatformTransactionManager manager;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("TEST_POSTGRES_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("TEST_POSTGRES_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("TEST_POSTGRES_PASSWORD"));
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Test
    void concurrentClaimsHaveExactlyOneWinner() throws Exception {
        String id = UUID.randomUUID().toString();
        var pool = Executors.newFixedThreadPool(2);
        var claimed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> new TransactionTemplate(manager).execute(status -> {
                int count = deliveries.claim(id);
                claimed.countDown();
                await(release);
                return count;
            }));
            await(claimed);
            var second = pool.submit(() -> new TransactionTemplate(manager).execute(status -> {
                secondStarted.countDown();
                return deliveries.claim(id);
            }));
            await(secondStarted);
            release.countDown();
            assertEquals(1, first.get(10, TimeUnit.SECONDS).intValue());
            assertEquals(0, second.get(10, TimeUnit.SECONDS).intValue());
            assertTrue(deliveries.existsById(id));
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    @Test
    void failedTransactionReleasesClaimForRetry() {
        String id = UUID.randomUUID().toString();
        var tx = new TransactionTemplate(manager);
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            assertEquals(1, deliveries.claim(id));
            throw new IllegalStateException("simulated processing failure");
        }));
        assertFalse(deliveries.existsById(id));
        assertEquals(1, tx.execute(status -> deliveries.claim(id)).intValue());
        assertEquals(0, tx.execute(status -> deliveries.claim(id)).intValue());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS), "transaction coordination timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
