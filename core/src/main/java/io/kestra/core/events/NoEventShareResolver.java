package io.kestra.core.events;

import java.util.List;

import jakarta.inject.Singleton;

/**
 * Shares no event: every event stays in its tenant.
 */
@Singleton
public class NoEventShareResolver implements EventShareResolver {
    @Override
    public List<SharedDelivery> resolve(Event event) {
        return List.of();
    }
}
