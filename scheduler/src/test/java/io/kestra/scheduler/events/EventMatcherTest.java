package io.kestra.scheduler.events;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.events.Event;
import io.kestra.core.events.EventCausality;
import io.kestra.core.events.EventProducer;
import io.kestra.core.junit.annotations.KestraTest;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
@Property(name = "kestra.variables.recursive-rendering", value = "true")
class EventMatcherTest {

    private static final String TYPE = "sales.order.created";

    @Inject
    private EventMatcher matcher;

    @Test
    void shouldMatchWhenConditionOnEventIsTrue() {
        assertThat(matcher.matches(meta("{{ trigger.event.data.rows > 0 }}"), event("company.sales", Map.of("rows", 3)))).isTrue();
    }

    @Test
    void shouldNotMatchWhenConditionOnEventIsFalse() {
        assertThat(matcher.matches(meta("{{ trigger.event.data.rows > 0 }}"), event("company.sales", Map.of("rows", 0)))).isFalse();
    }

    @Test
    void shouldMatchWhenConditionIsAbsent() {
        assertThat(matcher.matches(meta(null), event("company.sales", Map.of()))).isTrue();
    }

    @Test
    void shouldMatchWhenConditionUsesFlow() {
        assertThat(matcher.matches(meta("{{ flow.id == 'ship' and flow.namespace == 'company.shipping' and flow.tenantId == 'tenant' }}"), event("company.sales", Map.of()))).isTrue();
    }

    @Test
    void shouldNotMatchWhenTypeDoesNotMatch() {
        EventTriggerMeta meta = new EventTriggerMeta("tenant", "company.shipping", "ship", 1, "on_order", List.of("sales.order.deleted"), null, null, null);

        assertThat(matcher.matches(meta, event("company.sales", Map.of()))).isFalse();
    }

    @Test
    void shouldFilterOnProducerNamespaceWhenConditionUsesIt() {
        EventTriggerMeta meta = meta("{{ trigger.event.namespace == 'sales' or trigger.event.namespace | startsWith('sales.') }}");

        assertThat(matcher.matches(meta, event("sales", Map.of()))).isTrue();
        assertThat(matcher.matches(meta, event("sales.eu", Map.of()))).isTrue();
        assertThat(matcher.matches(meta, event("salesx", Map.of()))).isFalse();
        assertThat(matcher.matches(meta, event("marketing", Map.of()))).isFalse();
    }

    @Test
    void shouldNotMatchAndNotThrowWhenConditionFails() {
        assertThat(matcher.matches(meta("{{ trigger.event.data.missing.field }}"), event("company.sales", Map.of()))).isFalse();
    }

    @Test
    void shouldNotMatchWhenConditionCallsFunctionOutsideRestrictedEngine() {
        assertThat(matcher.matches(meta("{{ now() is not null }}"), event("company.sales", Map.of()))).isFalse();
    }

    @Test
    void shouldNotRenderEventDataWhenRecursiveRenderingIsEnabled() {
        assertThat(matcher.matches(meta("{{ trigger.event.data.flag }}"), event("company.sales", Map.of("flag", "{{ 1 == 0 }}")))).isTrue();
    }

    @Test
    void shouldNotMatchWhenConditionCallsSecret() {
        assertThat(matcher.matches(meta("{{ secret('WEBHOOK_KEY') is not empty }}"), event("company.sales", Map.of()))).isFalse();
    }

    private static EventTriggerMeta meta(String when) {
        return new EventTriggerMeta("tenant", "company.shipping", "ship", 1, "on_order", List.of("sales.order.*"), when, null, null);
    }

    private static Event event(String namespace, Map<String, Object> data) {
        return new Event(
            "event-id",
            TYPE,
            "kestra://tenant/" + namespace + "/producer",
            "order-1",
            Instant.now(),
            "tenant",
            namespace,
            data,
            null,
            Map.of(),
            new EventProducer("producer", "execution-id", "taskrun-id"),
            new EventCausality("correlation-id", null, 0),
            false,
            null
        );
    }
}
