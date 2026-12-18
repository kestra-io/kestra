package io.kestra.webserver.services;

import java.util.NoSuchElementException;
import java.util.Optional;

import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.services.FlowService;

import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Checks that an execution can be run again, shared by the execution API and the agent tools.
 */
@Singleton
public class ExecutionReplayService {
    private final FlowRepositoryInterface flowRepository;
    private final FlowService flowService;

    @Inject
    public ExecutionReplayService(final FlowRepositoryInterface flowRepository, final FlowService flowService) {
        this.flowRepository = flowRepository;
        this.flowService = flowService;
    }

    /**
     * Rejects a restart of {@code execution}, onto {@code revision} when set.
     *
     * @throws NoSuchElementException if the flow was deleted, or {@code revision} is set and does not exist or was deleted
     * @throws ConflictException if the flow is disabled
     */
    public void controlRestart(final Execution execution, @Nullable final Integer revision) {
        if (revision != null) {
            controlRevision(execution, revision);
        } else {
            controlFlowLive(execution);
        }
        controlFlowEnabled(execution, revision);
    }

    /**
     * Rejects running {@code execution} again when its flow is disabled: {@code revision} when set, or else the latest published revision.
     *
     * @throws ConflictException if the flow is disabled
     */
    public void controlFlowEnabled(final Execution execution, @Nullable final Integer revision) {
        if (flowService.isDisabled(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), Optional.ofNullable(revision))) {
            throw new ConflictException(
                "Cannot run execution '%s' again: flow '%s.%s' is disabled.".formatted(execution.getId(), execution.getNamespace(), execution.getFlowId())
            );
        }
    }

    /**
     * Rejects running {@code execution} again when its flow was deleted.
     *
     * @throws NoSuchElementException if the flow was deleted
     */
    public void controlFlowLive(final Execution execution) {
        if (!flowService.isLive(execution.getTenantId(), execution.getNamespace(), execution.getFlowId())) {
            throw new NoSuchElementException(
                "Cannot run execution '%s' again: flow '%s.%s' was not found.".formatted(execution.getId(), execution.getNamespace(), execution.getFlowId())
            );
        }
    }

    /**
     * @throws NoSuchElementException if {@code revision} is set and is not a revision of the execution's flow, or that revision or the flow was deleted
     */
    public void controlRevision(final Execution execution, @Nullable final Integer revision) {
        if (revision != null && !isLiveRevision(execution, revision)) {
            throw new NoSuchElementException(
                "Unable to find revision " + revision +
                    " on flow " + execution.getNamespace() + "." + execution.getFlowId()
            );
        }
    }

    private boolean isLiveRevision(Execution execution, Integer revision) {
        Optional<Flow> latest = this.flowRepository.findById(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), Optional.empty());
        if (latest.isEmpty() || revision.equals(latest.get().getRevision())) {
            return latest.isPresent();
        }
        return this.flowRepository.findById(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), Optional.of(revision))
            .filter(flow -> !flow.isDeleted())
            .isPresent();
    }
}
