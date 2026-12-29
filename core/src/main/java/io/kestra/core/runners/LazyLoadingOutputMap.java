package io.kestra.core.runners;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import io.kestra.core.utils.ReadOnlyDelegatingMap;

import io.micronaut.core.annotation.Nullable;

/**
 * The outputs of an execution keyed by task id, loaded only when they are read.
 * <p>
 * Reading one task loads the outputs of that task alone, listing the task ids loads nothing, and anything that walks the
 * values (iteration, serialization, equality) loads all of them at once. Loaded outputs are kept, and the map is thread-safe.
 */
public final class LazyLoadingOutputMap extends ReadOnlyDelegatingMap<String, Object> {
    private final Set<String> taskIds;
    private final Function<String, Object> taskLoader;
    private final Supplier<Map<String, Object>> allLoader;
    private final Supplier<TaskOutputsReference> reference;

    private final Map<String, Object> loadedByTaskId = new ConcurrentHashMap<>();
    private volatile Map<String, Object> all;

    /**
     * @param taskIds the ids of all the tasks this map has an entry for
     * @param taskLoader loads the outputs of one of these tasks, never returning null
     * @param allLoader loads the outputs of all these tasks
     */
    public LazyLoadingOutputMap(Set<String> taskIds, Function<String, Object> taskLoader, Supplier<Map<String, Object>> allLoader) {
        this(taskIds, taskLoader, allLoader, () -> null);
    }

    /**
     * @param reference describes these outputs to a worker, so it can load them by itself
     */
    public LazyLoadingOutputMap(Set<String> taskIds, Function<String, Object> taskLoader, Supplier<Map<String, Object>> allLoader, Supplier<TaskOutputsReference> reference) {
        this.taskIds = Collections.unmodifiableSet(taskIds);
        this.taskLoader = Objects.requireNonNull(taskLoader);
        this.allLoader = Objects.requireNonNull(allLoader);
        this.reference = Objects.requireNonNull(reference);
    }

    /**
     * Loads all the outputs that are not loaded yet.
     *
     * @return a map that no longer needs the repository
     */
    public Map<String, Object> loadAll() {
        if (all == null) {
            synchronized (this) {
                if (all == null) {
                    all = allLoader.get();
                }
            }
        }
        return all;
    }

    /**
     * @return what a worker needs to load these outputs by itself, or null when they can only be loaded here
     */
    @Nullable
    TaskOutputsReference reference() {
        return reference.get();
    }

    /**
     * Returns a view that applies the given operator to the outputs when they are loaded.
     *
     * @param operator must transform each entry independently of the others, and keep its key
     */
    LazyLoadingOutputMap transform(UnaryOperator<Map<String, Object>> operator) {
        return new LazyLoadingOutputMap(
            taskIds,
            taskId -> operator.apply(Map.of(taskId, get(taskId))).get(taskId),
            () -> operator.apply(loadAll())
        );
    }

    @Override
    protected Map<String, Object> getDelegate() {
        return loadAll();
    }

    @Override
    public Object get(Object key) {
        if (!(key instanceof String taskId) || !taskIds.contains(taskId)) {
            return null;
        }
        Map<String, Object> loaded = all;
        return loaded != null ? loaded.get(taskId) : loadedByTaskId.computeIfAbsent(taskId, taskLoader);
    }

    @Override
    public boolean containsKey(Object key) {
        return taskIds.contains(key);
    }

    @Override
    public Set<String> keySet() {
        return taskIds;
    }

    @Override
    public int size() {
        return taskIds.size();
    }

    @Override
    public boolean isEmpty() {
        return taskIds.isEmpty();
    }
}
