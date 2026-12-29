package io.kestra.core.models.tasks;

import java.util.List;
import java.util.function.UnaryOperator;

import io.kestra.core.models.flows.Input;
import io.kestra.core.models.property.Property;
import io.kestra.plugin.core.flow.Approval;
import io.kestra.plugin.core.flow.PausableTask;
import io.kestra.plugin.core.flow.WorkingDirectory;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@SuperBuilder(toBuilder = true)
@Getter
@NoArgsConstructor
public class TaskForExecution implements TaskInterface {
    protected String id;

    protected String type;

    protected String version;

    protected List<TaskForExecution> tasks;

    protected List<Input<?>> inputs;

    protected ExecutableTask.SubflowId subflowId;

    protected Approval.Decisions decisions;

    protected Property<Approval.CommentRequired> commentRequired;

    protected Boolean approval;

    public static TaskForExecution of(TaskInterface task) {
        return of(task, UnaryOperator.identity());
    }

    /** Like {@link #of(TaskInterface)}, passing the resume inputs of every pausable task through {@code resumeInputsMapper}. */
    public static TaskForExecution of(TaskInterface task, UnaryOperator<List<Input<?>>> resumeInputsMapper) {
        List<Input<?>> inputs = null;

        if (task instanceof PausableTask pausableTask) {
            inputs = resumeInputsMapper.apply(pausableTask.resumeInputs());
        }

        TaskForExecutionBuilder<?, ?> taskForExecutionBuilder = TaskForExecution.builder()
            .id(task.getId())
            .type(task.getType())
            .inputs(inputs);

        if (task instanceof Approval approval) {
            taskForExecutionBuilder.decisions(approval.getDecisions()).commentRequired(approval.getCommentRequired()).approval(true);
        }

        if (task instanceof ExecutableTask<?> executableTask) {
            taskForExecutionBuilder.subflowId(executableTask.subflowId());
        }

        if (task instanceof FlowableTask<?> flowable) {
            taskForExecutionBuilder.tasks(flowable.allChildTasks().stream()
                .filter(child -> !(child instanceof WorkingDirectory.Open || child instanceof WorkingDirectory.Close))
                .map(child -> of(child, resumeInputsMapper))
                .toList());
        }

        return taskForExecutionBuilder.build();
    }
}
