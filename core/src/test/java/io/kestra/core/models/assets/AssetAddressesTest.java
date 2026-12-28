package io.kestra.core.models.assets;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import io.kestra.core.utils.HostResolver;

import static org.assertj.core.api.Assertions.assertThat;

class AssetAddressesTest {
    private static final Function<Candidate, Collection<String>> ADDRESSES = Candidate::addresses;

    @Test
    void shouldMatchAnExactAddressWithoutAnyLookup() {
        Candidate cloudSql = new Candidate("cloud-sql", List.of("35.189.255.73", "analytics.db.acme.com"));
        Candidate other = new Candidate("other", List.of("10.0.0.9"));
        AtomicInteger lookups = new AtomicInteger();
        HostResolver dns = new HostResolver(name -> {
            lookups.incrementAndGet();
            return Set.of();
        }, Duration.ofSeconds(2));

        AssetAddresses.Match<Candidate> match = AssetAddresses.match("Analytics.DB.Acme.com.", List.of(cloudSql, other), ADDRESSES, dns);

        assertThat(match.unique()).contains(cloudSql);
        assertThat(lookups).hasValue(0);
    }

    @Test
    void shouldMatchACnameToAnEndpointThroughDns() {
        Candidate rds = new Candidate("rds", List.of("analytics-prod.c9akciq32xyz.eu-west-1.rds.amazonaws.com"));
        Candidate other = new Candidate("other", List.of("orders.c9akciq32xyz.eu-west-1.rds.amazonaws.com"));
        HostResolver dns = dns(Map.of(
            "analytics.db.acme.com", Set.of("10.20.0.3"),
            "analytics-prod.c9akciq32xyz.eu-west-1.rds.amazonaws.com", Set.of("10.20.0.3"),
            "orders.c9akciq32xyz.eu-west-1.rds.amazonaws.com", Set.of("10.20.0.4")
        ));

        AssetAddresses.Match<Candidate> match = AssetAddresses.match("analytics.db.acme.com", List.of(rds, other), ADDRESSES, dns);

        assertThat(match.unique()).contains(rds);
    }

    @Test
    void shouldMatchANameAgainstAListOfIpsOnlyThroughDns() {
        Candidate cloudSql = new Candidate("cloud-sql", List.of("35.189.255.73", "10.20.0.3"));
        HostResolver dns = dns(Map.of("analytics.35-189-255-73.sslip.io", Set.of("35.189.255.73")));

        AssetAddresses.Match<Candidate> match = AssetAddresses.match("analytics.35-189-255-73.sslip.io", List.of(cloudSql), ADDRESSES, dns);

        assertThat(match.unique()).contains(cloudSql);
    }

    @Test
    void shouldMatchAnIpAgainstAListOfNamesOnlyThroughDns() {
        Candidate rds = new Candidate("rds", List.of("analytics-prod.c9akciq32xyz.eu-west-1.rds.amazonaws.com"));
        HostResolver dns = dns(Map.of("analytics-prod.c9akciq32xyz.eu-west-1.rds.amazonaws.com", Set.of("10.20.0.3")));

        AssetAddresses.Match<Candidate> match = AssetAddresses.match("10.20.0.3", List.of(rds), ADDRESSES, dns);

        assertThat(match.unique()).contains(rds);
    }

    @Test
    void shouldMatchNoneWhenTwoCandidatesStandForTheHost() {
        Candidate first = new Candidate("first", List.of("10.20.0.3"));
        Candidate second = new Candidate("second", List.of("10.20.0.3"));

        AssetAddresses.Match<Candidate> match = AssetAddresses.match("10.20.0.3", List.of(first, second), ADDRESSES, dns(Map.of()));

        assertThat(match.matches()).containsExactly(first, second);
        assertThat(match.unique()).isEmpty();
    }

    @Test
    void shouldMatchTwoSpellingsOfOneIpv6Address() {
        Candidate server = new Candidate("server", List.of("2001:db8:0:0:0:0:0:1"));

        AssetAddresses.Match<Candidate> match = AssetAddresses.match("2001:DB8::1", List.of(server), ADDRESSES, dns(Map.of()));

        assertThat(match.unique()).contains(server);
    }

    @Test
    void shouldReportTheFailedLookupsOfTheHostAndOfTheCandidates() {
        Candidate rds = new Candidate("rds", List.of("analytics-prod.c9akciq32xyz.eu-west-1.rds.amazonaws.com"));
        HostResolver failing = new HostResolver(name -> {
            throw new IllegalStateException("The resolver is unreachable.");
        }, Duration.ofSeconds(2));

        AssetAddresses.Match<Candidate> match = AssetAddresses.match("analytics.db.acme.com", List.of(rds), ADDRESSES, failing);

        assertThat(match.matches()).isEmpty();
        assertThat(match.hostFailed()).isTrue();
        assertThat(match.failed()).containsExactly(rds);
    }

    private static HostResolver dns(Map<String, Set<String>> records) {
        return new HostResolver(name -> records.getOrDefault(name, Set.of()), Duration.ofSeconds(2));
    }

    private record Candidate(String id, List<String> addresses) {
    }
}
