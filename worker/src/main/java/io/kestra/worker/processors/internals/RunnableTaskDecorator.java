package io.kestra.worker.processors.internals;

import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.WorkerTask;

/**
 * Lets an edition run a runnable task elsewhere than in the worker process, by handing the worker the task to run in
 * place of the declared one. Without such a bean, the worker runs the declared task.
 */
public interface RunnableTaskDecorator {
    /**
     * Called once per attempt, before the task starts: it must not start the task itself.
     *
     * @return the task the worker runs, stops and kills in place of {@code task}, which may be {@code task} itself.
     */
    RunnableTask<?> decorate(WorkerTask workerTask, RunnableTask<?> task);
}
