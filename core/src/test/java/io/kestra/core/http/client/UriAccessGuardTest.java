package io.kestra.core.http.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;

import org.junit.jupiter.api.Test;

class UriAccessGuardTest {
    @Test
    void shouldAllowAnyUriWhenBothListsAreEmpty() {
        assertThat(UriAccessGuard.findViolation(URI.create("https://169.254.169.254/"), List.of(), List.of())).isEmpty();
    }

    @Test
    void shouldRejectUriWhenAddressIsInDeniedCidr() {
        assertThat(UriAccessGuard.findViolation(URI.create("https://169.254.169.254/latest"), List.of(), List.of("169.254.0.0/16"))).isPresent();
    }

    @Test
    void shouldRejectHostNameResolvingToDeniedAddress() {
        assertThat(UriAccessGuard.findViolation(URI.create("https://localhost:8443/"), List.of(), List.of("127.0.0.0/8", "::1/128"))).isPresent();
    }

    @Test
    void shouldRejectUriWhenNotInAllowedList() {
        assertThat(UriAccessGuard.findViolation(URI.create("https://evil.example/"), List.of("*.kestra.internal"), List.of())).isPresent();
    }

    @Test
    void shouldAllowUriMatchingAllowedWildcard() {
        assertThat(UriAccessGuard.findViolation(URI.create("https://prod.kestra.internal/"), List.of("*.kestra.internal"), List.of("10.0.0.0/8"))).isEmpty();
    }

    @Test
    void shouldAcceptUriAsString() {
        assertThat(UriAccessGuard.findViolation("https://169.254.169.254/latest", List.of(), List.of("169.254.0.0/16"))).isPresent();
    }

    @Test
    void shouldRejectInvalidUriString() {
        assertThat(UriAccessGuard.findViolation("not a uri", List.of(), List.of())).isPresent();
    }

    @Test
    void shouldAllowAnyUriWhenListsAreNull() {
        assertThat(UriAccessGuard.findViolation("https://169.254.169.254/latest", (UriAccessLists) null)).isEmpty();
        assertThat(UriAccessGuard.findViolation("https://169.254.169.254/latest", new UriAccessLists() {
            @Override
            public List<String> allowedList() {
                return null;
            }

            @Override
            public List<String> deniedList() {
                return null;
            }
        })).isEmpty();
    }

    @Test
    void shouldRejectAdjacentPathWhenAllowedEntryHasPath() {
        List<String> allowed = List.of("https://api.example.test/v1/reports");

        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports-admin"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports"), allowed, List.of())).isEmpty();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/daily"), allowed, List.of())).isEmpty();
    }

    @Test
    void shouldRejectDotSegmentsWhenAllowedEntryHasPath() {
        List<String> allowed = List.of("https://api.example.test/v1/reports");

        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/../admin"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/%2e%2e/admin"), allowed, List.of())).isPresent();
    }

    @Test
    void shouldRejectDotSegmentsWhenDeniedEntryHasPath() {
        List<String> denied = List.of("https://api.example.test/admin");

        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/x/../admin"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/admin-public"), List.of(), denied)).isEmpty();
    }

    @Test
    void shouldIgnoreDotSegmentsWhenEntryHasNoPath() {
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/a/../b"), List.of("https://api.example.test"), List.of())).isEmpty();
    }

    @Test
    void shouldIgnorePathParametersWhenMatchingDeniedEntryPath() {
        List<String> denied = List.of("https://api.example.test/admin");

        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/admin;x=1"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/x;%5c..%5cadmin"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/x;%252f..%252fadmin"), List.of(), denied)).isPresent();
    }

    @Test
    void shouldKeepPathParametersWhenMatchingAllowedEntryPath() {
        List<String> allowed = List.of("https://api.example.test/v1/reports");

        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/..;x=1/admin"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports;x=1"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports;/admin"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/a;%5c..%5cadmin"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/a;%252f..%252fadmin"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/daily;x=1"), allowed, List.of())).isEmpty();
    }

    @Test
    void shouldMatchEntryEndingWithSlashAsPrefix() {
        List<String> allowed = List.of("https://api.example.test/v1/");

        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports"), allowed, List.of())).isEmpty();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v10/reports"), allowed, List.of())).isPresent();
    }

    @Test
    void shouldRejectUnspecifiedAddressWhenDeniedListIsConfigured() {
        List<String> denied = List.of("127.0.0.0/8");

        assertThat(UriAccessGuard.checkUri(URI.create("http://0.0.0.0:8080/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://0:8080/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://[::]:8080/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://192.0.2.1:8080/"), List.of(), denied)).isEmpty();
    }

    @Test
    void shouldRejectIpv6AddressWhenItCarriesADeniedIpv4Address() {
        List<String> denied = List.of("169.254.169.254");

        assertThat(UriAccessGuard.checkUri(URI.create("http://[64:ff9b::a9fe:a9fe]/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://[2002:a9fe:a9fe::]/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://[::a9fe:a9fe]/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://[64:ff9b::c000:201]/"), List.of(), denied)).isEmpty();
        assertThat(UriAccessGuard.checkUri(URI.create("http://[::1]/"), List.of(), denied)).isEmpty();
    }

    @Test
    void shouldRejectHexadecimalAndOctalHostWhenItReadsAsADeniedAddress() {
        List<String> denied = List.of("127.0.0.0/8", "169.254.169.254");

        assertThat(UriAccessGuard.checkUri(URI.create("http://0x7f.0.0.1/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://0177.0.0.1/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://017700000001/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://0xa9fea9fe/"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://0xc0.0.2.1/"), List.of(), denied)).isEmpty();
    }

    @Test
    void shouldRejectDeniedHostWhenAuthorityHasAnEmptyPort() {
        assertThat(UriAccessGuard.checkUri(URI.create("http://169.254.43518:/latest"), List.of(), List.of("169.254.169.254"))).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("http://internal_db:/"), List.of(), List.of("internal_db"))).isPresent();
    }

    @Test
    void shouldRejectEmptySegmentsAndBackslashWhenDeniedEntryHasPath() {
        List<String> denied = List.of("https://api.example.test/admin");

        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test//admin"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/;x/admin"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/%5cadmin"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/%2561dmin"), List.of(), denied)).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test//public"), List.of(), denied)).isEmpty();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test//admin"), List.of(), List.of("https://api.example.test//admin"))).isPresent();
    }

    @Test
    void shouldRejectBackslashAndDoubleEncodingWhenAllowedEntryHasPath() {
        List<String> allowed = List.of("https://api.example.test/v1/reports");

        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/..%5cadmin"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/%252e%252e/admin"), allowed, List.of())).isPresent();
        assertThat(UriAccessGuard.checkUri(URI.create("https://api.example.test/v1/reports/a%20b"), allowed, List.of())).isEmpty();
    }

    @Test
    void shouldNotReturnTheResolvedAddressWhenHostResolvesToADeniedAddress() {
        assertThat(UriAccessGuard.findViolation(URI.create("https://localhost:8443/"), List.of(), List.of("127.0.0.0/8", "::1/128")))
            .hasValue("The host 'localhost' resolves to an address that is in the denied list.");
    }
}
