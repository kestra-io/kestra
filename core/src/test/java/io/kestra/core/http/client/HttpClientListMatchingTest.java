package io.kestra.core.http.client;

import java.net.URI;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpClientListMatchingTest {
    @Test
    void shouldRejectUnspecifiedAddressWhenDeniedListIsConfigured() {
        List<String> denied = List.of("127.0.0.0/8");

        assertRejected("http://0.0.0.0:8080/", List.of(), denied);
        assertRejected("http://0:8080/", List.of(), denied);
        assertRejected("http://[::]:8080/", List.of(), denied);
        assertAccepted("http://192.0.2.1:8080/", List.of(), denied);
    }

    @Test
    void shouldRejectIpv6AddressWhenItCarriesADeniedIpv4Address() {
        List<String> denied = List.of("169.254.169.254");

        assertRejected("http://[64:ff9b::a9fe:a9fe]/", List.of(), denied);
        assertRejected("http://[2002:a9fe:a9fe::]/", List.of(), denied);
        assertRejected("http://[::a9fe:a9fe]/", List.of(), denied);
        assertAccepted("http://[64:ff9b::c000:201]/", List.of(), denied);
        assertAccepted("http://[::1]/", List.of(), denied);
    }

    @Test
    void shouldRejectHexadecimalAndOctalHostWhenItReadsAsADeniedAddress() {
        List<String> denied = List.of("127.0.0.0/8", "169.254.169.254");

        assertRejected("http://0x7f.0.0.1/", List.of(), denied);
        assertRejected("http://0177.0.0.1/", List.of(), denied);
        assertRejected("http://017700000001/", List.of(), denied);
        assertRejected("http://0xa9fea9fe/", List.of(), denied);
        assertAccepted("http://0xc0.0.2.1/", List.of(), denied);
    }

    @Test
    void shouldRejectDeniedHostWhenAuthorityHasAnEmptyPort() {
        assertRejected("http://169.254.43518:/latest", List.of(), List.of("169.254.169.254"));
        assertRejected("http://internal_db:/", List.of(), List.of("internal_db"));
    }

    @Test
    void shouldRejectEmptySegmentsAndBackslashWhenDeniedEntryHasPath() {
        List<String> denied = List.of("https://api.example.test/admin");

        assertRejected("https://api.example.test//admin", List.of(), denied);
        assertRejected("https://api.example.test/;x/admin", List.of(), denied);
        assertRejected("https://api.example.test/%5cadmin", List.of(), denied);
        assertRejected("https://api.example.test/%2561dmin", List.of(), denied);
        assertAccepted("https://api.example.test//public", List.of(), denied);
        assertRejected("https://api.example.test//admin", List.of(), List.of("https://api.example.test//admin"));
    }

    @Test
    void shouldRejectBackslashAndDoubleEncodingWhenAllowedEntryHasPath() {
        List<String> allowed = List.of("https://api.example.test/v1/reports");

        assertRejected("https://api.example.test/v1/reports/..%5cadmin", allowed, List.of());
        assertRejected("https://api.example.test/v1/reports/%252e%252e/admin", allowed, List.of());
        assertAccepted("https://api.example.test/v1/reports/a%20b", allowed, List.of());
    }

    private static void assertRejected(String uri, List<String> allowed, List<String> denied) {
        assertThatThrownBy(() -> HttpClient.checkAgainstLists(URI.create(uri), allowed, denied))
            .as(uri)
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertAccepted(String uri, List<String> allowed, List<String> denied) {
        assertThatCode(() -> HttpClient.checkAgainstLists(URI.create(uri), allowed, denied))
            .as(uri)
            .doesNotThrowAnyException();
    }
}
