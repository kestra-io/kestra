package io.kestra.core.operations;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;

import org.slf4j.Logger;

import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextProperty;
import io.kestra.core.runners.WorkingDir;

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
     * @return a directory of the operation's own on the worker, deleted once the run has ended.
     */
    WorkingDir workingDir();

    /**
     * Renders a property of the spec. Its {@code secret()} and {@code kv()} calls resolve within the scope, as for a
     * flow of its namespace, and fail for the instance.
     */
    <T> RunContextProperty<T> render(Property<T> property);

    /**
     * Keeps a file with the answer, in the storage of the tenant or the namespace of the scope.
     *
     * @param name a plain file name, unique within the operation.
     * @return the URI of the file, to put in the answer.
     * @throws UnsupportedOperationException for an operation of the instance, which has no storage of its own.
     */
    URI attach(String name, Path file) throws IOException;

    /**
     * @return {@code true} once the operation timed out or the worker is stopping, so a loop can end early.
     */
    boolean isStopping();

    /**
     * A service of the worker, for an operation of a plugin that needs more than its own properties, such as a
     * repository or a resolver.
     */
    <T> T service(Class<T> type);
}
