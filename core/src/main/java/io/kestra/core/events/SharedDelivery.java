package io.kestra.core.events;

import java.net.URI;
import java.util.Map;

/**
 * A delivery of an {@link Event} to another tenant through a share.
 *
 * @param landingNamespace the namespace of the target tenant the delivered event belongs to
 * @param attachments the attachments of the event as the target tenant reads them
 */
public record SharedDelivery(String shareId, String targetTenantId, String landingNamespace, Map<String, URI> attachments) {
}
