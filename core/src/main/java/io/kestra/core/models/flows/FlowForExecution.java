package io.kestra.core.models.flows;

import java.util.List;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.TaskForExecution;
import io.kestra.core.models.triggers.AbstractTriggerForExecution;
import io.kestra.core.runners.ReusableInputsExpander;
import io.kestra.core.utils.ListUtils;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder(toBuilder = true)
@Getter
@ToString
@NoArgsConstructor
public class FlowForExecution extends AbstractFlow {
    @Valid
    @NotEmpty
    List<TaskForExecution> tasks;

    @Valid
    List<TaskForExecution> errors;

    @Valid
    @JsonProperty("finally")
    List<TaskForExecution> _finally;

    @Valid
    List<TaskForExecution> afterExecution;

    @Valid
    List<AbstractTriggerForExecution> triggers;

    /**
     * Like {@link #of(Flow)} with every {@code REUSABLE_INPUTS} reference inlined, in the flow's inputs (FORM grouping
     * preserved) and in its tasks' resume inputs, so the execute and resume forms submit the block's resolved inputs.
     */
    public static FlowForExecution of(Flow flow, ReusableInputsExpander reusableInputsExpander) {
        return project(flow, resumeInputs -> inlinedResumeInputs(flow, reusableInputsExpander, resumeInputs)).toBuilder()
            .inputs(flow.inlinedInputs(reusableInputsExpander))
            .build();
    }

    public static FlowForExecution of(Flow flow) {
        return project(flow, UnaryOperator.identity());
    }

    @Schema(hidden = false)
    @ArraySchema(schema = @Schema(implementation = OutputForExecution.Declaration.class))
    @Override
    public List<Output> getOutputs() {
        return super.getOutputs();
    }

    @JsonIgnore
    @Override
    public String getSource() {
        return null;
    }

    @Override
    public FlowForExecution toDeleted() {
        throw new UnsupportedOperationException("Can't delete a FlowForExecution");
    }

    private static FlowForExecution project(Flow flow, UnaryOperator<List<Input<?>>> resumeInputsMapper) {
        return FlowForExecution.builder()
            .id(flow.getId())
            .tenantId((flow.getTenantId()))
            .namespace(flow.getNamespace())
            .revision(flow.getRevision())
            .inputs(flow.getInputs())
            .outputs(ListUtils.emptyOnNull(flow.getOutputs()).stream().<Output> map(OutputForExecution::of).toList())
            .tasks(tasksForExecution(flow.getTasks(), resumeInputsMapper))
            .errors(tasksForExecution(flow.getErrors(), resumeInputsMapper))
            ._finally(tasksForExecution(flow.getFinally(), resumeInputsMapper))
            .afterExecution(tasksForExecution(flow.getAfterExecution(), resumeInputsMapper))
            .triggers(ListUtils.emptyOnNull(flow.getTriggers()).stream().map(AbstractTriggerForExecution::of).toList())
            .disabled(flow.isDisabled())
            .deleted(flow.isDeleted())
            .draft(flow.isDraft())
            .build();
    }

    private static List<TaskForExecution> tasksForExecution(List<Task> tasks, UnaryOperator<List<Input<?>>> resumeInputsMapper) {
        return ListUtils.emptyOnNull(tasks).stream().map(task -> TaskForExecution.of(task, resumeInputsMapper)).toList();
    }

    private static List<Input<?>> inlinedResumeInputs(Flow flow, ReusableInputsExpander reusableInputsExpander, List<Input<?>> resumeInputs) {
        if (reusableInputsExpander == null) {
            return resumeInputs;
        }
        try {
            return reusableInputsExpander.expand(flow.getTenantId(), flow.getNamespace(), resumeInputs);
        } catch (IllegalArgumentException | IllegalStateException | KestraRuntimeException e) {
            // Resume inputs are not validated when the flow is saved, so an unresolvable reference is left for the resume to report.
            return resumeInputs;
        }
    }
}
