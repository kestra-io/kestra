package io.kestra.plugin.core.event;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionMetadata;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.configuration.ExecutionDepthConfiguration;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class EmitTest {

    @Inject
    RunContextFactory runContextFactory;

    @Inject
    ModelValidator modelValidator;

    @Inject
    ExecutionDepthConfiguration executionDepthConfiguration;

    @Test
    void shouldReturnRenderedEventWhenRun() throws Exception {
        Emit emit = emit(Emit.EventSpec.builder()
            .type("orders.created")
            .subject(Property.ofExpression("{{ 'a' ~ 'b' }}"))
            .data(Property.ofValue(Map.of("amount", 42)))
            .build());
        RunContext runContext = TestsUtils.mockRunContext(runContextFactory, emit, Map.of());

        Emit.Output output = emit.run(runContext);

        String correlationId = IdUtils.from(IdUtils.fromParts(runContext.taskRunInfo().executionId(), "correlation"));
        String expectedId = IdUtils.from(runContext.taskRunInfo().taskRunId() + "_0");
        assertThat(output.getIds()).containsExactly(expectedId);
        assertThat(output.getCorrelationId()).isEqualTo(correlationId).isNotEqualTo(runContext.taskRunInfo().executionId());
        assertThat(output.getEvents()).singleElement().satisfies(event -> {
            assertThat(event).containsEntry("id", expectedId);
            assertThat(event).containsEntry("type", "orders.created");
            assertThat(event).containsEntry("subject", "ab");
            assertThat(event).containsEntry("data", Map.of("amount", 42));
            assertThat(event).containsEntry("correlationId", correlationId);
            assertThat(event).containsEntry("causationId", null);
            assertThat(event).containsEntry("depth", 1);
        });
    }

    @Test
    void shouldInheritCorrelationWhenTriggeredByEvent() throws Exception {
        Emit emit = emit(Emit.EventSpec.builder().type("orders.created").build());
        ExecutionTrigger trigger = ExecutionTrigger.builder()
            .id("on_event")
            .type("io.kestra.plugin.core.trigger.Event")
            .variables(Map.of("event", Map.of("id", "e0", "correlationId", "c1")))
            .build();
        RunContext runContext = runContext(emit, 3, trigger);

        Emit.Output output = emit.run(runContext);

        assertThat(output.getCorrelationId()).isEqualTo("c1");
        assertThat(output.getEvents()).singleElement().satisfies(event -> {
            assertThat(event).containsEntry("correlationId", "c1");
            assertThat(event).containsEntry("causationId", "e0");
            assertThat(event).containsEntry("depth", 4);
        });
    }

    @Test
    void shouldFailWhenDataExceedsLimit() {
        Emit emit = emit(Emit.EventSpec.builder()
            .type("orders.created")
            .data(Property.ofValue(Map.of("payload", "x".repeat(70_000))))
            .build());
        RunContext runContext = TestsUtils.mockRunContext(runContextFactory, emit, Map.of());

        assertThatThrownBy(() -> emit.run(runContext))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("65536");
    }

    @Test
    void shouldFailWhenSubjectExceedsLimit() {
        Emit emit = emit(Emit.EventSpec.builder().type("orders.created").subject(Property.ofValue("x".repeat(251))).build());
        RunContext runContext = TestsUtils.mockRunContext(runContextFactory, emit, Map.of());

        assertThatThrownBy(() -> emit.run(runContext))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Cannot emit event 'orders.created': its subject is 251 characters long, more than the limit of 250 characters.");
    }

    @Test
    void shouldFailWhenDepthExceedsMax() {
        Emit emit = emit(Emit.EventSpec.builder().type("orders.created").build());
        RunContext runContext = runContext(emit, executionDepthConfiguration.maxDepth(), null);

        assertThatThrownBy(() -> emit.run(runContext))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("exceeds the maximum");
    }

    @Test
    void shouldCopyAttachmentWhenRun() throws Exception {
        RunContext runContext = TestsUtils.mockRunContext(runContextFactory, emit(Emit.EventSpec.builder().type("orders.created").build()), Map.of());
        URI source = runContext.storage().putFile(new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)), "invoice.pdf");
        Emit emit = emit(Emit.EventSpec.builder()
            .type("orders.created")
            .attachments(Property.ofValue(Map.of("invoice", source.toString())))
            .build());

        Emit.Output output = emit.run(runContext);

        String id = output.getIds().getFirst();
        @SuppressWarnings("unchecked")
        Map<String, String> attachments = (Map<String, String>) output.getEvents().getFirst().get("attachments");
        URI copy = URI.create(attachments.get("invoice"));
        assertThat(copy).isEqualTo(URI.create(StorageContext.namespaceRootUri(runContext.flowInfo().namespace()) + "_events/" + id + "/invoice.pdf"));
        try (InputStream is = runContext.storage().getFile(copy)) {
            assertThat(new String(is.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("hello");
        }
    }

    @Test
    void shouldRejectReservedTypeWhenValidated() {
        assertThat(modelValidator.isValid(emit(Emit.EventSpec.builder().type("kestra.flow.created").build()))).isPresent();
        assertThat(modelValidator.isValid(emit(Emit.EventSpec.builder().type("Not A Type").build()))).isPresent();
        assertThat(modelValidator.isValid(emit(Emit.EventSpec.builder().type("orders.created").build()))).isEmpty();
    }

    @Test
    void shouldExplainTheExpectedFormatWhenTypeIsInvalid() {
        assertThat(modelValidator.isValid(emit(Emit.EventSpec.builder().type("Not A Type").build())))
            .get()
            .extracting(Throwable::getMessage)
            .asString()
            .contains("The event type must be made of at least two dot-separated segments of lowercase letters, digits or underscores, such as 'sales.order.created'.");
    }

    @Test
    void shouldMarkEventShareableWhenSharingIsEnabled() throws Exception {
        Emit emit = emit(Emit.EventSpec.builder().type("orders.created").sharing(Emit.Sharing.builder().enabled(Property.ofValue(true)).build()).build());

        Emit.Output output = emit.run(TestsUtils.mockRunContext(runContextFactory, emit, Map.of()));

        assertThat(output.getEvents()).singleElement().satisfies(event -> assertThat(event).containsEntry("shareable", true));
    }

    @Test
    void shouldNotMarkEventShareableByDefault() throws Exception {
        Emit emit = emit(Emit.EventSpec.builder().type("orders.created").build());

        Emit.Output output = emit.run(TestsUtils.mockRunContext(runContextFactory, emit, Map.of()));

        assertThat(output.getEvents()).singleElement().satisfies(event -> assertThat(event).containsEntry("shareable", false));
    }

    @Test
    void shouldFailWhenAttachmentsExpireImmediately() {
        Emit emit = emit(Emit.EventSpec.builder()
            .type("orders.created")
            .sharing(Emit.Sharing.builder()
                .enabled(Property.ofValue(true))
                .attachments(Property.ofValue(true))
                .attachmentsExpireAfter(Property.ofValue(Duration.ZERO))
                .build())
            .build());

        assertThatThrownBy(() -> emit.run(TestsUtils.mockRunContext(runContextFactory, emit, Map.of())))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Cannot emit event 'orders.created': 'attachmentsExpireAfter' must be a positive duration, but it is 'PT0S'.");
    }

    @Test
    void shouldEmitWithoutSubjectWhenSubjectRendersBlank() throws Exception {
        Emit emit = emit(Emit.EventSpec.builder().type("orders.created").subject(Property.ofExpression("{{ ' ' }}")).build());

        Emit.Output output = emit.run(TestsUtils.mockRunContext(runContextFactory, emit, Map.of()));

        assertThat(output.getEvents()).singleElement().satisfies(event -> assertThat(event).containsEntry("subject", null));
    }

    private static Emit emit(Emit.EventSpec event) {
        return Emit.builder()
            .id("emit")
            .type(Emit.class.getName())
            .event(event)
            .build();
    }

    private RunContext runContext(Emit emit, int depth, ExecutionTrigger trigger) {
        Flow flow = TestsUtils.mockFlow();
        Execution execution = TestsUtils.mockExecution(flow, Map.of())
            .withMetadata(ExecutionMetadata.builder().executionDepth(depth).build());
        if (trigger != null) {
            execution = execution.withTrigger(trigger);
        }
        TaskRun taskRun = TestsUtils.mockTaskRun(execution, emit);
        RunContext runContext = runContextFactory.of(flow, emit, execution, taskRun);
        runContextFactory.initializer().forExecutor((DefaultRunContext) runContext);
        return runContext;
    }
}
