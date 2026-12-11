package io.kestra.core.events;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EmittedEventTest {

    @Test
    void shouldPartitionBySubjectWhenPresent() {
        assertThat(new EmittedEvent(eventWithSubject("s1", "corr")).key()).isEqualTo("s1");
    }

    @Test
    void shouldPartitionByCorrelationIdWhenSubjectIsNull() {
        assertThat(new EmittedEvent(eventWithSubject(null, "corr")).key()).isEqualTo("corr");
    }

    @Test
    void shouldExposeEnvelopeAsVariables() {
        Event event = eventWithSubject("s1", "corr");

        assertThat(event.toVariables())
            .containsEntry("id", "e1")
            .containsEntry("type", "com.acme.order.loaded")
            .containsEntry("subject", "s1")
            .containsEntry("correlationId", "corr")
            .containsKeys("time", "source", "namespace", "data", "attachments");
    }

    private static Event eventWithSubject(String subject, String correlationId) {
        return new Event(
            "e1", "com.acme.order.loaded", "flow/main", subject, Instant.now(), "main", "ns",
            Map.of(), null, Map.of(),
            new EventProducer("flow", "exec", "tr"),
            new EventCausality(correlationId, null, 0),
            false,
            null
        );
    }
}
