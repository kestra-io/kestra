package io.kestra.core.events;

import io.kestra.core.queues.event.VNodeDispatchEvent;

/**
 * An {@link Event} on the event dispatch queue, routed to a vNode by its subject, or by its correlation id when it has no subject.
 */
public record EmittedEvent(Event event) implements VNodeDispatchEvent {

    public static final String WAITER_REGISTERED = "kestra.internal.waiter.registered";
    public static final String WAITER_CANCELLED = "kestra.internal.waiter.cancelled";

    @Override
    public String key() {
        return event.subject() != null ? event.subject() : event.causality().correlationId();
    }
}
