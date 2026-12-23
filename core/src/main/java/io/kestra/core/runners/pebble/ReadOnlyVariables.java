package io.kestra.core.runners.pebble;

import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.Set;

import io.kestra.core.models.executions.Variables;

import com.google.common.collect.Iterators;

/**
 * Read-only views of the variables given to an expression, which can call the methods of any variable it can read.
 * Functions trust variables like {@code flow} to know which tenant and namespace they act for.
 * <p>
 * Nested maps, lists and sets are wrapped when read, so large outputs are not copied at each rendering. The views must not have
 * a public method returning the original value, since an expression could call it.
 */
public final class ReadOnlyVariables {
    private ReadOnlyVariables() {
    }

    /**
     * Returns a new map, so a {@code set} never reaches the given variables, whose maps, lists and sets are read-only.
     */
    public static Map<String, Object> of(Map<String, Object> variables) {
        if (variables == null) {
            return new HashMap<>();
        }

        Map<String, Object> readOnly = HashMap.newHashMap(variables.size());
        variables.forEach((name, value) -> readOnly.put(name, wrap(value)));
        return readOnly;
    }

    /**
     * Returns the original value of a read-only view, or the given value if it is not one.
     */
    public static Object unwrap(Object value) {
        return switch (value) {
            case MapView map -> map.delegate;
            case ListView list -> list.delegate;
            case SetView set -> set.delegate;
            case null, default -> value;
        };
    }

    private static Object wrap(Object value) {
        return switch (value) {
            // Not wrapped: a view would lose its serializer, which keeps null values and the reference of stored outputs.
            case Variables outputs -> outputs;
            case MapView map -> map;
            case ListView list -> list;
            case SetView set -> set;
            case Map<?, ?> map -> new MapView(map);
            case List<?> list -> new ListView(list);
            case Set<?> set -> new SetView(set);
            case null, default -> value;
        };
    }

    private static final class MapView extends AbstractMap<Object, Object> {
        private final Map<Object, Object> delegate;

        @SuppressWarnings("unchecked")
        private MapView(Map<?, ?> delegate) {
            this.delegate = (Map<Object, Object>) delegate;
        }

        @Override
        public int size() {
            return delegate.size();
        }

        @Override
        public boolean containsKey(Object key) {
            return delegate.containsKey(key);
        }

        @Override
        public Object get(Object key) {
            return wrap(delegate.get(key));
        }

        @Override
        public Set<Entry<Object, Object>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<Object, Object>> iterator() {
                    return Iterators.unmodifiableIterator(
                        Iterators.transform(delegate.entrySet().iterator(), entry -> new SimpleImmutableEntry<>(entry.getKey(), wrap(entry.getValue())))
                    );
                }

                @Override
                public int size() {
                    return delegate.size();
                }
            };
        }
    }

    private static final class ListView extends AbstractList<Object> implements RandomAccess {
        private final List<?> delegate;

        private ListView(List<?> delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object get(int index) {
            return wrap(delegate.get(index));
        }

        @Override
        public int size() {
            return delegate.size();
        }
    }

    private static final class SetView extends AbstractSet<Object> {
        private final Set<?> delegate;

        private SetView(Set<?> delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean contains(Object value) {
            return delegate.contains(value);
        }

        @Override
        public Iterator<Object> iterator() {
            return Iterators.unmodifiableIterator(Iterators.transform(delegate.iterator(), ReadOnlyVariables::wrap));
        }

        @Override
        public int size() {
            return delegate.size();
        }
    }
}
