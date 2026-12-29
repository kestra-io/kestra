package io.kestra.core.models;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AccessScopeTest {
    @Test
    void shouldAllowGrantedNamespaceAndDescendantsOnly() {
        AccessScope scope = AccessScope.namespaces(List.of("company.team"));

        assertThat(scope.allows("company.team")).isTrue();
        assertThat(scope.allows("company.team.sub")).isTrue();
        assertThat(scope.allows("company.team2")).isFalse();
        assertThat(scope.allows("company")).isFalse();
    }

    @Test
    void shouldAllowEverythingGivenGlobalAndNothingGivenDenyAll() {
        assertThat(AccessScope.global().allows("any.namespace")).isTrue();
        assertThat(AccessScope.denyAll().allows("any.namespace")).isFalse();
    }
}
