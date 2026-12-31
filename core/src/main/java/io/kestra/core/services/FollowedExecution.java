package io.kestra.core.services;


/**
 * Key of the subscribers following an execution, so that an event only ever reaches subscribers of its own tenant.
 */
record FollowedExecution(String tenantId, String executionId) {
}
