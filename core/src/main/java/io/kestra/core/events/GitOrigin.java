package io.kestra.core.events;

import io.kestra.core.models.flows.RevisionGit;

import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;

/**
 * The Git commit a change is applied from by Git Sync. While it is in the propagated context, the audit log and the
 * revisions saved by the change record it.
 */
public record GitOrigin(RevisionGit revision) implements PropagatedContextElement {
    public static PropagatedContext.Scope propagate(RevisionGit revision) {
        return PropagatedContext.getOrEmpty().plus(new GitOrigin(revision)).propagate();
    }

    public static RevisionGit current() {
        return PropagatedContext.getOrEmpty().find(GitOrigin.class).map(GitOrigin::revision).orElse(null);
    }
}
