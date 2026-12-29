package io.kestra.core.utils;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReadOnlyDelegatingMapTest {

    @Test
    void readOnlyDelegatingMap() {
        var map = new TestMap();

        assertThat(map).hasSize(1);
        assertThat(map.isEmpty()).isFalse();
        assertThat(map.containsKey("key")).isTrue();
        assertThat(map.containsValue("value")).isTrue();
        assertThat(map.keySet()).hasSize(1);
        assertThat(map.get("key")).isEqualTo("value");
        assertThat(map.values()).hasSize(1);
        assertThat(map.entrySet()).hasSize(1);

        assertThrows(UnsupportedOperationException.class, () -> map.put("key", "value"));
        assertThrows(UnsupportedOperationException.class, () -> map.putAll(Map.of("key", "value")));
        assertThrows(UnsupportedOperationException.class, () -> map.clear());
        assertThrows(UnsupportedOperationException.class, () -> map.remove("key"));
    }

    @Test
    void shouldRejectChangesThroughTheViews() {
        var map = new TestMap();

        assertThrows(UnsupportedOperationException.class, () -> map.keySet().remove("key"));
        assertThrows(UnsupportedOperationException.class, () -> map.values().remove("value"));
        assertThrows(UnsupportedOperationException.class, () -> map.entrySet().iterator().next().setValue("other"));
        assertThat(map).isEqualTo(Map.of("key", "value"));
    }

    private static class TestMap extends ReadOnlyDelegatingMap<String, String> {

        private final Map<String, String> delegate = new HashMap<>(Map.of("key", "value"));

        @Override
        protected Map<String, String> getDelegate() {
            return delegate;
        }
    }

}