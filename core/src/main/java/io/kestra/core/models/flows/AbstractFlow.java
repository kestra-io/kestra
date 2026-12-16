package io.kestra.core.models.flows;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;

import io.kestra.core.models.Label;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.annotations.ServerOwned;
import io.kestra.core.models.namespaces.NamespaceInterface;
import io.kestra.core.models.tasks.FlowWorkerSelector;
import io.kestra.core.serializers.Jackson3ListOrMapOfLabelDeserializer;
import io.kestra.core.serializers.Jackson3ListOrMapOfLabelSerializer;
import io.kestra.core.serializers.ListOrMapOfLabelDeserializer;
import io.kestra.core.serializers.ListOrMapOfLabelSerializer;
import io.kestra.core.validations.TenantId;

import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@SuperBuilder(toBuilder = true)
@Getter
@NoArgsConstructor
@JsonDeserialize
public abstract class AbstractFlow implements FlowInterface {
    public static final String ID_PATTERN = "^[a-zA-Z0-9][a-zA-Z0-9._-]*";
    public static final int ID_MAX_LENGTH = 100;
    public static final int NAMESPACE_MAX_LENGTH = 150;
    public static final int MESSAGE_MAX_LENGTH = 500;

    @NotNull
    @NotBlank
    @Pattern(regexp = ID_PATTERN)
    @Size(min = 1, max = ID_MAX_LENGTH)
    String id;

    @NotNull
    @Pattern(regexp = NamespaceInterface.ID_PATTERN)
    @Size(min = 1, max = NAMESPACE_MAX_LENGTH)
    String namespace;

    @Min(value = 1)
    @ServerOwned
    Integer revision;

    @Schema(description = "The timestamp when this revision was created or last updated.")
    @ServerOwned
    Instant updated;

    String description;

    List<@Valid Input<?>> inputs;

    @Schema(
        title = "Output values available and exposes to other flows.",
        description = "Output values make information about the execution of your Flow available and expose for other Kestra flows to use. Output values are similar to return values in programming languages."
    )
    @PluginProperty(dynamic = true)
    List<@Valid Output> outputs;

    // Hidden here and re-exposed by each subclass, otherwise FlowForExecution would inherit Output's required value through allOf.
    @Schema(hidden = true)
    @Override
    public List<Output> getOutputs() {
        return outputs;
    }

    @NotNull
    @Builder.Default
    @Schema(
        title = "Whether the flow is disabled.",
        description = "A disabled flow does not run: its triggers are paused and new executions are rejected."
    )
    boolean disabled = false;

    @Getter
    @NotNull
    @Builder.Default
    @ServerOwned
    boolean deleted = false;

    @NotNull
    @Builder.Default
    @Schema(
        description = "Whether this flow revision is a draft. Draft revisions are skipped when an execution starts without an explicit revision (webhooks, schedules, subflows, manual triggers). Executions can still target a draft by passing the revision explicitly."
    )
    @ServerOwned
    boolean draft = false;

    @Size(max = MESSAGE_MAX_LENGTH)
    @Schema(
        description = "Why this revision was saved, written by whoever saved it. It is set on the save request, not in the YAML source, and cannot be changed afterwards."
    )
    @ServerOwned
    String message;

    @Schema(
        description = "Identifies a flow created as a draft across the renames allowed until its first publish. Its playground executions carry it as the `system.draftId` label."
    )
    @ServerOwned
    String draftId;

    @Hidden
    @TenantId
    String tenantId;

    @JsonSerialize(using = ListOrMapOfLabelSerializer.class)
    @JsonDeserialize(using = ListOrMapOfLabelDeserializer.class)
    @tools.jackson.databind.annotation.JsonSerialize(using = Jackson3ListOrMapOfLabelSerializer.class)
    @tools.jackson.databind.annotation.JsonDeserialize(using = Jackson3ListOrMapOfLabelDeserializer.class)
    @Schema(
        description = "Labels as a list of Label (key/value pairs) or as a map of string to string.",
        implementation = Object.class,
        oneOf = {
            Label[].class,
            Map.class
        }
    )
    List<@Valid Label> labels;

    @Schema(
        type = "object",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE
    )
    Map<String, Object> variables;

    @Valid
    @Schema(description = "Routing requirements (tags + fallback) for this flow.")
    private FlowWorkerSelector workerSelector;
}
