package io.kestra.core.models.operations;

import org.slf4j.Logger;

/**
 * What an {@link Operation} can use while it runs. Every method throws once {@link Operation#run} has returned.
 *
 * @param <O> the answer of the operation, also the type of its intermediate values.
 */
public interface OperationContext<O extends OperationOutput> {

    String operationId();

    OperationScope scope();

    WorkerInfo worker();

    Logger logger();

    Feedback<O> feedback();

    /**
     * @return {@code true} once the operation timed out or the worker is stopping, so a loop can end early.
     */
    boolean isStopping();
}
