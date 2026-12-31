package io.kestra.core.services;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.apache.commons.lang3.ClassUtils;
import org.apache.commons.lang3.builder.EqualsBuilder;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Suppliers;

import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InvalidTypeConstraintViolationException;
import io.kestra.core.models.Plugin;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.*;
import io.kestra.core.models.flows.check.Check;
import io.kestra.core.models.flows.input.AssetInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.ExecutableTask;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.topologies.FlowTopology;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.models.triggers.WorkerTriggerInterface;
import io.kestra.core.models.validations.ManualConstraintViolation;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.models.validations.ValidateConstraintViolation;
import io.kestra.core.models.validations.ValidationError;
import io.kestra.core.models.validations.ViolationPaths;
import io.kestra.core.plugins.PluginAutoInstallService;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.plugins.PluginSchemaBundleService;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.ConcurrencyLimitRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.repositories.FlowTopologyRepositoryInterface;
import io.kestra.core.runners.AssetInputResolver;
import io.kestra.core.runners.ConcurrencyLimit;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.pebble.PebbleExpressionService;
import io.kestra.core.runners.pebble.PebbleFunction;
import io.kestra.core.scheduler.events.TriggerCreated;
import io.kestra.core.scheduler.events.TriggerDeleted;
import io.kestra.core.scheduler.events.TriggerEvent;
import io.kestra.core.scheduler.events.TriggerFlowRevisionUpdated;
import io.kestra.core.scheduler.events.TriggerUpdated;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.serializers.ParseReport;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.topologies.FlowTopologyService;
import io.kestra.core.utils.ExecutorsUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.PebbleUtil;
import io.kestra.core.utils.SecretUtils;
import io.kestra.plugin.core.flow.PausableTask;

import io.micronaut.core.annotation.Nullable;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;

/**
 * Provides business logic for manipulating flow objects.
 */
@Singleton
@Slf4j
public class FlowService {
    private static final String AUTO_INSTALL_NOTICE = ". The plugin is not installed yet and will be installed automatically when the flow is saved.";
    private static final Pattern PEBBLE_FUNCTION_PATTERN = Pattern.compile("\\b([a-zA-Z0-9_]+)\\s*\\(");

    @Inject
    protected FlowRepositoryInterface flowRepository; // Used in EE

    @Inject
    private FlowParsingService flowParsingService;

    @Inject
    private ModelValidator modelValidator;

    @Inject
    private FlowTopologyRepositoryInterface flowTopologyRepository;

    @Inject
    private Provider<RunContextFactory> runContextFactory; // Lazy init: avoid circular dependency error.

    @Inject
    private AssetInputResolver assetInputResolver;

    @Inject
    private FlowTopologyService flowTopologyService;

    @Inject
    private BroadcastQueueInterface<FlowInterface> flowQueue;

    @Inject
    private TriggerEventQueue triggerEventQueue;

    @Inject
    private PluginRegistry pluginRegistry;

    @Inject
    private PebbleExpressionService pebbleExpressionService;

    @Inject
    private ConcurrencyLimitRepositoryInterface concurrencyLimitRepository;

    @Inject
    private PluginAutoInstallService pluginAutoInstallService;

    @Inject
    private PluginSchemaBundleService pluginSchemaBundleService;

    @Inject
    private FlowMetaStoreInterface flowMetaStore;

    private final ExecutorService executorService;
    private final ConcurrentHashMap<String, FlowWithSource> pendingTopologyUpdates = new ConcurrentHashMap<>();

    @Inject
    public FlowService(ExecutorsUtils executorsUtils) {
        // Topology computations must not overlap: each one saves a snapshot of every flow, so one that
        // read its snapshot before a related flow was saved would delete the edge computed for that flow.
        this.executorService = executorsUtils.singleThreadExecutor("flow-service");
    }

    @PreDestroy
    void close() throws InterruptedException {
        executorService.shutdown();

        if (!executorService.awaitTermination(10, TimeUnit.SECONDS)) {
            executorService.shutdownNow();
        }
    }

    /**
     * Validates and creates the given flow.
     * <p>
     * The validation of the flow is done from the source, as it will run: the governance applied at runtime is
     * applied first, so a flow whose required properties are supplied by governance stays valid.
     *
     * @param flow The flow.
     * @return The created {@link FlowWithSource}.
     */
    public FlowWithSource create(GenericFlow flow) throws FlowProcessingException, QueueException {
        // FIXME validation is done both here and in the repo
        this.validateFlow(flow);

        FlowWithSource created = flowRepository.create(flow);

        // impact downstream consumers: topology, scheduler, flow metastore, concurrency limit
        impactDownstreamConsumers(created);

        return created;
    }

    /**
     * Validates and updates the given flow.
     * <p>
     * The validation of the flow is done from the source, as it will run: the governance applied at runtime is
     * applied first, so a flow whose required properties are supplied by governance stays valid.
     *
     * @param flow The flow.
     * @return The updated {@link FlowWithSource}.
     */
    public FlowWithSource update(GenericFlow flow, FlowInterface previous) throws FlowProcessingException, QueueException {
        // FIXME validation is done both here and in the repo
        Objects.requireNonNull(previous, "Cannot update a flow with null previous");
        this.validateFlow(flow);

        FlowWithSource updated = flowRepository.update(flow, previous);

        // impact downstream consumers: topology, scheduler and flow metastore
        if (hasChanged(previous, updated)) {
            impactDownstreamConsumers(updated);
        }

        return updated;
    }

    /**
     * Sets the {@code disabled} flag of the flow whose latest revision is {@code latest}. When that revision is a draft,
     * the latest published revision, the one that executes, is updated as well, then the draft is saved again on top of
     * it, still as a draft.
     *
     * @return false when every revision involved was already in the requested state, so nothing was saved
     */
    public boolean setDisabled(FlowWithSource latest, boolean disabled) throws FlowProcessingException, QueueException {
        if (!latest.isDraft()) {
            if (disabled == latest.isDisabled()) {
                return false;
            }
            update(withDisabled(latest, disabled), latest);
            return true;
        }

        Optional<FlowWithSource> published = flowRepository.findByIdWithSourceForExecutionWithoutAcl(latest.getTenantId(), latest.getNamespace(), latest.getId())
            .filter(flow -> disabled != flow.isDisabled());
        // an unparsable draft always reads as enabled, so its source is kept as is rather than edited
        boolean draftChanged = isParsable(latest) && disabled != latest.isDisabled();
        if (published.isEmpty() && !draftChanged) {
            return false;
        }

        FlowInterface previous = latest;
        if (published.isPresent()) {
            previous = update(withDisabled(published.get(), disabled), latest);
        }
        update(draftChanged ? withDisabled(latest, disabled) : toGenericFlow(latest, latest.getSource()), previous);
        return true;
    }

    /**
     * Validates the given flow the way {@link #create(GenericFlow)} and {@link #update(GenericFlow, FlowInterface)} do,
     * without writing it. A draft is only checked for a non-blank source. Missing plugins may be installed as a side effect.
     */
    public void validateFlow(GenericFlow flow) throws FlowProcessingException {
        Objects.requireNonNull(flow, "Cannot create null flow");
        if (flow.getSource() == null || flow.getSource().isBlank()) {
            throw new IllegalArgumentException("Cannot create flow with null or blank source");
        }

        // Strict parsing (unknown / duplicate properties) and constraint validation are both skipped
        // for drafts: they are allowed to be saved invalid and will fail at execution time instead.
        // Use flow.isDraft() (set from the API draft flag) rather than the parsed value,
        // since the draft flag is not part of the YAML source.
        if (!flow.isDraft()) {
            // Best-effort: installed before validation so a save through any server-side path does
            // not fail on a not-yet-installed plugin type; a failed install just leaves the
            // pre-existing "Invalid type" validation error in place.
            pluginAutoInstallService.installMissingPlugins(flow.getSource());
            FlowWithSource parsed = flowParsingService.parse(flow.getTenantId(), flow.getSource(), true);
            modelValidator.validate(flowParsingService.parseForValidation(parsed));
            throwOnCyclicDependency(parsed);
        }
    }

    /**
     * Delete a flow.
     */
    public FlowWithSource delete(FlowWithSource flow) {
        return propagateDeletion(flowRepository.delete(flow));
    }

    /**
     * Same as {@link #delete(FlowWithSource)} but bypasses ACL checks: the caller must have authorized the deletion.
     */
    public FlowWithSource deleteWithoutAcl(FlowWithSource flow) {
        return propagateDeletion(flowRepository.deleteWithoutAcl(flow));
    }

    /**
     * Whether the flow exists and was not deleted, bypassing ACL checks. A flow with only draft revisions is live.
     */
    public boolean isLive(String tenantId, String namespace, String id) {
        return flowRepository.findByIdWithoutAcl(tenantId, namespace, id, Optional.empty())
            .filter(latest -> !latest.isDeleted())
            .isPresent();
    }

    /**
     * Whether {@code revision} when set, or else the latest published revision, is disabled, bypassing ACL checks.
     * A flow with only draft revisions reads its latest draft.
     */
    public boolean isDisabled(String tenantId, String namespace, String id, Optional<Integer> revision) {
        Optional<Flow> flow = revision.isPresent()
            ? flowRepository.findByIdWithoutAcl(tenantId, namespace, id, revision)
            : flowRepository.findByIdForExecutionWithoutAcl(tenantId, namespace, id).or(() -> flowRepository.findByIdWithoutAcl(tenantId, namespace, id, Optional.empty()));
        return flow.filter(Flow::isDisabled).isPresent();
    }

    private FlowWithSource propagateDeletion(FlowWithSource deleted) {
        // impact downstream consumers: topology, scheduler and flow metastore
        try {
            impactDownstreamConsumers(deleted);
        } catch (QueueException e) {
            // TODO tmp fix for git-ee plugin, but we handle in some way this exception in the whole service
            throw new RuntimeException(e);
        }

        return deleted;
    }

    /**
     * Deletes revisions of a flow. Deleting its latest revision deletes the flow itself.
     */
    public void deleteRevisions(FlowWithSource latest, List<Integer> revisions) {
        if (revisions.contains(latest.getRevision())) {
            // must come first, as it reads the previous revisions to find the triggers to remove
            delete(latest);
        }
        flowRepository.deleteRevisions(latest.getTenantId(), latest.getNamespace(), latest.getId(), revisions);
    }

    // overridden in EE
    protected void impactDownstreamConsumers(FlowWithSource flow) throws QueueException {
        // update the topology asynchronously
        pendingTopologyUpdates.put(flow.uidWithoutRevision(), flow);
        executorService.submit(() -> updatePendingTopologies(flow.getTenantId()));

        // compute triggers events for the Scheduler
        recomputeTriggers(flow);

        // send it to the flow queue for the flow metastore
        flowQueue.emit(flow);

        // update concurrency limit if any
        updateConcurrencyLimit(flow);
    }

    private void updatePendingTopologies(String tenantId) {
        // All taken before the flows are loaded, so that a flow saved during the load stays pending for the next run.
        List<FlowWithSource> pending = pendingTopologyUpdates.values().stream()
            .filter(flow -> Objects.equals(flow.getTenantId(), tenantId))
            .map(flow -> pendingTopologyUpdates.remove(flow.uidWithoutRevision()))
            .toList();

        updateTopologies(tenantId, pending);
    }

    @VisibleForTesting
    void updateTopologies(String tenantId, List<FlowWithSource> flows) {
        Supplier<List<FlowWithSource>> liveFlows = Suppliers.memoize(() -> findLiveFlows(tenantId));
        flows.forEach(flow -> updateTopology(flow, liveFlows));
    }

    private List<FlowWithSource> findLiveFlows(String tenantId) {
        // Runs on a background thread with no HTTP request / user context, so the ACL-aware
        // findAllWithSource() would return zero flows in EE: bypass ACLs with findAllWithSourceWithNoAcl().
        return flowRepository.findAllWithSourceWithNoAcl(tenantId)
            .stream()
            .filter(candidate -> !candidate.isDeleted())
            .toList();
    }

    private void updateTopology(FlowWithSource flow, Supplier<List<FlowWithSource>> liveFlows) {
        try {
            // Skips loading every flow of the tenant, which adds up when many flows are deleted at once.
            if (flow.isDeleted() && !isLive(flow.getTenantId(), flow.getNamespace(), flow.getId())) {
                flowTopologyRepository.save(flow, List.of());
                return;
            }

            List<FlowWithSource> allFlows = liveFlows.get();

            // Taken from the same snapshot as the edges, so "does this flow still exist" and "what are its
            // edges" can never be answered from two different states of the repository.
            Optional<FlowWithSource> current = allFlows.stream()
                .filter(candidate -> candidate.uidWithoutRevision().equals(flow.uidWithoutRevision()))
                .findFirst();

            List<FlowTopology> topologies = current
                .map(it -> flowTopologyService.topology(it, allFlows).distinct().toList())
                .orElseGet(List::of);

            // If the flow changed meanwhile, that change scheduled its own recomputation and saving
            // ours would replace a fresher topology with a staler one.
            Optional<FlowWithSource> latest = flowRepository.findByIdWithSourceWithoutAcl(flow.getTenantId(), flow.getNamespace(), flow.getId(), Optional.empty());
            if (!Objects.equals(liveRevision(current), liveRevision(latest))) {
                log.debug("Skipping an outdated flow topology computation for flow '{}'", flow.uidWithoutRevision());
                return;
            }

            flowTopologyRepository.save(flow, topologies);
        } catch (Exception e) {
            // The Future returned by executorService.submit(...) is never get()-ed, so without
            // this log a topology failure would be silently swallowed.
            log.error("Unable to update the flow topology for flow '{}'", flow.uidWithoutRevision(), e);
        }
    }

    private static Integer liveRevision(Optional<? extends FlowInterface> flow) {
        return flow.filter(it -> !it.isDeleted()).map(FlowInterface::getRevision).orElse(null);
    }

    private static boolean hasChanged(@Nullable FlowInterface previous, FlowWithSource saved) {
        return previous == null
            || previous.isDeleted()
            || previous.getRevision() == null
            || !Objects.equals(previous.getRevision(), saved.getRevision());
    }

    private void recomputeTriggers(FlowWithSource flow) {
        var previous = findPreviousPublishedRevision(flow).orElse(null);

        if (flow.isDeleted()) {
            // The delete marker copies a draft's triggers, so use those of the last published revision.
            var scheduled = previous != null && !previous.isDeleted() ? previous : flow;
            ListUtils.emptyOnNull(scheduled.getTriggers()).forEach(
                trigger -> sendTriggerEvent(new TriggerDeleted(TriggerId.of(flow, trigger), flow.getRevision()))
            );
            return;
        }

        // If the previous revision was soft-deleted, the scheduler already dropped its
        // trigger state on TriggerDeleted. Re-creating the flow must emit TriggerCreated
        // so the state is rebuilt; treat it as if there was no previous.
        if (previous != null && previous.isDeleted()) {
            previous = null;
        }

        // A draft revision must stay invisible to the scheduler: it is never picked up implicitly.
        // Emitting trigger lifecycle events pinned to a draft revision would either create trigger
        // state for a brand-new draft flow (firing its schedule) or repoint the scheduler's flow
        // cache at the draft revision, masking the last non-draft revision. Skip recomputation so
        // the scheduler keeps operating on the latest non-draft revision (or nothing, if none exists).
        if (flow.isDraft()) {
            return;
        }

        if (previous != null) {
            FlowService.findRemovedTrigger(flow, previous).forEach(
                trigger -> sendTriggerEvent(new TriggerDeleted(TriggerId.of(flow, trigger), flow.getRevision()))
            );
        }

        if (previous != null && !Objects.equals(previous.getRevision(), flow.getRevision())) {
            FlowService.findUpdatedTrigger(flow, previous).forEach(
                trigger -> sendTriggerEvent(new TriggerUpdated(TriggerId.of(flow, trigger), flow.getRevision()))
            );
            FlowService.findNewTrigger(flow, previous).forEach(
                trigger -> sendTriggerEvent(new TriggerCreated(TriggerId.of(flow, trigger), flow.getRevision()))
            );
            FlowService.findUnchangedTrigger(flow, previous)
                .stream()
                .filter(trigger -> trigger instanceof WorkerTriggerInterface)
                .forEach(
                    trigger -> sendTriggerEvent(new TriggerFlowRevisionUpdated(TriggerId.of(flow, trigger), flow.getRevision()))
                );
            return;
        }

        ListUtils.emptyOnNull(flow.getTriggers()).forEach(
            trigger -> sendTriggerEvent(new TriggerCreated(TriggerId.of(flow, trigger), flow.getRevision()))
        );
    }

    private void updateConcurrencyLimit(FlowWithSource flow) {
        if (flow.isDeleted()) {
            removeConcurrencyLimit(flow);
            return;
        }

        // A draft revision is never picked up by the executor, so it must neither get a live
        // concurrency limit nor remove the one belonging to the live revision.
        if (flow.isDraft()) {
            return;
        }

        if (flow.getConcurrency() == null) {
            removeConcurrencyLimit(flow);
            return;
        }

        var previous = findPreviousPublishedRevision(flow).orElse(null);

        // If the previous revision was soft-deleted, its concurrency limit was already removed:
        // treat this as if there was no previous so a new concurrency limit is re-initialized.
        if (previous != null && previous.isDeleted()) {
            previous = null;
        }

        if (previous == null || previous.getConcurrency() == null) {
            initConcurrencyLimit(flow);
        }
    }

    /**
     * Returns the closest revision before the given one that is not a draft, which is the revision the
     * scheduler and the executor currently reflect, since a draft never impacts them.
     */
    protected Optional<Flow> findPreviousPublishedRevision(FlowInterface flow) {
        // Without ACL, as the side effects of a change must not depend on what its author can read.
        return flowRepository.findLastNonDraftRevisionBeforeWithoutAcl(flow.getTenantId(), flow.getNamespace(), flow.getId(), flow.getRevision());
    }

    private void removeConcurrencyLimit(FlowWithSource flow) {
        var concurrencyLimit = new ConcurrencyLimit(flow.getTenantId(), flow.getNamespace(), flow.getId(), 0);
        concurrencyLimitRepository.delete(concurrencyLimit);
    }

    private void initConcurrencyLimit(FlowWithSource flow) {
        var concurrencyLimit = new ConcurrencyLimit(flow.getTenantId(), flow.getNamespace(), flow.getId(), 0);
        concurrencyLimitRepository.update(concurrencyLimit);
    }

    private void sendTriggerEvent(TriggerEvent event) {
        this.triggerEventQueue.send(event);
    }

    private boolean isAutoInstallable(String typeId) {
        return pluginAutoInstallService.isEnabled() && pluginSchemaBundleService.containsType(typeId);
    }

    /** Parses strictly and scans only a rejected source for its problems, so a valid flow is parsed once. */
    private TolerantParse parseTolerantly(String tenantId, String source) throws FlowProcessingException {
        try {
            return new TolerantParse(flowParsingService.parse(tenantId, source, true), null);
        } catch (FlowProcessingException e) {
            if (!(e.getCause() instanceof ConstraintViolationException)) {
                throw e;
            }
            ParseReport report = YamlParser.scan(source, FlowWithSource.class, "Flow");
            if (!report.hasProblems()) {
                throw e;
            }
            Optional<String> recovered = report.recoveredSource();
            return new TolerantParse(recovered.isPresent() ? flowParsingService.parse(tenantId, recovered.get(), false) : null, report);
        }
    }

    private static String formatValidationError(String message) {
        if (message.startsWith("Illegal flow source:")) {
            // Already formatted by YamlParser, return as-is
            return message;
        } else if (message.startsWith(":")) {
            message = message.substring(1);
        }
        // For other validation errors, provide context
        return "Validation error: " + message;
    }

    /**
     * Evaluates all checks defined in the given flow using the provided inputs.
     * <p>
     * Each check's {@link Check#getWhen()} is evaluated in the context of the flow.
     * If a condition evaluates to {@code false} or fails to evaluate due to a
     * variable error, the corresponding {@link Check} is added to the returned list.
     * </p>
     *
     * @param flow the flow containing the checks to evaluate
     * @param inputs the input values used when evaluating the conditions
     * @return a list of checks whose conditions evaluated to {@code false} or failed to evaluate
     */
    public List<Check> getFailedChecks(Flow flow, Map<String, Object> inputs) {
        return getFailedChecks(flow, inputs, true);
    }

    /**
     * @param exposeEvaluationError whether a check that cannot be evaluated reports why. Pass {@code false} when the
     *        result goes to a caller that is not authenticated, as the cause may quote what the expression read.
     */
    public List<Check> getFailedChecks(Flow flow, Map<String, Object> inputs, boolean exposeEvaluationError) {
        if (!ListUtils.isEmpty(flow.getChecks())) {
            RunContext runContext = runContextFactory.get().of(flow, Map.of("inputs", inputs));
            List<Check> falseConditions = new ArrayList<>();
            for (Check check : flow.getChecks()) {
                try {
                    boolean result = Boolean.TRUE.equals(runContext.renderTyped(check.getWhen()));
                    if (!result) {
                        falseConditions.add(check);
                    }
                } catch (IllegalVariableEvaluationException e) {
                    log.debug(
                        "[tenant: {}] [namespace: {}] [flow: {}] Failed to evaluate check condition. Cause.: {}",
                        flow.getTenantId(),
                        flow.getNamespace(),
                        flow.getId(),
                        e.getMessage(),
                        e
                    );
                    falseConditions.add(
                        Check
                            .builder()
                            .message(exposeEvaluationError ? "Failed to evaluate check condition. Cause: " + e.getMessage() : "Failed to evaluate check condition.")
                            .behavior(Check.Behavior.BLOCK_EXECUTION)
                            .style(Check.Style.ERROR)
                            .build()
                    );
                }
            }
            return falseConditions;
        }
        return List.of();
    }

    /**
     * Validates the given flow sources.
     *
     * @param tenantId The tenant identifier.
     * @param flowSources The flow sources to validate.
     * @return The list of validation constraint violations.
     */
    public List<ValidateConstraintViolation> validate(final String tenantId, final List<FlowSource> flowSources) {
        AtomicInteger index = new AtomicInteger(0);
        List<ValidateConstraintViolation> constraints = new ArrayList<>();
        flowSources.forEach(flowSource ->
        {
            ValidateConstraintViolation.ValidateConstraintViolationBuilder<?, ?> constraintsBuilder = ValidateConstraintViolation.builder();
            constraintsBuilder.index(index.getAndIncrement());
            constraintsBuilder.filename(flowSource.filename());

            try {
                String source = flowSource.content();
                TolerantParse parsed = parseTolerantly(tenantId, source);
                FlowWithSource flow = parsed.flow();
                ParseReport report = parsed.report();
                List<String> relocationInfos = relocations(source).stream().map(relocation -> relocation.from() + " is replaced by " + relocation.to()).toList();
                constraintsBuilder.infos(relocationInfos);

                if (flow == null) {
                    ScanProblems problems = scanProblems(report, List.of());
                    constraintsBuilder.infos(ListUtils.concat(relocationInfos, problems.installNotices()));
                    constraintsBuilder.errors(problems.errors());
                } else {
                    Integer sentRevision = flow.getRevision();
                    if (sentRevision != null) {
                        Integer lastRevision = Optional.ofNullable(flowRepository.lastRevision(tenantId, flow.getNamespace(), flow.getId())).orElse(0);
                        constraintsBuilder.outdated(!sentRevision.equals(lastRevision + 1));
                    }

                    FlowWithSource parsedFlow = flowParsingService.parseForValidation(flow);
                    constraintsBuilder.deprecationPaths(deprecationPaths(parsedFlow));
                    constraintsBuilder.warnings(warnings(parsedFlow, tenantId));
                    constraintsBuilder.flow(flow.getId());
                    constraintsBuilder.namespace(flow.getNamespace());

                    if (report == null) {
                        modelValidator.validate(parsedFlow);
                        throwOnCyclicDependency(parsedFlow);
                    } else {
                        List<ValidationError> violations = modelValidator.isValid(parsedFlow).stream()
                            .flatMap(e -> e.getConstraintViolations().stream())
                            .flatMap(v -> report.locate(v).stream())
                            .toList();
                        ScanProblems problems = scanProblems(report, violations);
                        constraintsBuilder.infos(ListUtils.concat(relocationInfos, problems.installNotices()));
                        if (problems.errors().isEmpty()) {
                            throwOnCyclicDependency(parsedFlow);
                        } else {
                            constraintsBuilder.errors(problems.errors());
                        }
                    }
                }
            } catch (ConstraintViolationException e) {
                constraintsBuilder.errors(ValidationError.ofException(e));
            } catch (FlowProcessingException e) {
                if (e.getCause() instanceof ConstraintViolationException cve) {
                    // A missing plugin type is only recoverable when auto-install is on AND the type
                    // exists in the schema bundle: it is then a simple notice (installed on save); a
                    // type unknown to the bundle is a genuine error.
                    if (cve instanceof InvalidTypeConstraintViolationException invalidType && isAutoInstallable(invalidType.getTypeId())) {
                        constraintsBuilder.infos(List.of(formatValidationError(cve.getMessage()) + AUTO_INSTALL_NOTICE));
                    } else {
                        constraintsBuilder.errors(ValidationError.ofException(cve));
                    }
                } else {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    constraintsBuilder.errors(List.of(ValidationError.of("Unable to validate the flow: " + cause.getMessage())));
                }
            } catch (RuntimeException e) {
                // In case of any error, we add a validation violation so the error is displayed in the UI.
                // We may change that by throwing an internal error and handle it in the UI, but this should not occur except for rare cases
                // in dev like incompatible plugin versions.
                log.error("Unable to validate the flow", e);
                constraintsBuilder.errors(List.of(ValidationError.of("Unable to validate the flow: " + e.getMessage())));
            }

            constraints.add(constraintsBuilder.build());
        });

        return constraints;
    }

    /** Splits the scan's problems into errors and notices, auto-installable plugin types being only notices. */
    private ScanProblems scanProblems(ParseReport report, List<ValidationError> violations) {
        List<ValidationError> errors = new ArrayList<>(report.errors());
        List<String> installNotices = new ArrayList<>();
        for (ParseReport.InvalidType invalidType : report.invalidTypes()) {
            if (isAutoInstallable(invalidType.typeId())) {
                installNotices.add(formatValidationError(invalidType.error().detail()) + AUTO_INSTALL_NOTICE);
            } else {
                errors.add(invalidType.error());
            }
        }
        errors.addAll(violations);
        return new ScanProblems(errors, installNotices);
    }

    public FlowWithSource importFlow(String tenantId, String source) throws FlowProcessingException {
        return this.importFlow(tenantId, source, false);
    }

    public FlowWithSource importFlow(String tenantId, String source, boolean dryRun) throws FlowProcessingException {
        final GenericFlow flow = GenericFlow.fromYaml(tenantId, source);

        // Best-effort, actual imports only: a dry run must keep reporting a missing plugin type as
        // a validation failure without side effects.
        if (!dryRun) {
            pluginAutoInstallService.installMissingPlugins(source);
        }

        Optional<FlowWithSource> maybeExisting = flowRepository.findByIdWithSource(
            flow.getTenantId(),
            flow.getNamespace(),
            flow.getId(),
            Optional.empty(),
            true
        );

        FlowWithSource flowToImport = flowParsingService.parse(flow, true);
        throwOnCyclicDependency(flowToImport);

        if (dryRun) {
            return maybeExisting
                .map(
                    previous -> previous.isSameWithSource(flowToImport) && !previous.isDeleted() ? previous
                        : FlowWithSource.of(flowToImport.toBuilder().revision(previous.getRevision() + 1).build(), source)
                )
                .orElseGet(() -> FlowWithSource.of(flowToImport, source).toBuilder().tenantId(tenantId).revision(1).build());
        } else {
            FlowWithSource saved = maybeExisting
                .map(previous -> flowRepository.update(flow, previous))
                .orElseGet(() -> flowRepository.create(flow));
            if (hasChanged(maybeExisting.orElse(null), saved)) {
                try {
                    impactDownstreamConsumers(saved);
                } catch (QueueException e) {
                    throw new FlowProcessingException(e.getMessage(), e);
                }
            }
            return saved;
        }
    }

    public List<FlowWithSource> findByNamespaceWithSource(String tenantId, String namespace) {
        return flowRepository.findByNamespaceWithSource(tenantId, namespace);
    }

    public List<Flow> findAll(String tenantId) {
        return flowRepository.findAll(tenantId);
    }

    public List<Flow> findByNamespace(String tenantId, String namespace) {
        return flowRepository.findByNamespace(tenantId, namespace);
    }

    public Optional<Flow> findById(String tenantId, String namespace, String flowId) {
        return flowRepository.findById(tenantId, namespace, flowId);
    }

    public Stream<FlowInterface> keepLastVersion(Stream<FlowInterface> stream) {
        return keepLastVersionCollector(stream);
    }

    public List<String> deprecationPaths(Flow flow) {
        return deprecationTraversal("", flow).toList();
    }

    public List<String> warnings(Flow flow, String tenantId) {
        if (flow == null) {
            return Collections.emptyList();
        }

        List<String> warnings = new ArrayList<>(checkValidSubflows(flow, tenantId));

        List<io.kestra.plugin.core.trigger.Flow> flowTriggers = ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .filter(io.kestra.plugin.core.trigger.Flow.class::isInstance)
            .map(io.kestra.plugin.core.trigger.Flow.class::cast)
            .toList();
        flowTriggers.forEach(flowTrigger ->
        {
            if (
                ListUtils.isEmpty(flowTrigger.getDependsOn())
                    && (flowTrigger.getWhen() == null || "true".equals(flowTrigger.getWhen()))
            ) {
                warnings.add(
                    "This flow will be triggered for EVERY execution of EVERY flow on your instance. We recommend adding the dependsOn property to the Flow trigger '" + flowTrigger.getId()
                        + "'."
                );
            }
        });

        flow.resolvableInputs().stream()
            .filter(AssetInput.class::isInstance)
            .map(AssetInput.class::cast)
            .forEach(input -> {
                List<String> ids = input.staticDefaultIds();
                List<String> unknown = ids.isEmpty() ? List.of() : assetInputResolver.unknownIds(tenantId, flow.getNamespace(), input, ids);
                if (!unknown.isEmpty()) {
                    warnings.add("The default of input '%s' refers to assets that do not exist, do not match its filters, or that the flow cannot reach: %s. This is expected if they are created after the flow is saved.".formatted(input.getId(), String.join(", ", unknown)));
                }
            });

        // add warning for runnable properties (timeout, workerSelector, taskCache) when used not in a runnable
        flow.allTasksWithChilds().forEach(task ->
        {
            if (!(task instanceof RunnableTask<?>)) {
                if (task.getTimeout() != null && !(task instanceof PausableTask)) {
                    warnings.add("The task '" + task.getId() + "' cannot use the 'timeout' property as it's only relevant for runnable tasks.");
                }
                if (task.getTaskCache() != null) {
                    warnings.add("The task '" + task.getId() + "' cannot use the 'taskCache' property as it's only relevant for runnable tasks.");
                }
                if (task.getWorkerSelector() != null) {
                    warnings.add("The task '" + task.getId() + "' cannot use the 'workerSelector' property as it's only relevant for runnable tasks.");
                }
            }
        });

        // warn when @PluginProperty(secret=true) fields have plain-text values
        flow.allTasksWithChilds().forEach(
            task -> SecretUtils.validateSecretFields(task)
                .forEach(msg -> warnings.add("Task '" + task.getId() + "': " + msg))
        );
        ListUtils.emptyOnNull(flow.getTriggers()).forEach(
            trigger -> SecretUtils.validateSecretFields(trigger)
                .forEach(msg -> warnings.add("Trigger '" + trigger.getId() + "': " + msg))
        );

        if (pebbleExpressionService != null && flow.getSource() != null) {
            Map<String, PebbleFunction> deprecatedFunctions = pebbleExpressionService.functions().stream()
                .filter(PebbleFunction::deprecated)
                .collect(Collectors.toMap(PebbleFunction::name, f -> f));
            if (!deprecatedFunctions.isEmpty()) {
                PebbleUtil.replaceInBlock(flow.getSource(), block ->
                {
                    Matcher matcher = PEBBLE_FUNCTION_PATTERN.matcher(block);
                    while (matcher.find()) {
                        String fnName = matcher.group(1);
                        PebbleFunction pf = deprecatedFunctions.get(fnName);
                        if (pf != null) {
                            String msg = pf.replacement() != null && !pf.replacement().isBlank()
                                ? "Pebble function '%s' is deprecated. Use '%s' instead.".formatted(fnName, pf.replacement())
                                : "Pebble function '%s' is deprecated.".formatted(fnName);
                            if (!warnings.contains(msg)) {
                                warnings.add(msg);
                            }
                        }
                    }
                    return block;
                });
            }
        }

        return warnings;
    }

    public List<Relocation> relocations(String flowSource) {
        try {
            Map<String, Class<?>> aliases = pluginRegistry.plugins().stream()
                .flatMap(plugin -> plugin.getAliases().values().stream())
                .collect(
                    Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (existing, duplicate) -> existing
                    )
                );
            Map<String, Object> stringObjectMap = JacksonMapper.ofYaml().readValue(flowSource, JacksonMapper.MAP_TYPE_REFERENCE);
            return relocations(aliases, stringObjectMap);
        } catch (JsonProcessingException e) {
            // silent failure (we don't compromise the app / response for warnings)
            return Collections.emptyList();
        }
    }

    // check if subflow is present in given namespace
    public List<String> checkValidSubflows(Flow flow, String tenantId) {
        List<io.kestra.plugin.core.flow.Subflow> subFlows = ListUtils.emptyOnNull(flow.getTasks()).stream()
            .filter(io.kestra.plugin.core.flow.Subflow.class::isInstance)
            .map(io.kestra.plugin.core.flow.Subflow.class::cast)
            .toList();

        List<String> violations = new ArrayList<>();

        subFlows.forEach(subflow ->
        {
            String regex = ".*\\{\\{.+}}.*"; // regex to check if string contains pebble
            String subflowId = subflow.getFlowId();
            String namespace = subflow.getNamespace();
            if ((subflowId != null && subflowId.matches(regex)) || (namespace != null && namespace.matches(regex))) {
                return;
            }
            if (subflowId == null || namespace == null) {
                // those fields are mandatory so the mandatory validation will apply
                return;
            }
            Optional<Flow> optional = findById(tenantId, subflow.getNamespace(), subflow.getFlowId());

            if (optional.isEmpty()) {
                violations.add("The subflow '" + subflow.getFlowId() + "' not found in namespace '" + subflow.getNamespace() + "'.");
            } else if (optional.get().isDisabled()) {
                violations.add("The subflow '" + subflow.getFlowId() + "' is disabled in namespace '" + subflow.getNamespace() + "'.");
            }
        });

        return violations;
    }

    /**
     * Returns a message describing a cross-flow execution cycle the given flow's Subflow tasks and Flow
     * triggers would close, or {@link Optional#empty()} when saving it introduces none.
     * <p>
     * Only edges that fire unconditionally are counted (no {@code disabled}/{@code runIf} on a Subflow
     * task, no {@code when}/{@code conditions} on a Flow trigger or its {@code dependsOn} entries): a
     * cycle gated by a condition may be intentional and terminating, and this cannot decide whether the
     * condition ever goes false. {@code kestra.execution.depth.max-depth}
     * ({@link io.kestra.core.runners.configuration.ExecutionDepthConfiguration}) bounds that case, and
     * any other cycle this static check cannot see, at runtime instead.
     * <p>
     * Templated ({@code {{ }}}) Subflow namespace/flowId, and a {@code dependsOn} entry naming neither
     * namespace nor flowId, are skipped for the same reason.
     */
    private Optional<String> checkCyclicDependency(Flow flow) {
        String root = flow.uidWithoutRevision();

        Map<String, List<String>> edges = new HashMap<>();
        Map<String, String> displayNames = new HashMap<>();
        for (FlowWithSource candidate : flowMetaStore.allLastVersion()) {
            // The flow being saved contributes its own edges below, from the version being saved rather
            // than whatever stale copy the cache may still hold for it.
            if (!Objects.equals(candidate.getTenantId(), flow.getTenantId()) || candidate.uidWithoutRevision().equals(root) || candidate.isDraft()) {
                continue;
            }
            addUnconditionalEdges(candidate, edges, displayNames);
        }
        addUnconditionalEdges(flow, edges, displayNames);

        if (ListUtils.isEmpty(edges.get(root))) {
            return Optional.empty();
        }

        List<String> path = new ArrayList<>(List.of(root));
        if (!findPathToRoot(root, root, edges, path, new HashSet<>(List.of(root)), new HashSet<>())) {
            return Optional.empty();
        }

        return Optional.of(path.stream().map(uid -> displayNames.getOrDefault(uid, uid)).collect(Collectors.joining(" → ")));
    }

    /**
     * Rejects the save with a 422 when {@link #checkCyclicDependency} finds a cross-flow execution cycle.
     */
    private void throwOnCyclicDependency(FlowWithSource flow) {
        checkCyclicDependency(flow).ifPresent(cycle ->
        {
            throw new ConstraintViolationException(
                Collections.singleton(
                    ManualConstraintViolation.of(
                        "Cyclic flow dependency detected: %s. Saving this flow would create an execution loop.".formatted(cycle),
                        flow,
                        FlowWithSource.class,
                        "flow",
                        cycle
                    )
                )
            );
        });
    }

    /**
     * Adds every unconditional Subflow-task and Flow-trigger {@code dependsOn} edge {@code flow}
     * contributes to the cross-flow graph, keyed by {@link FlowInterface#uidWithoutRevision()}, and
     * records a {@code namespace.id} display name for each node touched.
     */
    private static void addUnconditionalEdges(Flow flow, Map<String, List<String>> edges, Map<String, String> displayNames) {
        String from = flow.uidWithoutRevision();
        displayNames.put(from, flow.getNamespace() + "." + flow.getId());

        flow.allTasksWithChilds().stream()
            .filter(task -> task instanceof ExecutableTask<?>)
            .filter(FlowService::isUnconditionalSubflowTask)
            .map(task -> ((ExecutableTask<?>) task).subflowId())
            .filter(subflowId -> subflowId.namespace() != null && subflowId.flowId() != null)
            .filter(subflowId -> !PebbleUtil.containsOpeningBlockDelimiter(subflowId.namespace()) && !PebbleUtil.containsOpeningBlockDelimiter(subflowId.flowId()))
            .forEach(subflowId ->
            {
                String to = FlowId.uidWithoutRevision(flow.getTenantId(), subflowId.namespace(), subflowId.flowId());
                edges.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
                displayNames.putIfAbsent(to, subflowId.namespace() + "." + subflowId.flowId());
            });

        ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .filter(io.kestra.plugin.core.trigger.Flow.class::isInstance)
            .map(io.kestra.plugin.core.trigger.Flow.class::cast)
            .filter(FlowService::isUnconditionalFlowTrigger)
            .flatMap(trigger -> ListUtils.emptyOnNull(trigger.getDependsOn()).stream())
            .filter(FlowService::isUnconditionalDependency)
            .filter(dependency -> dependency.getNamespace() != null && dependency.getFlowId() != null)
            .forEach(dependency ->
            {
                String depFrom = FlowId.uidWithoutRevision(flow.getTenantId(), dependency.getNamespace(), dependency.getFlowId());
                edges.computeIfAbsent(depFrom, k -> new ArrayList<>()).add(from);
                displayNames.putIfAbsent(depFrom, dependency.getNamespace() + "." + dependency.getFlowId());
            });
    }

    private static boolean isUnconditionalSubflowTask(Task task) {
        return !Boolean.TRUE.equals(task.getDisabled()) && (task.getRunIf() == null || "true".equals(task.getRunIf()));
    }

    private static boolean isUnconditionalFlowTrigger(io.kestra.plugin.core.trigger.Flow trigger) {
        return !trigger.isDisabled() && (trigger.getWhen() == null || "true".equals(trigger.getWhen()));
    }

    private static boolean isUnconditionalDependency(io.kestra.plugin.core.trigger.Flow.Dependency dependency) {
        return dependency.getWhen() == null || Property.ofValue("true").equals(dependency.getWhen());
    }

    /**
     * Depth-first search for a path from {@code current} back to {@code root} along {@code edges}, so
     * that {@code checkCyclicDependency} rejects only a save that closes a cycle through the flow being
     * saved — not a save that happens to reach into an unrelated cycle among other flows.
     * <p>
     * {@code visiting} is the current DFS path (a back-edge into it is a cycle not involving root, and
     * must be skipped rather than re-entered, or it recurses forever); {@code deadEnds} is nodes fully
     * explored with no path to root, which is true regardless of which path reached them, so they are
     * never re-explored.
     */
    private static boolean findPathToRoot(String current, String root, Map<String, List<String>> edges, List<String> path, Set<String> visiting, Set<String> deadEnds) {
        for (String next : ListUtils.emptyOnNull(edges.get(current))) {
            if (next.equals(root)) {
                path.add(next);
                return true;
            }
            if (visiting.contains(next) || deadEnds.contains(next)) {
                continue;
            }
            visiting.add(next);
            path.add(next);
            if (findPathToRoot(next, root, edges, path, visiting, deadEnds)) {
                return true;
            }
            path.removeLast();
            visiting.remove(next);
            deadEnds.add(next);
        }

        return false;
    }

    public record Relocation(String from, String to) {
    }

    public record TaskDeprecation(String taskId, String taskType, @Nullable String replacement) {
    }

    public List<TaskDeprecation> findDeprecatedTasks(Flow flow) {
        return flow.allTasksWithChilds().stream()
            .flatMap(task ->
            {
                String taskType = task.getType();
                return pluginRegistry.findMetadataByIdentifier(taskType)
                    .flatMap(metadata ->
                    {
                        // Case 1: task uses a deprecated alias name
                        if (metadata.alias() != null) {
                            boolean replacementDeprecated = Plugin.isDeprecated(metadata.type());
                            String replacement = replacementDeprecated ? null : metadata.type().getName();
                            return Optional.of(new TaskDeprecation(task.getId(), taskType, replacement));
                        }
                        // Case 2: task class itself is annotated @Deprecated
                        if (Plugin.isDeprecated(metadata.type())) {
                            return Optional.of(new TaskDeprecation(task.getId(), taskType, null));
                        }
                        return Optional.empty();
                    })
                    .stream();
            })
            .toList();
    }

    @SuppressWarnings("unchecked")
    private List<Relocation> relocations(Map<String, Class<?>> aliases, Map<String, Object> stringObjectMap) {
        List<Relocation> relocations = new ArrayList<>();
        for (Map.Entry<String, Object> entry : stringObjectMap.entrySet()) {
            if (entry.getValue() instanceof String value && aliases.containsKey(value)) {
                relocations.add(new Relocation(value, aliases.get(value).getName()));
            }

            if (entry.getValue() instanceof Map<?, ?> value) {
                relocations.addAll(relocations(aliases, (Map<String, Object>) value));
            }

            if (entry.getValue() instanceof List<?> value) {
                List<Relocation> listAliases = value.stream().flatMap(item ->
                {
                    if (item instanceof Map<?, ?> map) {
                        return relocations(aliases, (Map<String, Object>) map).stream();
                    }
                    return Stream.empty();
                }).toList();
                relocations.addAll(listAliases);
            }
        }

        return relocations;
    }

    private Stream<String> deprecationTraversal(String prefix, Object object) {
        if (object == null || ClassUtils.isPrimitiveOrWrapper(object.getClass()) || String.class.equals(object.getClass())) {
            return Stream.empty();
        }

        return Stream.concat(
            object.getClass().isAnnotationPresent(Deprecated.class) ? Stream.of(prefix) : Stream.empty(),
            allGetters(object.getClass())
                .flatMap(method ->
                {
                    try {
                        Object fieldValue = method.invoke(object);

                        if (fieldValue instanceof Iterable<?> iterableValue) {
                            fieldValue = StreamSupport.stream(iterableValue.spliterator(), false).toArray(Object[]::new);
                        }

                        String fieldName = method.getName().substring(3, 4).toLowerCase() + method.getName().substring(4);
                        Stream<String> additionalDeprecationPaths = Stream.empty();
                        if (fieldValue instanceof Object[] arrayValue) {
                            additionalDeprecationPaths = IntStream.range(0, arrayValue.length).boxed().flatMap(i -> deprecationTraversal(fieldName + "[%d]".formatted(i), arrayValue[i]));
                        }

                        return Stream.concat(
                            method.isAnnotationPresent(Deprecated.class) && fieldValue != null ? Stream.of(prefix.isEmpty() ? fieldName : prefix + "." + fieldName) : Stream.empty(),
                            additionalDeprecationPaths
                        );
                    } catch (IllegalAccessException | InvocationTargetException e) {
                        // silent failure (we don't compromise the app / response for warnings)
                    }

                    return Stream.empty();
                })
        );
    }

    private Stream<Method> allGetters(Class<?> clazz) {
        return Arrays.stream(clazz.getMethods())
            .filter(m -> !m.getDeclaringClass().equals(Object.class))
            .filter(method -> method.getName().startsWith("get") && method.getName().length() > 3 && method.getParameterCount() == 0)
            .filter(method -> !method.getReturnType().equals(Void.TYPE))
            .filter(method -> !Modifier.isStatic(method.getModifiers()));
    }

    public Collection<FlowInterface> keepLastVersion(List<FlowInterface> flows) {
        return keepLastVersionCollector(flows.stream()).toList();
    }

    public Stream<FlowInterface> keepLastVersionCollector(Stream<FlowInterface> stream) {
        // Use a Map to track the latest version of each flow
        Map<String, FlowInterface> latestFlows = new HashMap<>();

        stream.forEach(flow ->
        {
            String uid = flow.uidWithoutRevision();
            FlowInterface existing = latestFlows.get(uid);

            // Update only if the current flow has a higher revision
            if (existing == null || flow.getRevision() > existing.getRevision()) {
                latestFlows.put(uid, flow);
            } else if (flow.getRevision().equals(existing.getRevision()) && flow.isDeleted()) {
                // Edge case: prefer deleted flow with the same revision
                latestFlows.put(uid, flow);
            }
        });

        // Return the non-deleted flows
        return latestFlows.values().stream().filter(flow -> !flow.isDeleted());
    }

    public boolean removeUnwanted(Flow f, Execution execution) {
        // we don't allow recursive
        return !f.uidWithoutRevision().equals(FlowId.uidWithoutRevision(execution));
    }

    public List<io.kestra.plugin.core.trigger.Flow> flowTriggersReachableBy(Flow flow, Execution execution) {
        if (!removeUnwanted(flow, execution) || flow.isDisabled() || flow instanceof FlowWithException || flow.isDraft()) {
            return List.of();
        }
        return ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .filter(Predicate.not(AbstractTrigger::isDisabled))
            .filter(io.kestra.plugin.core.trigger.Flow.class::isInstance)
            .map(io.kestra.plugin.core.trigger.Flow.class::cast)
            .toList();
    }

    /**
     * Finds the namespace whose access restrictions prevent the Flow triggers of {@code listening} from receiving
     * the given execution. Always empty in OSS, as namespace restrictions are an EE feature.
     *
     * @return the closest blocking namespace, or empty when the execution is not blocked.
     */
    public Optional<String> findNamespaceBlockingFlowTrigger(Flow listening, Execution execution) {
        return Optional.empty();
    }

    private static List<AbstractTrigger> findRemovedTrigger(Flow flow, Flow previous) {
        return ListUtils.emptyOnNull(previous.getTriggers())
            .stream()
            .filter(
                p -> ListUtils.emptyOnNull(flow.getTriggers())
                    .stream()
                    .noneMatch(c -> c.getId().equals(p.getId()))
            )
            .toList();
    }

    private static List<AbstractTrigger> findUpdatedTrigger(Flow flow, Flow previous) {
        return ListUtils.emptyOnNull(flow.getTriggers())
            .stream()
            .filter(
                oldTrigger -> ListUtils.emptyOnNull(previous.getTriggers())
                    .stream()
                    .anyMatch(trigger -> trigger.getId().equals(oldTrigger.getId()) && !EqualsBuilder.reflectionEquals(trigger, oldTrigger))
            )
            .toList();
    }

    private static List<AbstractTrigger> findNewTrigger(Flow flow, Flow previous) {
        return ListUtils.emptyOnNull(flow.getTriggers())
            .stream()
            .filter(
                oldTrigger -> ListUtils.emptyOnNull(previous.getTriggers())
                    .stream()
                    .noneMatch(trigger -> trigger.getId().equals(oldTrigger.getId()))
            )
            .toList();
    }

    @VisibleForTesting
    static List<AbstractTrigger> findUnchangedTrigger(Flow flow, Flow previous) {
        return ListUtils.emptyOnNull(flow.getTriggers())
            .stream()
            .filter(
                current -> ListUtils.emptyOnNull(previous.getTriggers())
                    .stream()
                    .anyMatch(prev -> prev.getId().equals(current.getId()) && EqualsBuilder.reflectionEquals(prev, current))
            )
            .toList();
    }

    public static String cleanupSource(String source) {
        return source.replaceFirst("(?m)^revision: \\d+\n?", "");
    }

    public static String injectDisabled(String source, Boolean disabled) {
        // YAML accepts true/True/yes and their false counterparts, and an unmatched value appends a duplicate key.
        Pattern p = Pattern.compile("^disabled\\s*:.*$", Pattern.MULTILINE);
        if (p.matcher(source).find()) {
            return p.matcher(source).replaceAll(String.format("disabled: %s", disabled));
        }

        return source + String.format("\ndisabled: %s", disabled);
    }

    private static GenericFlow withDisabled(FlowWithSource flow, boolean disabled) {
        return toGenericFlow(flow, disabled == flow.isDisabled() ? flow.getSource() : injectDisabled(flow.getSource(), disabled));
    }

    private static boolean isParsable(FlowWithSource flow) {
        try {
            GenericFlow.fromYaml(flow.getTenantId(), flow.getSource());
            return true;
        } catch (ConstraintViolationException e) {
            return false;
        }
    }

    // A draft whose YAML does not parse is saved with only its identity, as the flow API saves it.
    private static GenericFlow toGenericFlow(FlowWithSource flow, String source) {
        try {
            return GenericFlow.fromYaml(flow.getTenantId(), source).toBuilder().draft(flow.isDraft()).build();
        } catch (ConstraintViolationException e) {
            if (!flow.isDraft()) {
                throw e;
            }
            return GenericFlow.builder()
                .tenantId(flow.getTenantId())
                .namespace(flow.getNamespace())
                .id(flow.getId())
                .source(source)
                .draft(true)
                .build();
        }
    }

    // Used in Git plugin
    public List<Flow> findByNamespacePrefix(String tenantId, String namespacePrefix) {
        return flowRepository.findByNamespacePrefix(tenantId, namespacePrefix);
    }

    /**
     * Gets the executable flow for the given namespace, id, and revision.
     * Warning: this method bypasses ACL so someone with only execution right can create a flow execution
     *
     * @param tenant Rhe tenant ID.
     * @param namespace The flow's namespace.
     * @param id The flow's ID.
     * @param revision The flow's revision.
     * @return The {@link Flow}.
     * @throws NoSuchElementException if the requested flow does not exist.
     * @throws IllegalStateException if the requested flow is not executable.
     */
    public Flow getFlowIfExecutableOrThrow(final String tenant, final String namespace, final String id, final Optional<Integer> revision) {
        if (revision.isPresent()) {
            // For a specific revision, check if the flow has not been deleted: the deletion will only occur on the last revision.
            Optional<Flow> latest = flowRepository.findByIdWithoutAcl(tenant, namespace, id, Optional.empty());
            if (latest.isEmpty() || latest.get().isDeleted()) {
                throw new NoSuchElementException("Requested Flow is not found.");
            }
        }

        // When no revision is specified, we resolve to the latest non-draft revision: drafts are
        // only executable when the caller passes the revision explicitly.
        Optional<Flow> optional = revision.isPresent()
            ? flowRepository.findByIdWithoutAcl(tenant, namespace, id, revision)
            : flowRepository.findByIdForExecutionWithoutAcl(tenant, namespace, id);
        // A delete appends a revision flagged deleted, so the tombstone is reachable only through
        // an explicit revision; the no-revision lookup above already filters it out.
        if (optional.isEmpty() || optional.get().isDeleted()) {
            throw new NoSuchElementException("Requested Flow is not found.");
        }

        Flow flow = optional.get();
        if (flow.isDisabled()) {
            throw new IllegalStateException("Requested Flow is disabled.");
        }

        if (flow instanceof FlowWithException fwe) {
            throw new IllegalStateException("Requested Flow is not valid. Error: " + fwe.getException());
        }
        return flow;
    }

    /**
     * Validates a flow that is about to be executed. Drafts can be saved with constraint violations
     * (missing required fields, invalid patterns, ...) so we re-validate at execution time. The
     * caller decides what to do with the violations - typically: emit a FAILED execution rather than
     * letting the executor blow up later in an opaque way.
     *
     * @param flow The flow to validate.
     * @return The {@link ConstraintViolationException} carrying the violations, or {@link Optional#empty()} if valid.
     */
    public Optional<ConstraintViolationException> validateForExecution(Flow flow) {
        try {
            return modelValidator.isValid(flowParsingService.parseForValidation(flow));
        } catch (FlowProcessingException e) {
            // The flow could not be processed (e.g., unknown plugin). Surface this as a violation
            // so the execution fails with the same error path as other invalid flows.
            return Optional.of(new ConstraintViolationException(e.getMessage(), Set.of()));
        }
    }

    public Stream<FlowTopology> findDependencies(final String tenant, final String namespace, final String id, boolean destinationOnly, boolean expandAll) {
        return expandAll ? recursiveFlowTopology(new ArrayList<>(), tenant, namespace, id, destinationOnly)
            : flowTopologyRepository.findByFlow(tenant, namespace, id, destinationOnly).stream();
    }

    private Stream<FlowTopology> recursiveFlowTopology(List<String> visitedTopologies, String tenantId, String namespace, String id, boolean destinationOnly) {
        var flowTopologies = flowTopologyRepository.findByFlow(tenantId, namespace, id, destinationOnly);

        var visitedNodes = new ArrayList<String>();
        visitedNodes.add(id);
        return flowTopologies.stream()
            // ignore already visited topologies
            .filter(x -> !visitedTopologies.contains(x.uid()))
            .flatMap(topology ->
            {
                visitedTopologies.add(topology.uid());
                Stream<FlowTopology> subTopologies = Stream
                    .of(topology.getDestination(), topology.getSource())
                    // ignore already visited nodes
                    .filter(x -> !visitedNodes.contains(x.getId()))
                    // recursively visit children and parents nodes
                    .flatMap(relationNode ->
                    {
                        visitedNodes.add(relationNode.getId());
                        return recursiveFlowTopology(visitedTopologies, relationNode.getTenantId(), relationNode.getNamespace(), relationNode.getId(), destinationOnly);
                    });
                return Stream.concat(Stream.of(topology), subTopologies);
            });
    }

    private IllegalStateException noRepositoryException() {
        return new IllegalStateException("No repository found. Make sure the `kestra.repository.type` property is set.");
    }

    private record TolerantParse(@Nullable FlowWithSource flow, @Nullable ParseReport report) {
    }

    private record ScanProblems(List<ValidationError> errors, List<String> installNotices) {
    }
}
