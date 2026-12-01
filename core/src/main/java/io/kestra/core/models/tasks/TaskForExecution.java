package io.kestra.core.models.tasks;

import java.util.List;
import java.util.function.UnaryOperator;

import io.kestra.core.models.flows.Input;
import io.kestra.plugin.core.flow.Pause;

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

    public static TaskForExecution of(TaskInterface task) {
        return of(task, UnaryOperator.identity());
    }

    /** Like {@link #of(TaskInterface)}, passing the resume inputs of every Pause task through {@code resumeInputsMapper}. */
    public static TaskForExecution of(TaskInterface task, UnaryOperator<List<Input<?>>> resumeInputsMapper) {
        List<Input<?>> inputs = null;

        if (task instanceof Pause pauseTask) {
            inputs = resumeInputsMapper.apply(pauseTask.getOnResume());
        }

        TaskForExecutionBuilder<?, ?> taskForExecutionBuilder = TaskForExecution.builder()
            .id(task.getId())
            .type(task.getType())
            .inputs(inputs);

        if (task instanceof ExecutableTask<?> executableTask) {
            taskForExecutionBuilder.subflowId(executableTask.subflowId());
        }

        if (task instanceof FlowableTask<?> flowable) {
            taskForExecutionBuilder.tasks(flowable.allChildTasks().stream().map(child -> of(child, resumeInputsMapper)).toList());
        }

        return taskForExecutionBuilder.build();
    }
}
