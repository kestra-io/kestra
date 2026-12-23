package io.kestra.core.docs;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.plugins.RegisteredPlugin;
import io.kestra.plugin.core.log.Log;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@KestraTest
class JsonSchemaStubTest {

    @Inject
    JsonSchemaGenerator jsonSchemaGenerator;

    @ParameterizedTest
    @ValueSource(
        strings = {
            "io.kestra.plugin.core.log.Log",
            "io.kestra.plugin.core.flow.Sequential",
            "io.kestra.plugin.core.trigger.Schedule",
            "io.kestra.plugin.core.flow.LoopUntil"
        }
    )
    void shouldDescribeATypeAsTheFullSchemaDoesWhenItsStubIsCompleted(String type) {
        Map<String, Object> full = definitions(JsonSchemaCompactor.compact(jsonSchemaGenerator.schemas(Flow.class)));
        Map<String, Object> stubbed = new LinkedHashMap<>(definitions(JsonSchemaCompactor.compact(jsonSchemaGenerator.schemasWithStubs(Flow.class, false, Set.of()))));
        Set<String> leaves = stubbed.entrySet().stream()
            .filter(entry -> ((Map<?, ?>) entry.getValue()).containsKey("$stub"))
            .map(Map.Entry::getKey)
            .collect(java.util.stream.Collectors.toSet());
        assertThat(leaves).contains(type);

        stubbed.putAll(jsonSchemaGenerator.definitionsOf(type));

        assertThat(expand(stubbed.get(type), stubbed, leaves, new ArrayDeque<>()))
            .isEqualTo(expand(full.get(type), full, leaves, new ArrayDeque<>()));
    }

    @Test
    void shouldMarkTasksAsStubsAcceptingTheirAliases() {
        Map<String, Object> stubbed = definitions(jsonSchemaGenerator.schemasWithStubs(Task.class, false, Set.of()));

        Map<?, ?> stub = (Map<?, ?>) stubbed.get("io.kestra.plugin.core.flow.LoopUntil");
        assertThat(stub.get("$stub")).isEqualTo(true);
        assertThat(stub.get("properties")).isEqualTo(
            Map.of(
                "id", Map.of("type", "string"),
                "type", Map.of("enum", List.of("io.kestra.plugin.core.flow.LoopUntil", "io.kestra.plugin.core.flow.WaitFor"))
            )
        );
        assertThat(stub.get("required")).isEqualTo(List.of("id", "type"));
        assertThat(stub.get("allOf")).isEqualTo(List.of(Map.of("$ref", "#/definitions/stub-base-task")));
    }

    @ParameterizedTest
    @CsvSource(
        {
            "stub-base-task, io.kestra.plugin.core.log.Log",
            "stub-base-trigger, io.kestra.plugin.core.trigger.Schedule"
        }
    )
    @SuppressWarnings("unchecked")
    void shouldShareTheBasePropertiesOfStubsAsTheFullSchemaDescribesThem(String baseName, String type) {
        Map<String, Object> full = definitions(jsonSchemaGenerator.schemas(Flow.class));
        Map<String, Object> stubbed = definitions(jsonSchemaGenerator.schemasWithStubs(Flow.class, false, Set.of()));

        Map<String, Object> base = (Map<String, Object>) stubbed.get(baseName);
        Map<String, Object> properties = (Map<String, Object>) base.get("properties");
        Map<String, Object> fullProperties = (Map<String, Object>) ((Map<String, Object>) full.get(type)).get("properties");

        assertThat(base).containsOnlyKeys("type", "properties");
        assertThat(properties).containsKeys("id", "description", "disabled", "workerSelector").doesNotContainKeys("type", "message", "cron");
        properties.forEach(
            (name, property) -> assertThat(expand(property, stubbed, Set.of(), new ArrayDeque<>()))
                .isEqualTo(expand(fullProperties.get(name), full, Set.of(), new ArrayDeque<>()))
        );
    }

    @Test
    void shouldCompleteEveryStubWhenATypeIsInstalledInTwoVersions() throws Exception {
        RegisteredPlugin first = pluginWithTask(Log.class, "1.0.0");
        RegisteredPlugin second = pluginWithTask(loadAgain(Log.class), "2.0.0");
        PluginRegistry registry = mock(PluginRegistry.class);
        when(registry.plugins()).thenReturn(List.of(first, second));
        JsonSchemaGenerator generator = new JsonSchemaGenerator(registry);

        Map<String, Object> stubs = definitions(generator.schemasWithStubs(Task.class, false, Set.of()));
        Map<String, Object> completing = generator.definitionsOf(Log.class.getName());

        List<String> names = List.of(Log.class.getName() + "_1.0.0", Log.class.getName() + "_2.0.0");
        assertThat(stubs).containsKeys(names.toArray(String[]::new));
        assertThat(names).allSatisfy(name -> assertThat((Map<String, Object>) completing.get(name)).doesNotContainKey("$stub").containsKey("properties"));
    }

    private static RegisteredPlugin pluginWithTask(Class<? extends Task> task, String version) {
        RegisteredPlugin plugin = mock(RegisteredPlugin.class);
        when(plugin.getTasks()).thenReturn(List.of(task));
        when(plugin.version()).thenReturn(version);
        return plugin;
    }

    /** Loads a second class of the same name, as another version of a plugin does. */
    private static Class<? extends Task> loadAgain(Class<? extends Task> type) throws ClassNotFoundException {
        ClassLoader loader = new ClassLoader(type.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(type.getName())) {
                    return super.loadClass(name, resolve);
                }
                try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    byte[] bytes = in.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        };
        return loader.loadClass(type.getName()).asSubclass(Task.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> definitions(Map<String, Object> schema) {
        return (Map<String, Object>) schema.get("definitions");
    }

    /** Resolves every reference but those to another task or trigger, so that two ways of sharing subschemas compare equal. */
    @SuppressWarnings("unchecked")
    private static Object expand(Object node, Map<String, Object> definitions, Set<String> leaves, Deque<String> path) {
        if (node instanceof List<?> list) {
            return list.stream().map(value -> expand(value, definitions, leaves, path)).toList();
        }
        if (!(node instanceof Map<?, ?> map)) {
            return node;
        }
        if (map.size() == 1 && map.get("$ref") instanceof String ref) {
            String name = ref.substring(ref.lastIndexOf('/') + 1);
            String unsuffixed = name.contains("@") ? name.substring(0, name.indexOf('@')) : name;
            if (leaves.contains(name) || path.contains(unsuffixed)) {
                return Map.of("$ref", unsuffixed);
            }
            path.push(unsuffixed);
            Object expanded = expand(definitions.get(name), definitions, leaves, path);
            path.pop();
            return expanded;
        }

        Map<String, Object> expanded = new LinkedHashMap<>();
        map.forEach((key, value) -> expanded.put((String) key, expand(value, definitions, leaves, path)));
        // The compacted form of `allOf: [subtype, annotation]` branches: the annotation beside a single shared list.
        if (
            expanded.size() > 1 && expanded.get("anyOf") instanceof List<?> anyOf && anyOf.size() == 1
                && anyOf.getFirst() instanceof Map<?, ?> list && list.size() == 1 && list.get("anyOf") instanceof List<?> subtypes
        ) {
            Map<String, Object> annotation = new LinkedHashMap<>(expanded);
            annotation.remove("anyOf");
            return Map.of("anyOf", new ArrayList<>(subtypes.stream().map(subtype -> Map.of("allOf", List.of(subtype, annotation))).toList()));
        }
        return expanded;
    }
}
