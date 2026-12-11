package io.kestra.core.events;

import java.util.List;

/**
 * Finds the other tenants a shareable {@link Event} is delivered to.
 */
public interface EventShareResolver {
    /**
     * @return the deliveries of the event to other tenants, empty when it is not shared
     */
    List<SharedDelivery> resolve(Event event);
}
