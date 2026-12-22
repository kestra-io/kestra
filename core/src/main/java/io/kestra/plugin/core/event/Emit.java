package io.kestra.plugin.core.event;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.kestra.core.events.Event;
import io.kestra.core.events.EventAttachmentStorage;
import io.kestra.core.events.EventSchemaValidator;
import io.kestra.core.events.EventTypes;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.*;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Emit an event on the Kestra event bus.",
    description = """
        Publish an event that starts every flow whose `Event` trigger matches its type, and resumes every `WaitForEvent` task waiting for its subject and a matching type.

        The event carries a correlation id: the correlation id of the event that triggered the execution, or else an id derived from the execution id, which does not reveal it. A chain of flows started by events stops once it is deeper than `kestra.execution.depth.max-depth`: the `Emit` task fails instead of publishing.

        The event is published once the task succeeds. Its inline `data` is limited to 64 KiB once serialized; larger payloads belong in `attachments`, which are copied to the internal storage of the event.

        `sharing` lets the event cross Event Shares to other tenants, with or without its attachments, in Enterprise Edition only."""
)
@Plugin(
    examples = {
        @Example(
            title = "Emit an event when an order is created.",
            full = true,
            code = """
                id: create_order
                namespace: company.sales

                inputs:
                  - id: order_id
                    type: STRING

                tasks:
                  - id: emit
                    type: io.kestra.plugin.core.event.Emit
                    event:
                      type: sales.order.created
                      subject: "{{ inputs.order_id }}"
                      data:
                        orderId: "{{ inputs.order_id }}"
                """
        ),
        @Example(
            title = "Emit an event with a file attached.",
            full = true,
            code = """
                id: publish_invoice
                namespace: company.billing

                tasks:
                  - id: download
                    type: io.kestra.plugin.core.http.Download
                    uri: https://example.com/invoice.pdf

                  - id: emit
                    type: io.kestra.plugin.core.event.Emit
                    event:
                      type: billing.invoice.issued
                      subject: "{{ execution.id }}"
                      attachments:
                        invoice: "{{ outputs.download.uri }}"
                """
        ),
        @Example(
            title = "Let other tenants receive an event and its file, for 7 days.",
            full = true,
            code = """
                id: share_invoice
                namespace: company.billing

                tasks:
                  - id: download
                    type: io.kestra.plugin.core.http.Download
                    uri: https://example.com/invoice.pdf

                  - id: emit
                    type: io.kestra.plugin.core.event.Emit
                    event:
                      type: billing.invoice.issued
                      subject: "{{ execution.id }}"
                      attachments:
                        invoice: "{{ outputs.download.uri }}"
                      sharing:
                        enabled: true
                        attachments: true
                        attachmentsExpireAfter: P7D
                """
        )
    }
)
public class Emit extends Task implements RunnableTask<Emit.Output> {
    private static final int MAX_DATA_BYTES = 65536;
    private static final String EVENT_TRIGGER_TYPE = "io.kestra.plugin.core.trigger.Event";
    private static final String CONTEXT = "_context";

    @Schema(title = "The event to emit.")
    @NotNull
    @Valid
    private EventSpec event;

    @Override
    public Output run(RunContext runContext) throws Exception {
        Map<String, Object> variables = runContext.getVariables();
        String type = event.getType();

        int depth = currentDepth(variables) + 1;
        int maxDepth = ((DefaultRunContext) runContext).services().executionDepthConfiguration().maxDepth();
        if (depth > maxDepth) {
            throw new IllegalStateException("Cannot emit event '%s': depth %d exceeds the maximum of %d.".formatted(type, depth, maxDepth));
        }

        String id = IdUtils.from(runContext.taskRunInfo().taskRunId() + "_0");
        Map<String, Object> triggeringEvent = triggeringEvent(variables);
        String correlationId = triggeringEvent == null ? correlationIdOf(runContext.taskRunInfo().executionId()) : (String) triggeringEvent.get("correlationId");
        String causationId = triggeringEvent == null ? null : (String) triggeringEvent.get("id");

        String subject = runContext.render(event.getSubject()).as(String.class).filter(rendered -> !rendered.isBlank()).orElse(null);
        if (subject != null && subject.length() > Event.MAX_SUBJECT_LENGTH) {
            throw new IllegalArgumentException("Cannot emit event '%s': its subject is %d characters long, more than the limit of %d characters.".formatted(type, subject.length(), Event.MAX_SUBJECT_LENGTH));
        }
        Map<String, Object> data = runContext.render(event.getData()).asMap(String.class, Object.class);
        int dataSize = JacksonMapper.ofJson().writeValueAsBytes(data).length;
        if (dataSize > MAX_DATA_BYTES) {
            throw new IllegalArgumentException("Cannot emit event '%s': its data is %d bytes once serialized, more than the limit of %d bytes.".formatted(type, dataSize, MAX_DATA_BYTES));
        }

        EventSchemaValidator schemaValidator = ((DefaultRunContext) runContext).services().eventSchemaValidator();
        URI dataschema = schemaValidator.validate(runContext, type, event.getSchemaVersion(), data).orElse(null);

        Sharing sharing = event.getSharing() == null ? new Sharing() : event.getSharing();
        boolean shareable = runContext.render(sharing.getEnabled()).as(Boolean.class).orElse(false);
        boolean shareAttachments = shareable && runContext.render(sharing.getAttachments()).as(Boolean.class).orElse(false);
        Instant expiresAt = shareAttachments ? expiresAt(runContext, type, sharing) : null;
        EventAttachmentStorage attachmentStorage = ((DefaultRunContext) runContext).services().eventAttachmentStorage();
        Map<String, String> files = runContext.render(event.getAttachments()).asMap(String.class, String.class);
        if (shareAttachments && !files.isEmpty()) {
            attachmentStorage.checkCanShareAttachments(runContext, type);
        }

        Map<String, String> attachments = new LinkedHashMap<>();
        for (Map.Entry<String, String> attachment : files.entrySet()) {
            URI file = URI.create(attachment.getValue());
            URI stored = shareAttachments
                ? attachmentStorage.storeShared(runContext, id, attachment.getKey(), file, expiresAt)
                : attachmentStorage.store(runContext, id, attachment.getKey(), file);
            attachments.put(attachment.getKey(), stored.toString());
        }

        Map<String, Object> emitted = new LinkedHashMap<>();
        emitted.put("id", id);
        emitted.put("type", type);
        emitted.put("subject", subject);
        emitted.put("data", data);
        emitted.put("dataschema", dataschema == null ? null : dataschema.toString());
        emitted.put("attachments", attachments);
        emitted.put("correlationId", correlationId);
        emitted.put("causationId", causationId);
        emitted.put("depth", depth);
        emitted.put("shareable", shareable);

        return Output.builder()
            .ids(List.of(id))
            .correlationId(correlationId)
            .events(List.of(emitted))
            .build();
    }

    private static Instant expiresAt(RunContext runContext, String type, Sharing sharing) throws IllegalVariableEvaluationException {
        Duration expireAfter = runContext.render(sharing.getAttachmentsExpireAfter()).as(Duration.class).orElse(null);
        if (expireAfter == null) {
            return null;
        }
        if (!expireAfter.isPositive()) {
            throw new IllegalArgumentException("Cannot emit event '%s': 'attachmentsExpireAfter' must be a positive duration, but it is '%s'.".formatted(type, expireAfter));
        }
        return Instant.now().plus(expireAfter);
    }

    /** Derived rather than the execution id itself, so that an event never reveals the producing execution to its consumers. */
    private static String correlationIdOf(String executionId) {
        return IdUtils.from(IdUtils.fromParts(executionId, "correlation"));
    }

    private static int currentDepth(Map<String, Object> variables) {
        if (variables.get("execution") instanceof Map<?, ?> execution
            && execution.get(CONTEXT) instanceof Map<?, ?> context
            && context.get("depth") instanceof Number depth) {
            return depth.intValue();
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> triggeringEvent(Map<String, Object> variables) {
        if (variables.get("trigger") instanceof Map<?, ?> trigger
            && trigger.get(CONTEXT) instanceof Map<?, ?> context
            && EVENT_TRIGGER_TYPE.equals(context.get("type"))
            && trigger.get("event") instanceof Map<?, ?> triggeringEvent) {
            return (Map<String, Object>) triggeringEvent;
        }
        return null;
    }

    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    @Getter
    @ToString
    @EqualsAndHashCode
    public static class EventSpec {
        @Schema(
            title = "The type of the event.",
            description = "Dot-separated lowercase segments, such as `sales.order.created`. Types starting with `kestra.` are reserved."
        )
        @NotNull
        @Pattern(
            regexp = EventTypes.TYPE_REGEX,
            message = "The event type must be made of at least two dot-separated segments of lowercase letters, digits or underscores, such as 'sales.order.created'."
        )
        private String type;

        @Schema(title = "The subject of the event, used by `WaitForEvent` to match a reply.")
        private Property<String> subject;

        @Schema(title = "The inline data of the event, limited to 64 KiB once serialized.")
        private Property<Map<String, Object>> data;

        @Schema(
            title = "The version of the event type's schema the data follows.",
            description = "The data is checked against that version, or against the latest enabled one when no version is given. Takes effect in Enterprise Edition only."
        )
        private String schemaVersion;

        @Schema(title = "Files attached to the event, by name, as internal storage URIs.")
        private Property<Map<String, String>> attachments;

        @Schema(
            title = "What other tenants may receive of the event, through Event Shares.",
            description = "By default, the event stays in its tenant. Takes effect in Enterprise Edition only."
        )
        @Valid
        private Sharing sharing;

        @AssertTrue(message = "Event types starting with 'kestra.' are reserved.")
        boolean isTypeNotReserved() {
            return !EventTypes.isReserved(type);
        }
    }

    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    @Getter
    @ToString
    @EqualsAndHashCode
    public static class Sharing {
        @Schema(title = "Whether the event may cross Event Shares to other tenants.")
        @Builder.Default
        private Property<Boolean> enabled = Property.ofValue(false);

        @Schema(
            title = "Whether the attachments may cross with the event.",
            description = "The Event Share must share attachments too. When `false`, the files stay in the storage of the tenant and other tenants receive the event without them."
        )
        @Builder.Default
        private Property<Boolean> attachments = Property.ofValue(false);

        @Schema(
            title = "How long the links to the shared attachments open the files, such as `P7D`.",
            description = "Counted from the moment the task runs, for every tenant including this one. The files themselves are not deleted. Without a duration, the links do not expire."
        )
        private Property<Duration> attachmentsExpireAfter;
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        public static final String EVENTS = "events";

        @Schema(title = "The ids of the emitted events.")
        private final List<String> ids;

        @Schema(title = "The correlation id shared by the events of the same conversation.")
        private final String correlationId;

        @Schema(title = "The emitted events, as published once the task succeeds.")
        private final List<Map<String, Object>> events;
    }
}
