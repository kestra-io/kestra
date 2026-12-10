package io.kestra.webserver.services;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import io.kestra.core.async.AsyncOperationProcessedEvent;
import io.kestra.core.async.AsyncOperationsConfiguration;
import io.kestra.core.events.CrudEvent;
import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.exceptions.NotFoundException;
import io.kestra.core.exceptions.ValidationErrorException;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.ExecutionKilled;
import io.kestra.core.models.executions.ExecutionKilledTrigger;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.notification.NotificationService;
import io.kestra.core.notification.model.AsyncOperationType;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.repositories.TriggerRepositoryInterface;
import io.kestra.core.scheduler.events.CreateBackfillTrigger;
import io.kestra.core.scheduler.events.DeleteBackfillTrigger;
import io.kestra.core.scheduler.events.ResetTrigger;
import io.kestra.core.scheduler.events.SetDisableTrigger;
import io.kestra.core.scheduler.events.SetPauseBackfillTrigger;
import io.kestra.core.scheduler.events.TriggerDeleted;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.model.TriggerType;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.server.CoreAsyncOperationType;
import io.kestra.core.services.AsyncOperationWaiter;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.webserver.models.api.ApiAsyncOperationResponse;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Service for managing {@link TriggerState}.
 * <p>
 * Single-action methods block until the emitted domain event is processed (as reported by a matching
 * {@link AsyncOperationProcessedEvent}) and return the refreshed {@link TriggerState}.
 * Bulk methods emit all events under a single {@code operationId} and return an
 * {@link ApiAsyncOperationResponse} so callers can correlate progress.
 * <p>
 * Every change is published as a {@link CrudEvent} of {@link TriggerState}. A single action publishes the state
 * read before and after the scheduler processed it. A bulk action returns before the scheduler processes it, so
 * it publishes, for each trigger it submits, the state read at submission and the state the change is meant to
 * lead to.
 */
@Singleton
public class TriggerStateService {

    private final TriggerRepositoryInterface triggerRepository;
    private final FlowRepositoryInterface flowRepository;
    private final TriggerEventQueue triggerEventQueue;
    private final BroadcastQueueInterface<ExecutionKilled> executionKilledQueue;
    private final AsyncOperationWaiter asyncOperationWaiter;
    private final Duration asyncWaitTimeout;
    private final NotificationService notificationService;
    private final ApplicationEventPublisher<CrudEvent<TriggerState>> eventPublisher;
    private final Clock clock = Clock.systemUTC();

    @Inject
    public TriggerStateService(final TriggerRepositoryInterface triggerRepository,
        final FlowRepositoryInterface flowRepository,
        final TriggerEventQueue triggerEventQueue,
        final BroadcastQueueInterface<ExecutionKilled> executionKilledQueue,
        final AsyncOperationWaiter asyncOperationWaiter,
        final AsyncOperationsConfiguration asyncOperationsConfiguration,
        final NotificationService notificationService,
        final ApplicationEventPublisher<CrudEvent<TriggerState>> eventPublisher) {
        this.triggerRepository = triggerRepository;
        this.flowRepository = flowRepository;
        this.triggerEventQueue = triggerEventQueue;
        this.executionKilledQueue = executionKilledQueue;
        this.asyncOperationWaiter = asyncOperationWaiter;
        this.asyncWaitTimeout = asyncOperationsConfiguration.waitTimeout();
        this.notificationService = notificationService;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Unlocks a trigger and waits for the scheduler to acknowledge the state change.
     *
     * @param trigger the trigger identifier.
     * @return the refreshed trigger state.
     * @throws NotFoundException if the trigger, its flow, or the trigger definition within that flow does not exist.
     * @throws ConflictException if the trigger is already unlocked, is a realtime trigger, or the reset failed.
     */
    public TriggerState unlockTriggerById(final TriggerId trigger) throws NotFoundException, ConflictException {
        TriggerState state = getTriggerState(trigger);
        if (!state.isLocked()) {
            throw new ConflictException("trigger %s is already unlocked".formatted(trigger));
        }
        if (TriggerType.REALTIME.equals(state.getType())) {
            // Locked is the normal running state of a realtime trigger: unlocking it would make the
            // scheduler submit a second instance while the first is still running on a worker.
            throw new ConflictException("trigger %s is a realtime trigger, reset it to kill and restart it".formatted(trigger));
        }
        // Fail fast if the trigger is orphaned otherwise the reset would race the scheduler's orphan-GC.
        validateToggleable(trigger);

        awaitBlockingAction(
            trigger.uid(),
            operationId -> triggerEventQueue.send(new ResetTrigger(trigger).withOperationId(operationId)),
            "Unlock"
        );
        return publishChange(state, refresh(trigger, "unlock"));
    }

    /**
     * Unlocks all locked triggers among the given identifiers. Non-existing, already-unlocked,
     * realtime, and orphaned (flow or trigger definition missing) triggers are silently skipped.
     *
     * @param triggers the trigger identifiers.
     * @return an async-operation response with the count of unlock events emitted.
     */
    public ApiAsyncOperationResponse unlockAllByIds(@Nullable String userId, String tenantId, List<TriggerId> triggers) {
        List<TriggerState> locked = triggers.stream()
            .flatMap(id -> triggerRepository.findByIdWithoutAcl(id).stream())
            .filter(TriggerStateService::isUnlockable)
            .filter(this::isFlowBackedTrigger)
            .toList();
        return submitBatch(
            userId, tenantId, locked, (id, operationId) -> triggerEventQueue.send(new ResetTrigger(id).withOperationId(operationId)),
            CoreAsyncOperationType.TRIGGER_UNLOCK, state -> state.reset(clock)
        );
    }

    /**
     * Unlocks all locked triggers matching the given filters. Realtime and orphaned (flow or
     * trigger definition missing) triggers are silently skipped.
     *
     * @param tenant the tenant identifier.
     * @param filters the query filters.
     * @return an async-operation response with the count of unlock events emitted.
     */
    public ApiAsyncOperationResponse unlockAllMatching(@Nullable String userId, String tenant, List<QueryFilter> filters) {
        List<TriggerState> locked = triggerRepository.find(tenant, filters)
            .filter(TriggerStateService::isUnlockable)
            .filter(this::isFlowBackedTrigger)
            .collectList()
            .blockOptional()
            .orElse(List.of());
        return submitBatch(
            userId, tenant, locked, (id, operationId) -> triggerEventQueue.send(new ResetTrigger(id).withOperationId(operationId)),
            CoreAsyncOperationType.TRIGGER_UNLOCK, state -> state.reset(clock)
        );
    }

    /**
     * Resets a trigger: kills any in-flight execution and waits for the scheduler to acknowledge
     * the reset.
     *
     * @param triggerId the trigger identifier.
     * @return the refreshed trigger state.
     * @throws NotFoundException if the trigger, its flow, or the trigger definition within that flow does not exist.
     * @throws QueueException if the execution-killed event cannot be emitted.
     * @throws ConflictException if the scheduler does not manage the trigger, or if the reset failed.
     */
    public TriggerState resetTrigger(final TriggerId triggerId) throws NotFoundException, QueueException, ConflictException {
        TriggerState before = getTriggerState(triggerId);
        // Fail fast if the trigger is orphaned otherwise the reset would race the scheduler's orphan-GC.
        validateToggleable(triggerId);

        executionKilledQueue.emit(
            ExecutionKilledTrigger.builder()
                // Trigger kills are not processed by the Executor: emit them directly in the
                // EXECUTED state, the only state forwarded to the workers.
                .state(ExecutionKilled.State.EXECUTED)
                .tenantId(triggerId.getTenantId())
                .namespace(triggerId.getNamespace())
                .flowId(triggerId.getFlowId())
                .triggerId(triggerId.getTriggerId())
                .build()
        );
        awaitBlockingAction(
            triggerId.uid(),
            operationId -> triggerEventQueue.send(new ResetTrigger(triggerId).withOperationId(operationId)),
            "Restart"
        );
        return publishChange(before, refresh(triggerId, "restart"));
    }

    /**
     * Creates a backfill and waits for the scheduler to acknowledge.
     *
     * @throws ValidationErrorException if the backfill window is empty, which the scheduler would otherwise
     *         accept and then immediately discard, or if the trigger cannot be backfilled.
     * @throws NotFoundException if the trigger does not exist.
     * @throws ConflictException if the backfill cannot be created.
     */
    public TriggerState createBackfill(TriggerId triggerId, CreateBackfillTrigger.Backfill backfill) throws NotFoundException, ConflictException {
        validateBackfillWindow(backfill);
        TriggerState before = getTriggerState(triggerId);
        validateBackfillable(triggerId, before);
        awaitBlockingAction(
            triggerId.uid(),
            operationId -> triggerEventQueue.send(new CreateBackfillTrigger(triggerId, backfill).withOperationId(operationId)),
            "Create backfill"
        );
        return publishChange(before, refresh(triggerId, "create backfill"));
    }

    /**
     * Pauses or resumes a backfill and waits for the scheduler to acknowledge.
     *
     * @throws NotFoundException if the trigger does not exist.
     * @throws ConflictException if the backfill cannot be updated.
     */
    public TriggerState setBackfillPaused(TriggerId triggerId, boolean paused) throws NotFoundException, ConflictException {
        TriggerState before = getTriggerState(triggerId);
        awaitBlockingAction(
            triggerId.uid(),
            operationId -> triggerEventQueue.send(new SetPauseBackfillTrigger(triggerId, paused).withOperationId(operationId)),
            paused ? "Pause backfill" : "Unpause backfill"
        );
        return publishChange(before, refresh(triggerId, paused ? "pause backfill" : "unpause backfill"));
    }

    /**
     * Pauses backfills for the given triggers. Non-existing triggers are silently skipped.
     */
    public ApiAsyncOperationResponse pauseAllBackfillsByIds(@Nullable String userId, String tenantId, List<TriggerId> triggers) {
        return submitExistingBatch(
            userId, tenantId, triggers, (id, operationId) -> triggerEventQueue.send(new SetPauseBackfillTrigger(id, true).withOperationId(operationId)),
            CoreAsyncOperationType.BACKFILL_PAUSE, state -> withBackfillPaused(state, true)
        );
    }

    /**
     * Pauses backfills for triggers matching the given filters.
     */
    public ApiAsyncOperationResponse pauseAllBackfillsMatching(@Nullable String userId, String tenant, List<QueryFilter> filters) {
        return submitMatching(
            userId, tenant, filters, (id, operationId) -> triggerEventQueue.send(new SetPauseBackfillTrigger(id, true).withOperationId(operationId)),
            CoreAsyncOperationType.BACKFILL_PAUSE, state -> withBackfillPaused(state, true)
        );
    }

    /**
     * Resumes backfills for the given triggers. Non-existing triggers are silently skipped.
     */
    public ApiAsyncOperationResponse resumeAllBackfillsByIds(@Nullable String userId, String tenantId, List<TriggerId> triggers) {
        return submitExistingBatch(
            userId, tenantId, triggers, (id, operationId) -> triggerEventQueue.send(new SetPauseBackfillTrigger(id, false).withOperationId(operationId)),
            CoreAsyncOperationType.BACKFILL_RESUME, state -> withBackfillPaused(state, false)
        );
    }

    /**
     * Resumes backfills for triggers matching the given filters.
     */
    public ApiAsyncOperationResponse resumeAllBackfillsMatching(@Nullable String userId, String tenant, List<QueryFilter> filters) {
        return submitMatching(
            userId, tenant, filters, (id, operationId) -> triggerEventQueue.send(new SetPauseBackfillTrigger(id, false).withOperationId(operationId)),
            CoreAsyncOperationType.BACKFILL_RESUME, state -> withBackfillPaused(state, false)
        );
    }

    /**
     * Deletes the backfill for the given trigger and waits for the scheduler to acknowledge.
     *
     * @throws NotFoundException if the trigger does not exist.
     * @throws ConflictException if the backfill cannot be deleted.
     */
    public TriggerState deleteBackfill(TriggerId triggerId) throws NotFoundException, ConflictException {
        TriggerState before = getTriggerState(triggerId);
        awaitBlockingAction(
            triggerId.uid(),
            operationId -> triggerEventQueue.send(new DeleteBackfillTrigger(triggerId).withOperationId(operationId)),
            "Delete backfill"
        );
        return publishChange(before, refresh(triggerId, "delete backfill"));
    }

    /**
     * Deletes backfills for the given triggers. Non-existing triggers are silently skipped.
     */
    public ApiAsyncOperationResponse deleteAllBackfillsByIds(@Nullable String userId, String tenantId, List<TriggerId> triggers) {
        return submitExistingBatch(
            userId, tenantId, triggers, (id, operationId) -> triggerEventQueue.send(new DeleteBackfillTrigger(id).withOperationId(operationId)),
            CoreAsyncOperationType.BACKFILL_DELETE, this::withoutBackfill
        );
    }

    /**
     * Deletes backfills for triggers matching the given filters.
     */
    public ApiAsyncOperationResponse deleteAllBackfillsMatching(@Nullable String userId, String tenant, List<QueryFilter> filters) {
        return submitMatching(
            userId, tenant, filters, (id, operationId) -> triggerEventQueue.send(new DeleteBackfillTrigger(id).withOperationId(operationId)),
            CoreAsyncOperationType.BACKFILL_DELETE, this::withoutBackfill
        );
    }

    /**
     * Deletes the trigger state and waits for the scheduler to acknowledge.
     * <p>
     * Only orphan state can be deleted. If the flow still declares this trigger, deletion is
     * refused so the schedule is not silently dropped until Kestra restarts.
     *
     * @throws NotFoundException if the trigger state does not exist.
     * @throws ConflictException if the flow still declares the trigger, or the delete failed.
     */
    public void deleteById(TriggerId trigger) throws NotFoundException, ConflictException {
        TriggerState before = getTriggerState(trigger);
        rejectIfStillDeclared(trigger);
        awaitBlockingAction(
            trigger.uid(),
            operationId -> triggerEventQueue.send(new TriggerDeleted(trigger).withOperationId(operationId)),
            "Delete"
        );
        eventPublisher.publishEvent(CrudEvent.delete(before));
    }

    /**
     * Deletes orphan trigger state for the given identifiers. Non-existing and still-declared
     * triggers are silently skipped.
     */
    public ApiAsyncOperationResponse deleteAllByIds(@Nullable String userId, String tenant, List<TriggerId> triggers) {
        List<TriggerState> orphans = triggers.stream()
            .flatMap(id -> triggerRepository.findByIdWithoutAcl(id).stream())
            .filter(state -> !isDeclaredInFlow(state))
            .toList();
        return submitBatch(
            userId, tenant,
            orphans,
            (id, operationId) -> triggerEventQueue.send(new TriggerDeleted(id).withOperationId(operationId)),
            CoreAsyncOperationType.TRIGGER_DELETE, _ -> null
        );
    }

    /**
     * Deletes all triggers matching the given filters.
     */
    public ApiAsyncOperationResponse deleteAllMatching(@Nullable String userId, String tenant, List<QueryFilter> filters) {
        List<TriggerState> orphans = triggerRepository.find(tenant, filters)
            .filter(state -> !isDeclaredInFlow(state))
            .collectList()
            .blockOptional()
            .orElse(List.of());
        return submitBatch(
            userId, tenant,
            orphans,
            (id, operationId) -> triggerEventQueue.send(new TriggerDeleted(id).withOperationId(operationId)),
            CoreAsyncOperationType.TRIGGER_DELETE, _ -> null
        );
    }

    /**
     * Enables or disables a trigger and waits for the scheduler to acknowledge.
     *
     * @param recoverMissedSchedules when {@code true}, missed schedules are recovered on enable according to the
     *        trigger's own configuration; {@code null} or {@code false} means they are skipped.
     * @throws NotFoundException if the flow or trigger does not exist.
     * @throws ConflictException if the scheduler does not manage the trigger, or if the change failed.
     */
    public TriggerState toggleTriggerById(TriggerId trigger, boolean disabled, @Nullable Boolean recoverMissedSchedules) throws NotFoundException, ConflictException {
        validateToggleable(trigger);
        TriggerState before = triggerRepository.findByIdWithoutAcl(trigger).orElse(null);
        awaitBlockingAction(
            trigger.uid(),
            operationId -> triggerEventQueue.send(new SetDisableTrigger(trigger, disabled, recoverMissedSchedules).withOperationId(operationId)),
            "Set disabled"
        );
        return publishChange(before, refresh(trigger, "set-disabled"));
    }

    /**
     * Enables or disables the given triggers. Missing triggers, and triggers the scheduler does not manage, are
     * silently skipped.
     */
    public ApiAsyncOperationResponse toggleAllByIds(@Nullable String userId, String tenantId, List<TriggerId> triggers, boolean disabled, @Nullable Boolean recoverMissedSchedules) {
        List<TriggerState> toggleable = triggers.stream()
            .filter(this::isFlowBackedTrigger)
            .flatMap(id -> triggerRepository.findByIdWithoutAcl(id).stream())
            .toList();
        return submitBatch(
            userId, tenantId,
            toggleable,
            (id, operationId) -> triggerEventQueue.send(new SetDisableTrigger(id, disabled, recoverMissedSchedules).withOperationId(operationId)),
            disabled ? CoreAsyncOperationType.TRIGGER_DISABLE : CoreAsyncOperationType.TRIGGER_ENABLE, state -> withDisabled(state, disabled)
        );
    }

    /**
     * Enables or disables triggers matching the given filters. Triggers the scheduler does not manage are silently
     * skipped.
     */
    public ApiAsyncOperationResponse toggleAllMatching(@Nullable String userId, String tenant, List<QueryFilter> filters, boolean disabled, @Nullable Boolean recoverMissedSchedules) {
        List<TriggerState> toggleable = triggerRepository.find(tenant, filters)
            .filter(this::isFlowBackedTrigger)
            .collectList()
            .blockOptional()
            .orElse(List.of());
        return submitBatch(
            userId, tenant,
            toggleable,
            (id, operationId) -> triggerEventQueue.send(new SetDisableTrigger(id, disabled, recoverMissedSchedules).withOperationId(operationId)),
            disabled ? CoreAsyncOperationType.TRIGGER_DISABLE : CoreAsyncOperationType.TRIGGER_ENABLE, state -> withDisabled(state, disabled)
        );
    }

    /**
     * Rejects a backfill whose window holds no schedule date: the scheduler seeds the backfill cursor just
     * before {@code start} and clears the backfill as soon as the cursor passes {@code end}, so such a
     * backfill would be created and dropped again without ever running.
     */
    private static void validateBackfillWindow(CreateBackfillTrigger.Backfill backfill) {
        if (backfill.start() == null) {
            throw new ValidationErrorException(List.of("The backfill start date is required."));
        }

        if (backfill.end() != null && !backfill.end().isAfter(backfill.start())) {
            throw new ValidationErrorException(
                List.of(
                    "The backfill end date must be after its start date, but got start '%s' and end '%s'."
                        .formatted(backfill.start(), backfill.end())
                )
            );
        }
    }

    /**
     * Rejects a backfill on a trigger the scheduler cannot replay: only a schedule trigger walks the backfill
     * cursor, so on any other type the backfill would be stored and never run. A state saved before the trigger
     * type was recorded carries none, and is left to the scheduler rather than rejected here.
     */
    private static void validateBackfillable(TriggerId triggerId, TriggerState state) {
        if (state.getType() != null && TriggerType.SCHEDULE != state.getType()) {
            throw new ValidationErrorException(
                List.of(
                    "Backfills are only supported on schedule triggers, but trigger %s is '%s'."
                        .formatted(triggerId, state.getType())
                )
            );
        }
    }

    private static boolean isUnlockable(TriggerState state) {
        return state.isLocked() && !TriggerType.REALTIME.equals(state.getType());
    }

    private TriggerState getTriggerState(TriggerId triggerId) throws NotFoundException {
        return triggerRepository.findByIdWithoutAcl(triggerId)
            .orElseThrow(() -> new NotFoundException("Trigger %s not found".formatted(triggerId)));
    }

    private TriggerState refresh(TriggerId triggerId, String action) {
        return triggerRepository.findByIdWithoutAcl(triggerId)
            .orElseThrow(() -> new NoSuchElementException("Trigger disappeared after " + action + ": " + triggerId));
    }

    private void validateToggleable(TriggerId triggerId) throws NotFoundException, ConflictException {
        Flow flow = flowRepository.findById(triggerId.getTenantId(), triggerId.getNamespace(), triggerId.getFlowId())
            .orElseThrow(() -> new NotFoundException("Flow not found for trigger: %s".formatted(triggerId)));

        AbstractTrigger trigger = ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .filter(t -> t.getId().equals(triggerId.getTriggerId()))
            .findFirst()
            .orElseThrow(() -> new NotFoundException("Trigger not found: %s".formatted(triggerId)));

        if (!TriggerType.isEvaluatedByScheduler(TriggerType.from(trigger))) {
            throw new ConflictException(
                "Trigger %s is not managed by the scheduler, change it in the flow source instead.".formatted(triggerId)
            );
        }
    }

    /**
     * Same check as {@link #validateToggleable(TriggerId)}, as a boolean predicate for stream filtering.
     */
    private boolean isFlowBackedTrigger(TriggerId triggerId) {
        try {
            validateToggleable(triggerId);
            return true;
        } catch (NotFoundException | ConflictException e) {
            return false;
        }
    }

    /**
     * Whether the revision the scheduler runs still declares this trigger.
     * <p>
     * {@link FlowRepositoryInterface#findByIdForExecutionWithoutAcl} is that revision: latest
     * non-draft, non-deleted, and not filtered by FLOW ACL. A denied read stays "still declared".
     * {@code findByIdWithoutAcl} would also return a soft-deleted tombstone and a draft, and neither
     * is the revision the scheduler fires.
     */
    private boolean isDeclaredInFlow(TriggerId triggerId) {
        return flowRepository.findByIdForExecutionWithoutAcl(
            triggerId.getTenantId(),
            triggerId.getNamespace(),
            triggerId.getFlowId()
        )
            .map(
                flow -> ListUtils.emptyOnNull(flow.getTriggers()).stream()
                    .anyMatch(trigger -> trigger.getId().equals(triggerId.getTriggerId()))
            )
            .orElse(false);
    }

    /**
     * Deleting state for a trigger the flow still declares unschedules it until Kestra restarts.
     */
    private void rejectIfStillDeclared(TriggerId triggerId) throws ConflictException {
        if (isDeclaredInFlow(triggerId)) {
            throw new ConflictException(
                "Cannot delete trigger '%s' on flow '%s' in namespace '%s' because the flow still declares it."
                    .formatted(triggerId.getTriggerId(), triggerId.getFlowId(), triggerId.getNamespace())
            );
        }
    }

    private ApiAsyncOperationResponse submitExistingBatch(@Nullable String userId, String tenantId, List<TriggerId> triggers, BiConsumer<TriggerId, String> emit,
        AsyncOperationType operationType, UnaryOperator<TriggerState> intended) {
        List<TriggerState> existing = triggers.stream()
            .flatMap(id -> triggerRepository.findByIdWithoutAcl(id).stream())
            .toList();
        return submitBatch(userId, tenantId, existing, emit, operationType, intended);
    }

    /**
     * Submits one event per trigger under a single operation, and publishes each submitted change.
     *
     * @param triggers the state of each trigger, read before its event is sent so the published change does not race the scheduler.
     * @param intended the state the change is meant to lead to, or {@code null} for a deletion.
     */
    private ApiAsyncOperationResponse submitBatch(@Nullable String userId, String tenantId, List<TriggerState> triggers, BiConsumer<TriggerId, String> emit,
        AsyncOperationType operationType, UnaryOperator<TriggerState> intended) {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation(userId, tenantId, operationId, operationType, triggers.stream().map(TriggerId::uid).toList());
        for (TriggerState before : triggers) {
            emit.accept(TriggerId.of(before), operationId);
            publishSubmitted(before, intended.apply(before));
        }
        return new ApiAsyncOperationResponse(operationId, triggers.size());
    }

    private ApiAsyncOperationResponse submitMatching(@Nullable String userId, String tenant, List<QueryFilter> filters, BiConsumer<TriggerId, String> emit, AsyncOperationType operationType,
        UnaryOperator<TriggerState> intended) {
        List<TriggerState> states = triggerRepository.find(tenant, filters)
            .collectList()
            .blockOptional()
            .orElse(List.of());
        return submitBatch(userId, tenant, states, emit, operationType, intended);
    }

    private TriggerState withBackfillPaused(TriggerState state, boolean paused) {
        return state.getBackfill() == null ? state : state.backfill(clock, state.getBackfill().toBuilder().paused(paused).build());
    }

    private TriggerState withoutBackfill(TriggerState state) {
        return state.getBackfill() == null ? state : state.backfill(clock, null);
    }

    private TriggerState withDisabled(TriggerState state, boolean disabled) {
        return state.isDisabled() == disabled ? state : state.disabled(clock, disabled);
    }

    private void publishSubmitted(TriggerState before, @Nullable TriggerState intended) {
        // the same state means there is nothing to change, such as pausing a backfill that does not exist
        if (intended != before) {
            eventPublisher.publishEvent(CrudEvent.of(before, intended));
        }
    }

    private TriggerState publishChange(@Nullable TriggerState before, TriggerState after) {
        eventPublisher.publishEvent(CrudEvent.of(before, after));
        return after;
    }

    /**
     * Submits a trigger event tagged with a fresh {@code operationId} and blocks up to
     * {@link #asyncWaitTimeout} for the matching {@link AsyncOperationProcessedEvent}.
     * <p>
     * Maps the outcome to HTTP semantics:
     * <ul>
     * <li>{@code TimeoutException} → {@link HttpStatus#GATEWAY_TIMEOUT} (504);</li>
     * <li>{@code FAILED} outcome → {@link ConflictException} (409).</li>
     * </ul>
     */
    private void awaitBlockingAction(String itemId, Consumer<String> submit, String actionLabel) throws ConflictException {
        AsyncOperationProcessedEvent processed;
        try {
            processed = asyncOperationWaiter.submitAndWait(itemId, submit, asyncWaitTimeout);
        } catch (TimeoutException e) {
            throw new HttpStatusException(HttpStatus.GATEWAY_TIMEOUT, "Operation timed out waiting for state transition");
        }
        if (processed.outcome() == AsyncOperationProcessedEvent.Outcome.FAILED) {
            throw new ConflictException(actionLabel + " failed: " + processed.error());
        }
    }
}
