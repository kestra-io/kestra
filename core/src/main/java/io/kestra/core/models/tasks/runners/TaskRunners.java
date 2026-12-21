package io.kestra.core.models.tasks.runners;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.Task;

/**
 * Tells which tasks run on the {@code taskRunner} every task inherits from {@link Task}, rather than on one they
 * declare and run themselves, as script and CLI tasks do.
 */
public final class TaskRunners {
    private static final String TASK_RUNNER_FIELD = "taskRunner";
    private static final Map<Class<?>, Boolean> OWN_TASK_RUNNER = new ConcurrentHashMap<>();

    private TaskRunners() {
    }

    /**
     * @return whether the task class, or one of its superclasses below {@link Task}, declares its own
     *         {@code taskRunner} field, which shadows the inherited one with its own default and handling.
     */
    public static boolean declaresOwnTaskRunner(Class<?> taskClass) {
        return OWN_TASK_RUNNER.computeIfAbsent(taskClass, TaskRunners::findOwnTaskRunner);
    }

    /**
     * @return whether the worker has to run the task on its {@code taskRunner}: a runnable task setting the inherited
     *         property, which the task itself knows nothing about.
     */
    public static boolean usesTaskRunnerSeam(Task task) {
        return task instanceof RunnableTask && task.getTaskRunner() != null && !declaresOwnTaskRunner(task.getClass());
    }

    private static boolean findOwnTaskRunner(Class<?> taskClass) {
        for (Class<?> current = taskClass; current != null && current != Task.class; current = current.getSuperclass()) {
            for (var field : current.getDeclaredFields()) {
                if (TASK_RUNNER_FIELD.equals(field.getName())) {
                    return true;
                }
            }
        }
        return false;
    }
}
