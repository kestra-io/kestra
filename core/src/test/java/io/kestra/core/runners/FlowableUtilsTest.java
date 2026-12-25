package io.kestra.core.runners;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.NextTaskRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.Either;
import io.kestra.plugin.core.debug.Return;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MicronautTest
class FlowableUtilsTest {

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void resolveSequentialNexts_shouldNotSkipTaskWhenPreviousFlowableProducesMultipleTaskRuns() {
        // Given
        Execution base = Execution.builder()
            .id("test-execution")
            .namespace("io.kestra.test")
            .flowId("test-flow")
            .flowRevision(1)
            .state(new State().withState(State.Type.RUNNING))
            .build();

        ResolvedTask taskA = resolvedTask("task_a");
        ResolvedTask waitFor = resolvedTask("wait_for");
        ResolvedTask taskB = resolvedTask("task_b");
        ResolvedTask taskC = resolvedTask("task_c");

        TaskRun taskATaskRun = TaskRun.of(base, taskA).withState(State.Type.SUCCESS);
        TaskRun waitForTaskRunIter1 = TaskRun.of(base, waitFor).withState(State.Type.SUCCESS);
        TaskRun waitForTaskRunIter2 = TaskRun.of(base, waitFor).withState(State.Type.SUCCESS);
        TaskRun taskBTaskRun = TaskRun.of(base, taskB).withState(State.Type.SUCCESS);

        Execution execution = base.toBuilder()
            .taskRunList(List.of(taskATaskRun, waitForTaskRunIter1, waitForTaskRunIter2, taskBTaskRun))
            .build();

        // When
        List<NextTaskRun> next = FlowableUtils.resolveSequentialNexts(
            execution,
            List.of(taskA, waitFor, taskB, taskC)
        );

        assertThat(next).hasSize(1);
        assertThat(next.getFirst().getTaskRun().getTaskId()).isEqualTo("task_c");
    }

    @Test
    void resolveParallelNexts_retryingChildShouldConsumeConcurrencySlot() {
        // Given: a Parallel with concurrency=2 and four children a,b,c,d.
        // First batch (a,b) already dispatched: a is RETRYING (in-flight, will re-attempt),
        // b is SUCCESS. c and d have no taskRun yet.
        //
        // RETRYING is neither isRunning() nor isTerminated(), and it is not CREATED, so it
        // slips through both the isRunning() concurrency count and the findLastCreated guard.
        // With the correct "!isTerminated" slot count, one slot is held by the RETRYING task,
        // leaving room for exactly ONE more child — not two.
        Execution base = Execution.builder()
            .id("test-execution")
            .namespace("io.kestra.test")
            .flowId("test-flow")
            .flowRevision(1)
            .state(new State().withState(State.Type.RUNNING))
            .build();

        ResolvedTask a = resolvedTask("a");
        ResolvedTask b = resolvedTask("b");
        ResolvedTask c = resolvedTask("c");
        ResolvedTask d = resolvedTask("d");

        TaskRun aRun = TaskRun.of(base, a).withState(State.Type.RETRYING);
        TaskRun bRun = TaskRun.of(base, b).withState(State.Type.SUCCESS);

        Execution execution = base.toBuilder()
            .taskRunList(List.of(aRun, bRun))
            .build();

        // When
        List<NextTaskRun> next = FlowableUtils.resolveParallelNexts(
            execution,
            List.of(a, b, c, d),
            List.of(),
            List.of(),
            null,
            2
        );

        // Then: only one slot is free (a is RETRYING = in-flight), so at most one child dispatched.
        // Non-terminated after dispatch = a(RETRYING) + 1 new = 2 = concurrency. No over-subscription.
        assertThat(next).hasSize(1);
        assertThat(next.getFirst().getTaskRun().getTaskId()).isEqualTo("c");
    }

    @Test
    void resolveParallelNexts_pausedChildShouldConsumeConcurrencySlot() {
        // Given: same shape as above, but the in-flight child is PAUSED (e.g. a Pause task
        // waiting on its delay). PAUSED is also neither isRunning() nor isTerminated() nor
        // CREATED, so it exhibits the same slot-leak as RETRYING.
        Execution base = Execution.builder()
            .id("test-execution")
            .namespace("io.kestra.test")
            .flowId("test-flow")
            .flowRevision(1)
            .state(new State().withState(State.Type.RUNNING))
            .build();

        ResolvedTask a = resolvedTask("a");
        ResolvedTask b = resolvedTask("b");
        ResolvedTask c = resolvedTask("c");
        ResolvedTask d = resolvedTask("d");

        TaskRun aRun = TaskRun.of(base, a).withState(State.Type.PAUSED);
        TaskRun bRun = TaskRun.of(base, b).withState(State.Type.SUCCESS);

        Execution execution = base.toBuilder()
            .taskRunList(List.of(aRun, bRun))
            .build();

        // When
        List<NextTaskRun> next = FlowableUtils.resolveParallelNexts(
            execution,
            List.of(a, b, c, d),
            List.of(),
            List.of(),
            null,
            2
        );

        // Then: the PAUSED task holds a slot, so only one more child may start.
        assertThat(next).hasSize(1);
        assertThat(next.getFirst().getTaskRun().getTaskId()).isEqualTo("c");
    }

    @Test
    void resolveParallelNexts_runningChildrenAtLimitShouldDispatchNothing() {
        // Guard against regression: when both slots are held by RUNNING children (which the
        // old code already counted correctly), no new child should be dispatched.
        Execution base = Execution.builder()
            .id("test-execution")
            .namespace("io.kestra.test")
            .flowId("test-flow")
            .flowRevision(1)
            .state(new State().withState(State.Type.RUNNING))
            .build();

        ResolvedTask a = resolvedTask("a");
        ResolvedTask b = resolvedTask("b");
        ResolvedTask c = resolvedTask("c");
        ResolvedTask d = resolvedTask("d");

        TaskRun aRun = TaskRun.of(base, a).withState(State.Type.RUNNING);
        TaskRun bRun = TaskRun.of(base, b).withState(State.Type.RUNNING);

        Execution execution = base.toBuilder()
            .taskRunList(List.of(aRun, bRun))
            .build();

        // When
        List<NextTaskRun> next = FlowableUtils.resolveParallelNexts(
            execution,
            List.of(a, b, c, d),
            List.of(),
            List.of(),
            null,
            2
        );

        // Then
        assertThat(next).isEmpty();
    }

    @Test
    void resolveParallelNexts_freshStartShouldDispatchUpToConcurrency() {
        // Regression guard: with nothing dispatched yet and concurrency=2, exactly two
        // children must start in the first batch — the fix must not under-dispatch.
        Execution base = Execution.builder()
            .id("test-execution")
            .namespace("io.kestra.test")
            .flowId("test-flow")
            .flowRevision(1)
            .state(new State().withState(State.Type.RUNNING))
            .build();

        ResolvedTask a = resolvedTask("a");
        ResolvedTask b = resolvedTask("b");
        ResolvedTask c = resolvedTask("c");
        ResolvedTask d = resolvedTask("d");

        // No taskRuns yet
        Execution execution = base.toBuilder()
            .taskRunList(List.of())
            .build();

        // When
        List<NextTaskRun> next = FlowableUtils.resolveParallelNexts(
            execution,
            List.of(a, b, c, d),
            List.of(),
            List.of(),
            null,
            2
        );

        // Then
        assertThat(next).hasSize(2);
        assertThat(next.stream().map(n -> n.getTaskRun().getTaskId()).toList())
            .containsExactly("a", "b");
    }

    @Test
    void resolveValues_withStringJsonArray_shouldReturnListOfStrings() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, "[\"a\", \"b\", \"c\"]");

        // Then
        assertThat(result.isLeft()).isTrue();
        assertThat(result.getLeft()).containsExactly("a", "b", "c");
    }

    @Test
    void resolveValues_withStringJsonArrayContainingDuplicates_shouldKeepThem() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, "[\"a\", \"b\", \"a\"]");

        // Then
        assertThat(result.isLeft()).isTrue();
        assertThat(result.getLeft()).containsExactly("a", "b", "a");
    }

    @Test
    void resolveValues_withStringJsonArrayOfMixedScalars_shouldReturnTheirJsonForm() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, "[1, 3000000000, 2.5, true, \"a\", {\"k\": 1}]");

        // Then
        assertThat(result.getLeft()).containsExactly("1", "3000000000", "2.5", "true", "a", "{\"k\":1}");
    }

    @Test
    void resolveValues_withObjectElementContainingNull_shouldOmitTheNullFields() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, "[{\"a\": 1, \"b\": null, \"c\": {\"d\": null}}]");

        // Then
        assertThat(result.getLeft()).containsExactly("{\"a\":1,\"c\":{}}");
    }

    @Test
    void resolveValues_withNullElementInJsonArray_shouldThrow() {
        // Given
        RunContext runContext = runContextFactory.of();

        // When / Then — a null iteration value is rejected (drives Loop to fail the execution)
        assertThatThrownBy(() -> FlowableUtils.resolveValues(runContext, "[\"a\", null, \"c\"]"))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("Found a null value inside the iteration values");
    }

    @Test
    void resolveValues_withStringJsonObject_shouldReturnListOfPairs() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, "{\"key1\": \"val1\", \"key2\": \"val2\"}");

        // Then
        assertThat(result.isRight()).isTrue();
        assertThat(result.getRight()).containsExactlyInAnyOrder(
            Pair.of("key1", "val1"),
            Pair.of("key2", "val2")
        );
    }

    @Test
    void resolveValues_withExpressionRenderingToJsonObject_shouldNotRenderItsValues() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of(Map.of(
            "marker", "rendered",
            "data", "{\"text\": \"{{ marker }}\", \"nested\": {\"text\": \"{{ marker }}\"}}"
        ));

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, "{{ data }}");

        // Then
        assertThat(result.getRight()).containsExactly(
            Pair.of("text", "{{ marker }}"),
            Pair.of("nested", "{\"text\":\"{{ marker }}\"}")
        );
    }

    @Test
    void resolveValues_withMapOfExpressions_shouldRenderItsValues() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of(Map.of("marker", "rendered"));

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, Map.of("text", "{{ marker }}"));

        // Then
        assertThat(result.getRight()).containsExactly(Pair.of("text", "rendered"));
    }

    @Test
    void resolveValues_withList_shouldReturnListOfStrings() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, List.of("x", "y", "z"));

        // Then
        assertThat(result.isLeft()).isTrue();
        assertThat(result.getLeft()).containsExactly("x", "y", "z");
    }

    @Test
    void resolveValues_withListContainingDuplicates_shouldKeepThem() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, List.of("x", "y", "x"));

        // Then
        assertThat(result.isLeft()).isTrue();
        assertThat(result.getLeft()).containsExactly("x", "y", "x");
    }

    @Test
    void resolveValues_withListOfBooleans_shouldReturnListOfStrings() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, List.of(true, false));

        // Then
        assertThat(result.isLeft()).isTrue();
        assertThat(result.getLeft()).containsExactly("true", "false");
    }

    @Test
    void resolveValues_withNestedLists_shouldReturnJsonSerializedStrings() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(
            runContext,
            List.of(List.of("a", 1), List.of("b", 2))
        );

        // Then
        assertThat(result.isLeft()).isTrue();
        assertThat(result.getLeft()).containsExactly("[\"a\",1]", "[\"b\",2]");
    }

    @Test
    void resolveValues_withNestedListsContainingExpressions_shouldRenderVariables() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of(Map.of("foo", "bar"));

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(
            runContext,
            List.of(List.of("{{ foo }}", 123))
        );

        // Then
        assertThat(result.isLeft()).isTrue();
        assertThat(result.getLeft()).containsExactly("[\"bar\",123]");
    }

    @Test
    void resolveValues_withDeeplyNestedListsAndMaps_shouldPreserveJsonTypesRecursively() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of(Map.of("foo", "bar"));

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(
            runContext,
            List.of(List.of(List.of("{{ foo }}", 1, true), Map.of("k", "{{ foo }}")))
        );

        // Then
        assertThat(result.isLeft()).isTrue();
        assertThat(result.getLeft()).containsExactly("[[\"bar\",1,true],{\"k\":\"bar\"}]");
    }

    @Test
    void resolveValues_withMapContainingBooleanAndList_shouldReturnListOfPairs() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(
            runContext,
            Map.of("b", true, "l", List.of(1, 2))
        );

        // Then
        assertThat(result.isRight()).isTrue();
        assertThat(result.getRight()).containsExactlyInAnyOrder(
            Pair.of("b", "true"),
            Pair.of("l", "[1,2]")
        );
    }

    @Test
    void resolveValues_withListContainingNull_shouldThrow() {
        // Given
        RunContext runContext = runContextFactory.of();
        List<Object> values = new ArrayList<>();
        values.add("a");
        values.add(null);

        // When/Then
        assertThatThrownBy(() -> FlowableUtils.resolveValues(runContext, values))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("Found a null value");
    }

    @Test
    void resolveValues_withPlainString_shouldThrowClearMessageNotJacksonError() {
        // Given
        RunContext runContext = runContextFactory.of();

        // When/Then
        assertThatThrownBy(() -> FlowableUtils.resolveValues(runContext, "hello world"))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("must be a list, a map, or an expression")
            .hasMessageNotContaining("Unrecognized token")
            .hasMessageNotContaining("StreamReadFeature");
    }

    @Test
    void resolveValues_withNonContainerJson_shouldThrowClearMessage() {
        // Given
        RunContext runContext = runContextFactory.of();

        // When/Then a valid JSON scalar (a number) is still not a list or a map
        assertThatThrownBy(() -> FlowableUtils.resolveValues(runContext, "5"))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("must be a list, a map, or an expression");
    }

    @Test
    void resolveValues_withMap_shouldReturnListOfPairs() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Either<List<String>, List<Pair<String, String>>> result = FlowableUtils.resolveValues(runContext, Map.of("k1", "v1", "k2", "v2"));

        // Then
        assertThat(result.isRight()).isTrue();
        assertThat(result.getRight()).containsExactlyInAnyOrder(
            Pair.of("k1", "v1"),
            Pair.of("k2", "v2")
        );
    }

    @Test
    void resolveValues_withUnknownType_shouldThrow() {
        // Given
        RunContext runContext = runContextFactory.of();

        // When/Then — Integer hits the default branch and must throw
        assertThatThrownBy(() -> FlowableUtils.resolveValues(runContext, 42))
            .isInstanceOf(IllegalVariableEvaluationException.class);
    }

    @Test
    void resolveLoopValuesUri_withNonStringValue_shouldReturnEmpty() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Optional<String> result = FlowableUtils.resolveLoopValuesUri(runContext, List.of("a", "b"));

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void resolveLoopValuesUri_withJsonArrayString_shouldReturnEmpty() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When
        Optional<String> result = FlowableUtils.resolveLoopValuesUri(runContext, "[\"a\", \"b\"]");

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void resolveLoopValuesUri_withKestraUri_shouldReturnUri() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        // The value must be a JSON-encoded string whose text content is a supported URI
        String kestraUri = "kestra://tenant/namespace/file.ion";

        // When
        Optional<String> result = FlowableUtils.resolveLoopValuesUri(runContext, kestraUri);

        // Then
        assertThat(result).contains(kestraUri);
    }

    @Test
    void resolveLoopValuesUri_withPlainNonJsonString_shouldReturnEmpty() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        // When — a bare unquoted string is not a JSON textual node; IOException is swallowed
        Optional<String> result = FlowableUtils.resolveLoopValuesUri(runContext, "just-a-plain-string");

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void resolveLoopValuesUri_withUnsupportedScheme_shouldReturnEmpty() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        // http:// is not a supported scheme
        String jsonEncodedUri = "\"http://some-host/file.ion\"";

        // When
        Optional<String> result = FlowableUtils.resolveLoopValuesUri(runContext, jsonEncodedUri);

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void readAndCountLoopValuesFromUri_withNoLimit_shouldReturnAllValuesAndCorrectCount() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        URI uri = createIonFile(runContext, List.of("value1", "value2", "value3"));

        // When
        FlowableUtils.LoopInitialValuesFromUri result = FlowableUtils.readAndCountLoopValuesFromUri(runContext, uri.toString(), Integer.MAX_VALUE);

        // Then
        assertThat(result.totalCount()).isEqualTo(3);
        assertThat(result.values()).containsExactly("value1", "value2", "value3");
        // nextOffset must point past the last byte — a subsequent read at that position returns nothing
        assertThat(result.nextOffset()).isGreaterThan(0);
        Pair<List<String>, Long> followUp = FlowableUtils.readLoopValuesFromUri(runContext, uri.toString(), result.nextOffset(), 1);
        assertThat(followUp.getLeft()).isEmpty();
    }

    @Test
    void readAndCountLoopValuesFromUri_withLimit_shouldReturnFirstValuesButCountAll() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        URI uri = createIonFile(runContext, List.of("v1", "v2", "v3", "v4", "v5"));

        // When
        FlowableUtils.LoopInitialValuesFromUri result = FlowableUtils.readAndCountLoopValuesFromUri(runContext, uri.toString(), 2);

        // Then
        assertThat(result.totalCount()).isEqualTo(5);
        assertThat(result.values()).containsExactly("v1", "v2");
        assertThat(result.nextOffset()).isGreaterThan(0);
    }

    @Test
    void readLoopValuesFromUri_fromBeginning_shouldReturnRequestedValues() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        URI uri = createIonFile(runContext, List.of("a", "b", "c", "d"));

        // When
        Pair<List<String>, Long> result = FlowableUtils.readLoopValuesFromUri(runContext, uri.toString(), 0, 2);

        // Then
        assertThat(result.getLeft()).containsExactly("a", "b");
        assertThat(result.getRight()).isGreaterThan(0);
    }

    @Test
    void readLoopValuesFromUri_fromOffset_shouldResumeFromWhereLastReadStopped() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        URI uri = createIonFile(runContext, List.of("a", "b", "c", "d"));

        // Read the first 2 values to obtain the offset
        Pair<List<String>, Long> firstRead = FlowableUtils.readLoopValuesFromUri(runContext, uri.toString(), 0, 2);
        long offset = firstRead.getRight();

        // When — read the next 2 values starting at the offset
        Pair<List<String>, Long> result = FlowableUtils.readLoopValuesFromUri(runContext, uri.toString(), offset, 2);

        // Then
        assertThat(result.getLeft()).containsExactly("c", "d");
    }

    @Test
    void readLoopValuesFromUri_countExceedsRemaining_shouldReturnOnlyAvailable() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        URI uri = createIonFile(runContext, List.of("x", "y"));

        // When — request more values than exist
        Pair<List<String>, Long> result = FlowableUtils.readLoopValuesFromUri(runContext, uri.toString(), 0, 10);

        // Then
        assertThat(result.getLeft()).containsExactly("x", "y");
    }

    @Test
    void readLoopValuesFromUri_shouldNotParseRecordsAfterTheRequestedOnes() throws Exception {
        // Given: valid records followed by a malformed one that must not be reached
        RunContext runContext = runContextFactory.of();
        Path path = runContext.workingDir().createTempFile(".ion");
        Files.writeString(path, "\"a\"\n\"b\"\n\"c\"\n{broken\n");
        URI uri = runContext.storage().putFile(path.toFile());

        // When
        Pair<List<String>, Long> result = FlowableUtils.readLoopValuesFromUri(runContext, uri.toString(), 0, 2);

        // Then
        assertThat(result.getLeft()).containsExactly("a", "b");
    }

    /** Creates a text ION file from a list of strings, stores it, and returns its kestra:// URI. */
    private URI createIonFile(RunContext runContext, List<String> values) throws IOException {
        Path path = runContext.workingDir().createTempFile(".ion");
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            for (String value : values) {
                writer.write(JacksonMapper.ofIon().writeValueAsString(value));
                writer.newLine();
            }
        }
        return runContext.storage().putFile(path.toFile());
    }

    /** Creates a binary ION file from a list of strings, stores it, and returns its kestra:// URI. */
    private URI createBinaryIonFile(RunContext runContext, List<String> values) throws IOException {
        Path path = runContext.workingDir().createTempFile(".ion");
        try (var output = new java.io.BufferedOutputStream(new java.io.FileOutputStream(path.toFile()), io.kestra.core.serializers.FileSerde.BUFFER_SIZE)) {
            for (String value : values) {
                io.kestra.core.serializers.FileSerde.write(output, value);
            }
        }
        return runContext.storage().putFile(path.toFile());
    }

    @Test
    void readAndCountLoopValuesFromUri_withBinaryIon_shouldReturnAllValuesAndCorrectCount() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        URI uri = createBinaryIonFile(runContext, List.of("a", "b", "c", "d", "e"));

        // When
        var result = FlowableUtils.readAndCountLoopValuesFromUri(runContext, uri.toString(), 3);

        // Then
        assertThat(result.totalCount()).isEqualTo(5);
        assertThat(result.values()).containsExactly("a", "b", "c");
        assertThat(result.nextOffset()).isEqualTo(3);
    }

    @Test
    void readLoopValuesFromUri_withBinaryIon_shouldResumeFromOffset() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();
        URI uri = createBinaryIonFile(runContext, List.of("a", "b", "c", "d", "e"));

        // When — read 2 starting at offset 2
        var result = FlowableUtils.readLoopValuesFromUri(runContext, uri.toString(), 2, 2);

        // Then
        assertThat(result.getLeft()).containsExactly("c", "d");
        assertThat(result.getRight()).isEqualTo(4L);
    }

    @Test
    void resolveSequentialNexts_shouldNotDuplicateTaskRunWhenTaskIsRetrying() {
        // Regression for #18909: a task run in RETRYING (task-level retry pending its
        // ExecutionDelay) is neither created/submitted/running nor terminated, so it used to
        // slip through the in-flight guard. With a terminated predecessor present, the nexts
        // engine then resolved "the task after the last terminated one" - the retried task
        // itself - and appended a SECOND task run for the same task id.
        Execution base = Execution.builder()
            .id("test-execution")
            .namespace("io.kestra.test")
            .flowId("test-flow")
            .flowRevision(1)
            .state(new State().withState(State.Type.RUNNING))
            .build();

        ResolvedTask setup = resolvedTask("setup");
        ResolvedTask waiting = resolvedTask("waiting");
        ResolvedTask last = resolvedTask("last");

        TaskRun setupRun = TaskRun.of(base, setup).withState(State.Type.SUCCESS);
        TaskRun waitingRun = TaskRun.of(base, waiting).withState(State.Type.RETRYING);

        Execution execution = base.toBuilder()
            .taskRunList(List.of(setupRun, waitingRun))
            .build();

        // When
        List<NextTaskRun> next = FlowableUtils.resolveSequentialNexts(
            execution,
            List.of(setup, waiting, last)
        );

        // Then: the retried task is in-flight, so nothing may be dispatched - no duplicate
        // task run for "waiting" and no premature dispatch of "last".
        assertThat(next).isEmpty();
    }

    @Test
    void resolveWaitForNext_shouldNotDuplicateTaskRunWhenTaskIsRetrying() {
        // Same RETRYING in-flight leak as above, on the resolveWaitForNext path used by
        // LoopUntil children.
        Execution base = Execution.builder()
            .id("test-execution")
            .namespace("io.kestra.test")
            .flowId("test-flow")
            .flowRevision(1)
            .state(new State().withState(State.Type.RUNNING))
            .build();

        ResolvedTask setup = resolvedTask("setup");
        ResolvedTask waiting = resolvedTask("waiting");
        ResolvedTask last = resolvedTask("last");

        TaskRun parentRun = TaskRun.builder().id("parent").taskId("loop").build();
        TaskRun setupRun = TaskRun.of(base, setup).withState(State.Type.SUCCESS).toBuilder().parentTaskRunId("parent").build();
        TaskRun waitingRun = TaskRun.of(base, waiting).withState(State.Type.RETRYING).toBuilder().parentTaskRunId("parent").build();

        Execution execution = base.toBuilder()
            .taskRunList(List.of(setupRun, waitingRun))
            .build();

        List<NextTaskRun> next = FlowableUtils.resolveWaitForNext(
            execution,
            List.of(setup, waiting, last),
            List.of(),
            List.of(),
            parentRun
        );

        assertThat(next).isEmpty();
    }

    private static ResolvedTask resolvedTask(String id) {
        return ResolvedTask.of(
            Return.builder()
                .id(id)
                .type(Return.class.getName())
                .format(Property.ofValue(id))
                .build()
        );
    }
}
