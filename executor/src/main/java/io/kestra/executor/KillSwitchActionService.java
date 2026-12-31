package io.kestra.executor;

import java.util.Optional;
import java.util.function.UnaryOperator;

import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKilled;
import io.kestra.core.models.executions.ExecutionKilledExecution;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueException;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Performs kill-switch actions (KILL, CANCEL, IGNORE) on existing executions.
 *
 * <p>
 * Complements {@link io.kestra.core.killswitch.KillSwitchService}, which evaluates
 * <em>whether</em> a kill switch applies. This service performs the resulting <em>action</em>.
 * </p>
 */
@Singleton
@Slf4j
public class KillSwitchActionService {
    private static final String IGNORING_EXECUTION_MSG = "Ignoring execution {} because there is a kill switch on it";
    private static final String CANCELLING_EXECUTION_MSG = "Cancelling execution {} because there is a kill switch on it";
    private static final String KILLING_EXECUTION_MSG = "Killing execution {} because there is a kill switch on it";

    private final ExecutionStateStore executionStateStore;
    private final BroadcastQueueInterface<ExecutionKilled> killQueue;

    @Inject
    public KillSwitchActionService(
        ExecutionStateStore executionStateStore,
        BroadcastQueueInterface<ExecutionKilled> killQueue) {
        this.executionStateStore = executionStateStore;
        this.killQueue = killQueue;
    }

    /**
     * Dispatches the appropriate kill-switch action for an existing execution.
     *
     * @param evaluationType the kill-switch verdict — must not be {@link EvaluationType#PASS}
     * @param tenantId tenant owning the execution
     * @param executionId execution to act on
     * @return the context of the updated execution, which the caller must hand to the executor so that a KILLING
     *         execution is driven to KILLED and a CANCELLED one gets its terminal processing; empty when nothing changed
     */
    public Optional<ExecutorContext> handle(EvaluationType evaluationType, String tenantId, String executionId) {
        return handle(evaluationType, tenantId, executionId, UnaryOperator.identity());
    }

    private Optional<ExecutorContext> handle(EvaluationType evaluationType, String tenantId, String executionId, UnaryOperator<ExecutorContext> whileKilling) {
        return switch (evaluationType) {
            case IGNORE -> {
                log.warn(IGNORING_EXECUTION_MSG, executionId);
                yield Optional.empty();
            }
            case KILL -> {
                log.warn(KILLING_EXECUTION_MSG, executionId);
                yield killExecution(tenantId, executionId, whileKilling);
            }
            case CANCEL -> {
                log.warn(CANCELLING_EXECUTION_MSG, executionId);
                yield cancelExecution(executionId);
            }
            case PASS -> throw new IllegalArgumentException("Cannot act on execution '%s' for a PASS kill-switch verdict.".formatted(executionId));
        };
    }

    public Optional<ExecutorContext> handleIfKillSwitched(EvaluationType evaluationType, String executionId) {
        return handleIfKillSwitched(evaluationType, executionId, UnaryOperator.identity());
    }

    public Optional<ExecutorContext> handleIfKillSwitched(EvaluationType evaluationType, String executionId, UnaryOperator<ExecutorContext> whileKilling) {
        Execution execution = executionStateStore.findByIdWithoutAcl(executionId);
        if (execution == null || !evaluationType.isKillSwitched(execution)) {
            return Optional.empty();
        }
        return handle(evaluationType, execution.getTenantId(), execution.getId(), whileKilling);
    }

    private Optional<ExecutorContext> killExecution(String tenantId, String executionId, UnaryOperator<ExecutorContext> whileKilling) {
        Optional<ExecutorContext> killing = executionStateStore.lock(executionId, execution ->
        {
            if (!execution.getState().isTerminated()) {
                var newExecution = execution.withState(State.Type.KILLING).addLabel(new Label(Label.KILL_SWITCH, "killed"));
                // built from the row as loaded, then moved forward: an ExecutorContext must always
                // carry the cycle-entry execution, which is what tells the cycle that terminated an
                // execution apart from a later one that only observed it terminated
                return whileKilling.apply(new ExecutorContext(execution).withExecution(newExecution, "killSwitch"));
            }
            return null;
        });
        try {
            killQueue.emit(
                ExecutionKilledExecution.builder()
                    .tenantId(tenantId)
                    .executionId(executionId)
                    .isOnKillCascade(true)
                    .state(ExecutionKilled.State.REQUESTED)
                    .build()
            );
        } catch (QueueException e) {
            log.error("Unable to kill the execution {}", executionId, e);
        }
        return killing;
    }

    private Optional<ExecutorContext> cancelExecution(String executionId) {
        return executionStateStore.lock(executionId, execution ->
        {
            if (!execution.getState().isTerminated()) {
                var newExecution = execution.withState(State.Type.CANCELLED).addLabel(new Label(Label.KILL_SWITCH, "cancelled"));
                // see killExecution: keep the cycle-entry execution in the context
                return new ExecutorContext(execution).withExecution(newExecution, "killSwitch");
            }
            return null;
        });
    }
}
