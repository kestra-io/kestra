package io.kestra.core.events;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExternalEventsTest {

    @Test
    void shouldAcceptNoTenantWhenBlockIsAbsent() {
        assertThat(ExternalEvents.tenantsOf(null)).isEmpty();
    }

    @Test
    void shouldMatchExactTenantOrPrefix() {
        assertThat(ExternalEvents.matches("sales", "sales")).isTrue();
        assertThat(ExternalEvents.matches("sales", "sales_eu")).isFalse();
        assertThat(ExternalEvents.matches("partner_*", "partner_acme")).isTrue();
        assertThat(ExternalEvents.matches("partner_*", "partners")).isFalse();
        assertThat(ExternalEvents.matches("*", "sales")).isTrue();
    }

    @Test
    void shouldRejectMalformedTenantPattern() {
        assertThat(isValid("*", "sales", "partner_*", "eu-1")).isTrue();
        assertThat(isValid("Sales")).isFalse();
        assertThat(isValid("*_eu")).isFalse();
        assertThat(isValid("sa*les")).isFalse();
        assertThat(isValid("")).isFalse();
    }

    private static boolean isValid(String... tenants) {
        return ExternalEvents.builder().tenants(List.of(tenants)).build().isTenantsValid();
    }
}
