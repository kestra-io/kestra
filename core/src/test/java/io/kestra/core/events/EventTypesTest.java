package io.kestra.core.events;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EventTypesTest {

    @Test
    void shouldAcceptLowercaseDottedTypes() {
        assertThat(EventTypes.isValid("com.acme.order.batch_loaded")).isTrue();
    }

    @Test
    void shouldRejectUppercaseOrSingleSegmentTypes() {
        assertThat(EventTypes.isValid("Order.Loaded")).isFalse();
        assertThat(EventTypes.isValid("orders")).isFalse();
        assertThat(EventTypes.isValid(null)).isFalse();
    }

    @Test
    void shouldDetectReservedAndInternalTypes() {
        assertThat(EventTypes.isReserved("kestra.flow.created")).isTrue();
        assertThat(EventTypes.isReserved("com.acme.kestra.x")).isFalse();
        assertThat(EventTypes.isInternal("kestra.internal.waiter.registered")).isTrue();
        assertThat(EventTypes.isInternal("kestra.flow.created")).isFalse();
    }

    @Test
    void shouldMatchExactTypeOrWildcardPrefix() {
        assertThat(EventTypes.matches("com.acme.order.loaded", "com.acme.order.loaded")).isTrue();
        assertThat(EventTypes.matches("com.acme.order.*", "com.acme.order.batch_loaded")).isTrue();
        assertThat(EventTypes.matches("com.acme.order.*", "com.acme.order.batch.loaded")).isTrue();
        assertThat(EventTypes.matches("com.acme.order.*", "com.acme.orders.loaded")).isFalse();
        assertThat(EventTypes.matches("com.acme.order.*", "com.acme.order")).isFalse();
    }

    @Test
    void shouldAcceptExactTypeOrWildcardPrefixAsPattern() {
        assertThat(EventTypes.isValidPattern("com.acme.order.created")).isTrue();
        assertThat(EventTypes.isValidPattern("com.acme.order.*")).isTrue();
        assertThat(EventTypes.isValidPattern("kestra.flow.*")).isFalse();
        assertThat(EventTypes.isValidPattern("kestra.*")).isFalse();
        assertThat(EventTypes.isValidPattern("Not A Type")).isFalse();
        assertThat(EventTypes.isValidPattern(null)).isFalse();
    }

    @Test
    void shouldAcceptSingleSegmentWildcardPatternWhenNotReserved() {
        assertThat(EventTypes.isValidPattern("sales.*")).isTrue();
        assertThat(EventTypes.isValidPattern("kestra.*")).isFalse();
        assertThat(EventTypes.isValidPattern("*")).isFalse();
        assertThat(EventTypes.isValidPattern(".*")).isFalse();
        assertThat(EventTypes.isValidPattern("sales")).isFalse();
    }
}
