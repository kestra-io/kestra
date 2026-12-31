package io.kestra.core.services;

import io.micronaut.core.annotation.Nullable;

/**
 * Key of the subscribers following an execution, so that an event only ever reaches subscribers of its own tenant.
 */
record FollowedExecution(@Nullable String tenantId, String executionId) {
}
