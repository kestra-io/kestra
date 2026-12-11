package io.kestra.core.utils;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;

/**
 * Resolves host names to their addresses with a bounded wait: the lookups of one call run in parallel and share one
 * deadline, so a slow resolver costs at most that deadline per call. Answers are cached per lower-cased name, an
 * address for {@link #POSITIVE_TTL} and no address for {@link #NEGATIVE_TTL}; a failed or timed-out lookup is reported as
 * failed for {@link #FAILED_TTL} without looking the name up again. Concurrent calls share the lookup of a name, and a
 * lookup that answers after the deadline is still cached. Thread-safe.
 */
public final class HostResolver {
    public static final Duration DEADLINE = Duration.ofSeconds(2);

    public static final Duration POSITIVE_TTL = Duration.ofMinutes(5);

    public static final Duration NEGATIVE_TTL = Duration.ofMinutes(1);

    public static final Duration FAILED_TTL = Duration.ofSeconds(30);

    private static final int MAX_ENTRIES = 10_000;

    private static final Executor VIRTUAL_THREADS = command -> Thread.ofVirtual().start(command);

    private final Function<String, Set<String>> lookup;
    private final Duration deadline;
    private final Cache<String, Set<String>> answers;
    private final Cache<String, Boolean> failures;
    private final Map<String, CompletableFuture<Set<String>>> inFlight = new ConcurrentHashMap<>();

    public HostResolver() {
        this(HostResolver::dns, DEADLINE);
    }

    /**
     * @param lookup the addresses of a name, empty when it has none; a thrown exception is a failed lookup
     */
    public HostResolver(Function<String, Set<String>> lookup, Duration deadline) {
        this(lookup, deadline, Ticker.systemTicker());
    }

    HostResolver(Function<String, Set<String>> lookup, Duration deadline, Ticker ticker) {
        this.lookup = lookup;
        this.deadline = deadline;
        this.answers = Caffeine.newBuilder()
            .maximumSize(MAX_ENTRIES)
            .ticker(ticker)
            .expireAfter(Expiry.<String, Set<String>> creating((name, addresses) -> addresses.isEmpty() ? NEGATIVE_TTL : POSITIVE_TTL))
            .build();
        this.failures = Caffeine.newBuilder()
            .maximumSize(MAX_ENTRIES)
            .ticker(ticker)
            .expireAfterWrite(FAILED_TTL)
            .build();
    }

    /**
     * @return the lookup of each name, keyed by the name in lower case without a trailing dot
     */
    public Map<String, Lookup> resolve(Collection<String> names) {
        Map<String, Lookup> resolved = new LinkedHashMap<>();
        Map<String, CompletableFuture<Set<String>>> pending = new LinkedHashMap<>();
        names.stream().map(HostResolver::key).distinct().forEach(name -> {
            Set<String> cached = answers.getIfPresent(name);
            if (cached != null) {
                resolved.put(name, Lookup.answered(cached));
            } else if (failures.getIfPresent(name) != null) {
                resolved.put(name, Lookup.FAILED);
            } else {
                pending.put(name, inFlight.computeIfAbsent(name, this::lookUp));
            }
        });
        if (pending.isEmpty()) {
            return resolved;
        }

        try {
            CompletableFuture.allOf(pending.values().toArray(CompletableFuture[]::new)).get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            // each lookup's own outcome is read below
        }

        pending.forEach((name, future) -> {
            if (future.isDone()) {
                inFlight.remove(name, future);
            }
            if (future.isDone() && !future.isCompletedExceptionally()) {
                Set<String> addresses = Set.copyOf(future.join());
                answers.put(name, addresses);
                resolved.put(name, Lookup.answered(addresses));
            } else {
                failures.put(name, true);
                resolved.put(name, Lookup.FAILED);
            }
        });
        return resolved;
    }

    // InetAddress lookups cannot be interrupted, so a timed-out one keeps running and its late answer replaces the failure.
    private CompletableFuture<Set<String>> lookUp(String name) {
        CompletableFuture<Set<String>> future = CompletableFuture.supplyAsync(() -> lookup.apply(name), VIRTUAL_THREADS);
        future.whenComplete((addresses, error) -> {
            inFlight.remove(name, future);
            if (error == null && failures.getIfPresent(name) != null) {
                answers.put(name, Set.copyOf(addresses));
                failures.invalidate(name);
            }
        });
        return future;
    }

    private static String key(String name) {
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("\\.+$", "");
    }

    private static Set<String> dns(String name) {
        try {
            return Arrays.stream(InetAddress.getAllByName(name)).map(InetAddress::getHostAddress).collect(Collectors.toSet());
        } catch (UnknownHostException e) {
            return Set.of();
        }
    }

    /**
     * @param addresses the addresses the name resolved to, empty when it answered with none or failed
     * @param failed whether the lookup timed out or the resolver failed, as opposed to answering
     */
    public record Lookup(Set<String> addresses, boolean failed) {
        public static final Lookup FAILED = new Lookup(Set.of(), true);

        public static Lookup answered(Set<String> addresses) {
            return new Lookup(addresses, false);
        }
    }
}
