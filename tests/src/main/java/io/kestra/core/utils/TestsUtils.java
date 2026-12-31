package io.kestra.core.utils;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Strings;
import com.google.common.io.Files;

import io.kestra.core.exceptions.DeserializationException;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueInterface;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.queues.event.BroadcastEvent;
import io.kestra.core.repositories.LocalFlowRepositoryLoader;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.validations.validator.TenantIdValidator;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;

@Slf4j
abstract public class TestsUtils {
    private static final ThreadLocal<List<Runnable>> queueConsumersCancellations = ThreadLocal.withInitial(ArrayList::new);
    private static final ThreadLocal<List<QueueSubscriber>> subscribers = ThreadLocal.withInitial(ArrayList::new);

    private static final ObjectMapper mapper = JacksonMapper.ofYaml();

    public static void queueConsumersCleanup() {
        queueConsumersCancellations.get().forEach(Runnable::run);
        queueConsumersCancellations.get().clear();
        subscribers.get().forEach(QueueSubscriber::close);
        subscribers.get().clear();
    }

    public static String randomPassword() {
        return IdUtils.create() + "Aa1!";
    }

    public static String randomNamespace(String... prefix) {
        return TestsUtils.randomString(prefix);
    }

    public static String randomTenant(String... prefix) {
        return TestsUtils.randomString(prefix);
    }

    /** A random tenant id padded to the 100-character limit, so the keys built from it are as long as they can get. */
    public static String randomTenantOfMaximumLength() {
        return Strings.padEnd(randomTenant("max-length"), TenantIdValidator.MAX_LENGTH, 'a');
    }

    /** A random namespace padded to the 150-character limit, so the keys built from it are as long as they can get. */
    public static String randomNamespaceOfMaximumLength() {
        return Strings.padEnd(randomNamespace("max-length"), 150, 'a');
    }

    private static String[] stackTraceToParts() {
        // We take the stacktrace from the util caller to troubleshoot more easily
        StackTraceElement stackTraceElement = Thread.currentThread().getStackTrace()[4];
        String[] packageSplit = stackTraceElement.getClassName().split("\\.");
        return new String[] { packageSplit[packageSplit.length - 1].toLowerCase(), stackTraceElement.getMethodName().toLowerCase() };
    }

    public static String randomString(String... prefix) {
        if (prefix.length == 0) {
            prefix = new String[] { String.join("-", stackTraceToParts()) };
        }
        var tenantRegex = "^[a-z0-9][a-z0-9_-]*";
        var validTenantPrefixes = Arrays.stream(prefix)
            .map(s -> s.replaceAll("[.$<>]", "-"))
            .map(String::toLowerCase)
            .peek(p ->
            {
                if (!p.matches(tenantRegex)) {
                    throw new IllegalArgumentException("random tenant prefix %s should match tenant regex %s".formatted(p, tenantRegex));
                }
            }).toList();
        String[] parts = Stream
            .concat(validTenantPrefixes.stream(), Stream.of(IdUtils.create().toLowerCase()))
            .toArray(String[]::new);
        return IdUtils.fromPartsAndSeparator('-', parts);
    }

    public static <T> T map(String path, Class<T> cls) throws IOException {
        URL resource = TestsUtils.class.getClassLoader().getResource(path);
        assert resource != null;

        String read = Files.asCharSource(new File(resource.getFile()), StandardCharsets.UTF_8).read();

        return mapper.readValue(read, cls);
    }

    public static List<FlowWithSource> loads(String tenantId, LocalFlowRepositoryLoader repositoryLoader) throws IOException, URISyntaxException {
        return TestsUtils.loads(tenantId, repositoryLoader, Objects.requireNonNull(TestsUtils.class.getClassLoader().getResource("flows/valids")));
    }

    public static List<FlowWithSource> loads(String tenantId, LocalFlowRepositoryLoader repositoryLoader, URL url) throws IOException, URISyntaxException {
        return repositoryLoader.load(tenantId, url);
    }

    public static List<LogEntry> filterLogs(List<LogEntry> logs, TaskRun taskRun) {
        return logs
            .stream()
            .filter(r -> r.getTaskRunId() != null && r.getTaskRunId().equals(taskRun.getId()))
            .toList();
    }

    public static LogEntry awaitLog(List<LogEntry> logs, Predicate<LogEntry> logMatcher) {
        List<LogEntry> matchingLogs = awaitLogs(logs, logMatcher, (Predicate<Integer>) null);
        return matchingLogs.isEmpty() ? null : matchingLogs.getFirst();
    }

    public static List<LogEntry> awaitLogs(List<LogEntry> logs, Integer exactCount) {
        return awaitLogs(logs, logEntry -> true, exactCount::equals);
    }

    public static List<LogEntry> awaitLogs(List<LogEntry> logs, Predicate<LogEntry> logMatcher, Integer exactCount) {
        return awaitLogs(logs, logMatcher, exactCount::equals);
    }

    public static List<LogEntry> awaitLogs(List<LogEntry> logs, Predicate<LogEntry> logMatcher, Predicate<Integer> countMatcher) {
        AtomicReference<List<LogEntry>> matchingLogs = new AtomicReference<>();
        try {
            Await.until(() ->
            {
                matchingLogs.set(
                    Collections.synchronizedList(logs)
                        .stream()
                        .filter(logMatcher)
                        .collect(Collectors.toList())
                );

                if (countMatcher == null) {
                    return !matchingLogs.get().isEmpty();
                }

                int matchingLogsCount = matchingLogs.get().size();
                return countMatcher.test(matchingLogsCount);
            }, Duration.ofMillis(10), Duration.ofMillis(1000));
        } catch (TimeoutException e) {
        }

        return matchingLogs.get();
    }

    public static Flow mockFlow() {
        return TestsUtils.mockFlow(Thread.currentThread().getStackTrace()[2]);
    }

    private static Flow mockFlow(StackTraceElement caller) {
        return mockFlow(MAIN_TENANT, caller);
    }

    private static Flow mockFlow(String tenant, StackTraceElement caller) {
        return Flow.builder()
            .namespace(caller.getClassName().toLowerCase())
            .id(caller.getMethodName().toLowerCase())
            .tenantId(tenant)
            .revision(1)
            .build();
    }

    public static Execution mockExecution(FlowInterface flow, Map<String, Object> inputs) {
        return TestsUtils.mockExecution(flow, inputs, null);
    }

    public static Execution mockExecution(FlowInterface flow,
        Map<String, Object> inputs,
        Map<String, Object> outputs) {
        return Execution.builder()
            .id(IdUtils.create())
            .tenantId(flow.getTenantId())
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .inputs(inputs)
            .state(new State())
            .outputs(outputs)
            .build()
            .withState(State.Type.RUNNING);
    }

    public static TaskRun mockTaskRun(Execution execution, Task task) {
        return TaskRun.builder()
            .id(IdUtils.create())
            .executionId(execution.getId())
            .namespace(execution.getNamespace())
            .tenantId(execution.getTenantId())
            .flowId(execution.getFlowId())
            .taskId(task.getId())
            .state(new State())
            .build()
            .withState(State.Type.RUNNING);
    }

    public static Map.Entry<ConditionContext, TriggerState> mockTrigger(RunContextFactory runContextFactory, AbstractTrigger trigger) {
        StackTraceElement caller = Thread.currentThread().getStackTrace()[2];
        Flow flow = TestsUtils.mockFlow(caller);

        TriggerState state = TriggerState.of(flow, trigger, 0);

        DefaultRunContext runContext = runContextFactory.initializer()
            .forScheduler((DefaultRunContext) runContextFactory.of(flow, trigger), state.context(), trigger);
        return new AbstractMap.SimpleEntry<>(
            ConditionContext.builder()
                .runContext(runContext)
                .flow(flow)
                .build(),
            state
        );
    }

    public static RunContext mockRunContext(RunContextFactory runContextFactory, Task task, Map<String, Object> inputs) {
        return mockRunContext(MAIN_TENANT, runContextFactory, task, inputs);
    }

    public static RunContext mockRunContext(String tenant, RunContextFactory runContextFactory, Task task, Map<String, Object> inputs) {
        StackTraceElement caller = Thread.currentThread().getStackTrace()[2];

        Flow flow = TestsUtils.mockFlow(tenant, caller);
        Execution execution = TestsUtils.mockExecution(flow, inputs, null);
        TaskRun taskRun = TestsUtils.mockTaskRun(execution, task);

        RunContext runContext = runContextFactory.of(flow, task, execution, taskRun);

        runContextFactory.initializer().forExecutor((DefaultRunContext) runContext);

        return runContext;
    }

    public static <T> Flux<T> receive(QueueInterface<T> queue, Consumer<Either<T, DeserializationException>> consumer) {
        return TestsUtils.receive(queue, null, null, consumer, null);
    }

    public static <T> Flux<T> receive(QueueInterface<T> queue, String consumerGroup, Class<?> queueType, Consumer<Either<T, DeserializationException>> consumer, Duration timeout) {
        List<T> elements = new CopyOnWriteArrayList<>();
        AtomicReference<DeserializationException> exceptionRef = new AtomicReference<>();
        Consumer<Either<T, DeserializationException>> eitherConsumer = (either) ->
        {
            if (either.isLeft()) {
                elements.add(either.getLeft());
            } else {
                exceptionRef.set(either.getRight());
            }

            if (consumer != null) {
                consumer.accept(either);
            }
        };
        Runnable receiveCancellation = queueType == null ? queue.receive(consumerGroup, eitherConsumer, false) : queue.receive(consumerGroup, queueType, eitherConsumer, false);
        queueConsumersCancellations.get().add(receiveCancellation);

        return Flux.<T> create(sink ->
        {
            DeserializationException exception = exceptionRef.get();
            if (exception == null) {
                elements.forEach(sink::next);
                sink.complete();
            } else {
                sink.error(exception);
            }
        })
            .timeout(Optional.ofNullable(timeout).orElse(Duration.ofMinutes(1)))
            .doFinally(signalType -> receiveCancellation.run());
    }

    public static <T extends BroadcastEvent> Flux<T> receive(BroadcastQueueInterface<T> queue, Consumer<Either<T, DeserializationException>> consumer) {
        return TestsUtils.receive(queue, consumer, null);
    }

    public static <T extends BroadcastEvent> Flux<T> receive(BroadcastQueueInterface<T> queue, Consumer<Either<T, DeserializationException>> consumer, Duration timeout) {
        List<T> elements = new CopyOnWriteArrayList<>();
        AtomicReference<DeserializationException> exceptionRef = new AtomicReference<>();
        Consumer<Either<T, DeserializationException>> eitherConsumer = (either) ->
        {
            if (either.isLeft()) {
                elements.add(either.getLeft());
            } else {
                exceptionRef.set(either.getRight());
            }

            if (consumer != null) {
                consumer.accept(either);
            }
        };
        QueueSubscriber<T> receiveCancellation = queue.subscriber().subscribe(eitherConsumer);
        subscribers.get().add(receiveCancellation);

        return Flux.<T> create(sink ->
        {
            DeserializationException exception = exceptionRef.get();
            if (exception == null) {
                elements.forEach(sink::next);
                sink.complete();
            } else {
                sink.error(exception);
            }
        })
            .timeout(Optional.ofNullable(timeout).orElse(Duration.ofMinutes(1)))
            .doFinally(signalType -> receiveCancellation.close());
    }

    public static <T> Property<List<T>> propertyFromList(List<T> list) throws JsonProcessingException {
        return Property.ofExpression(JacksonMapper.ofJson().writeValueAsString(list));
    }

    public static String stringify(Object object) {
        try {
            return JacksonMapper.ofJson().writeValueAsString(object);
        } catch (JsonProcessingException e) {
            log.error("failed to serialize object to json string", e);
            return object != null ? object.toString() : "null";
        }
    }
}
