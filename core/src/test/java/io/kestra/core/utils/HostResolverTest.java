package io.kestra.core.utils;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HostResolverTest {
    private final Map<String, Integer> lookups = new ConcurrentHashMap<>();
    private final AtomicLong nanos = new AtomicLong();
    private final CountDownLatch never = new CountDownLatch(1);

    @AfterEach
    void releaseTheBlockedLookups() {
        never.countDown();
    }

    @Test
    void shouldLookANameUpOnceWithinItsTtl() {
        HostResolver resolver = resolver(Map.of("db.acme.com", Set.of("10.0.0.1")));

        resolver.resolve(List.of("db.acme.com"));
        nanos.addAndGet(HostResolver.POSITIVE_TTL.minusSeconds(1).toNanos());
        Map<String, HostResolver.Lookup> resolved = resolver.resolve(List.of("DB.Acme.com."));

        assertThat(resolved).containsEntry("db.acme.com", HostResolver.Lookup.answered(Set.of("10.0.0.1")));
        assertThat(lookups).containsEntry("db.acme.com", 1);
    }

    @Test
    void shouldLookANameWithNoAddressUpAgainOnceTheNegativeTtlExpired() {
        HostResolver resolver = resolver(Map.of());

        Map<String, HostResolver.Lookup> resolved = resolver.resolve(List.of("gone.acme.com"));
        nanos.addAndGet(HostResolver.NEGATIVE_TTL.plusSeconds(1).toNanos());
        resolver.resolve(List.of("gone.acme.com"));

        assertThat(resolved).containsEntry("gone.acme.com", HostResolver.Lookup.answered(Set.of()));
        assertThat(lookups).containsEntry("gone.acme.com", 2);
    }

    @Test
    void shouldReportATimedOutLookupAsFailedWithinOneDeadlineAndNotCacheIt() {
        HostResolver resolver = new HostResolver(name -> {
            lookups.merge(name, 1, Integer::sum);
            if (name.startsWith("slow")) {
                awaitForever();
            }
            return Set.of("10.0.0.1");
        }, Duration.ofMillis(200), nanos::get);

        long start = System.nanoTime();
        Map<String, HostResolver.Lookup> resolved = resolver.resolve(List.of("slow-1.acme.com", "slow-2.acme.com", "slow-3.acme.com", "fast.acme.com"));
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        resolver.resolve(List.of("slow-1.acme.com"));

        assertThat(resolved).containsEntry("slow-1.acme.com", HostResolver.Lookup.FAILED).containsEntry("fast.acme.com", HostResolver.Lookup.answered(Set.of("10.0.0.1")));
        assertThat(elapsed).isLessThan(600);
        assertThat(lookups).containsEntry("slow-1.acme.com", 2);
    }

    private HostResolver resolver(Map<String, Set<String>> dns) {
        return new HostResolver(name -> {
            lookups.merge(name, 1, Integer::sum);
            return dns.getOrDefault(name, Set.of());
        }, Duration.ofSeconds(2), nanos::get);
    }

    private void awaitForever() {
        try {
            never.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
