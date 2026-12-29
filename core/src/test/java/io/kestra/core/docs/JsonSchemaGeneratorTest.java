package io.kestra.core.docs;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;

import io.kestra.core.Helpers;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.annotations.TicketingField;
import io.kestra.core.models.assets.AssetsDeclaration;
import io.kestra.core.models.assets.Custom;
import io.kestra.core.models.assets.External;
import io.kestra.core.models.assets.TriggerAssetsDeclaration;
import io.kestra.core.models.dashboards.Dashboard;
import io.kestra.core.models.dashboards.GraphStyle;
import io.kestra.core.models.enums.MonacoLanguages;
import io.kestra.core.models.flows.DependsOn;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.input.FormInput;
import io.kestra.core.models.flows.input.IntInput;
import io.kestra.core.models.flows.input.ReusableInputsInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.VoidOutput;
import io.kestra.core.models.tasks.logs.LogExporter;
import io.kestra.core.models.tasks.logs.LogRecord;
import io.kestra.core.models.tasks.retrys.Constant;
import io.kestra.core.models.tasks.runners.TaskRunner;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.plugins.RegisteredPlugin;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.test.TestSuite;
import io.kestra.core.test.flow.Assertion;
import io.kestra.plugin.core.dashboard.data.Executions;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.flow.Dag;
import io.kestra.plugin.core.log.Log;
import io.kestra.plugin.core.storage.Reverse;
import io.kestra.plugin.core.trigger.Schedule;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.inject.Inject;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@KestraTest
class JsonSchemaGeneratorTest {

    @Inject
    JsonSchemaGenerator jsonSchemaGenerator;

    @SuppressWarnings("unchecked")
    @Test
    void selectInputValuesAcceptsStringOrObject() {
        Map<String, Object> properties = jsonSchemaGenerator.properties(
            io.kestra.core.models.flows.Input.class,
            io.kestra.core.models.flows.input.SelectInput.class
        );
        var props = (Map<String, Map<String, Object>>) properties.get("properties");
        var values = props.get("values");
        assertThat((String) values.get("type"), is("array"));

        // items must accept either a plain string or an object with label/value.
        // Swagger2Module emits the anyOf when @Schema(anyOf=...) is set on the referenced type.
        Map<String, Object> items = (Map<String, Object>) values.get("items");
        String rendered = items.toString();
        assertThat(rendered, anyOf(containsString("anyOf"), containsString("oneOf")));
        assertThat(rendered, containsString("string"));
        assertThat(rendered, anyOf(containsString("label"), containsString("ValueOption")));
    }

    @Inject
    PluginRegistry pluginRegistry;

    @BeforeAll
    public static void beforeAll() {
        Helpers.loadExternalPluginsFromClasspath();
    }

    @SuppressWarnings("unchecked")
    @Test
    void tasks() {
        List<RegisteredPlugin> scan = pluginRegistry.externalPlugins();
        Class<? extends Task> cls = scan
            .stream()
            .filter(rp -> rp.group().equals("io.kestra.plugin.templates"))
            .findFirst()
            .map(RegisteredPlugin::getTasks)
            .map(List::getFirst)
            .orElseThrow();

        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, cls);
        Map<String, Map<String, Object>> generatedProperties = (Map<String, Map<String, Object>>) generate.get("properties");
        assertThat(generatedProperties.size(), is(7));
        assertThat(generatedProperties.containsKey("assets"), is(true));

        Map<String, Object> format = properties(generate).get("format");
        assertThat(format.get("default"), is("{}"));

        generate = jsonSchemaGenerator.outputs(Task.class, cls);
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).size(), is(1));
    }

    @SuppressWarnings("unchecked")
    @Test
    void flow() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> generate = jsonSchemaGenerator.schemas(Flow.class);

            var definitions = (Map<String, Map<String, Object>>) generate.get("definitions");

            var flow = definitions.get(Flow.class.getName());
            assertThat((List<String>) flow.get("required"), not(contains("deleted")));
            assertThat((List<String>) flow.get("required"), hasItems("id", "namespace", "tasks"));

            Map<String, Object> items = map(
                properties(flow)
                    .get("tasks")
                    .get("items")
            );
            assertThat(items.containsKey("anyOf"), is(true));
            assertThat(items.containsKey("oneOf"), is(false));

            var log = definitions.get(Log.class.getName());
            assertThat((List<String>) log.get("required"), not(contains("level")));
            assertThat((String) ((Map<String, Map<String, Object>>) log.get("properties")).get("level").get("markdownDescription"), containsString("Default value is : `INFO`"));
            assertThat(((String) ((Map<String, Map<String, Object>>) log.get("properties")).get("message").get("markdownDescription")).contains("can be a string"), is(true));
            assertThat(((Map<String, Map<String, Object>>) log.get("properties")).get("type").containsKey("pattern"), is(false));
            assertThat(((Map<String, Map<String, Object>>) log.get("properties")).get("description").get("$group"), is("advanced"));
            assertThat(((Map<String, Map<String, Object>>) log.get("properties")).get("level").containsKey("$group"), is(false));
            assertThat((String) log.get("markdownDescription"), containsString("##### Examples"));
            assertThat((String) log.get("markdownDescription"), containsString("level: DEBUG"));

            var logType = definitions.get(Log.class.getName());
            assertThat(logType, is(notNullValue()));

            var requiredWithDefault = definitions.get("io.kestra.core.docs.JsonSchemaGeneratorTest-RequiredWithDefault");
            assertThat(requiredWithDefault, is(notNullValue()));
            assertThat((List<String>) requiredWithDefault.get("required"), not(containsInAnyOrder("requiredWithDefault", "anotherRequiredWithDefault")));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldCompactTheFlowSchemaWithoutLosingTheSharedContent() {
        Map<String, Object> schema = jsonSchemaGenerator.schemas(Flow.class);

        Map<String, Object> compact = JsonSchemaCompactor.compact(schema);

        var compactDefinitions = (Map<String, Map<String, Object>>) compact.get("definitions");
        Map<String, Object> inlineItems = flowTasksItems(schema);
        String listRef = (String) flowTasksItems(compact).get("$ref");
        assertThat(listRef, startsWith("#/definitions/shared-subtypes"));
        assertThat(compactDefinitions.get(listRef.substring("#/definitions/".length())), is(Map.of("$ref", "#/definitions/" + Task.class.getName())));
        assertThat((List<Object>) inlineItems.get("anyOf"), not(empty()));
        assertThat(compactDefinitions.get(Task.class.getName()).get("anyOf"), is(inlineItems.get("anyOf")));

        // A single-task property keeps its annotation once, beside one reference to the list.
        Map<String, Object> dagTask = properties(compactDefinitions.get(Dag.DagTask.class.getName().replace('$', '-'))).get("task");
        assertThat(dagTask.get("anyOf"), is(List.of(Map.of("$ref", listRef))));
        assertThat(dagTask, hasEntry("title", "The task within the DAG"));

        String retryRef = (String) properties(compactDefinitions.get(Log.class.getName())).get("retry").get("$ref");
        assertThat(retryRef, startsWith("#/definitions/shared-property-retry"));
        assertThat(properties(compactDefinitions.get(Return.class.getName())).get("retry"), is(Map.of("$ref", retryRef)));
        assertThat(compactDefinitions.get(retryRef.substring("#/definitions/".length())), hasEntry("title", "Retry"));

        assertThat(schema.toString(), containsString("##### Examples"));
        assertThat(compact.toString(), not(containsString("##### Examples")));
        assertThat(compact.toString(), allOf(containsString("$dynamic"), containsString("$group")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> flowTasksItems(Map<String, Object> schema) {
        var definitions = (Map<String, Map<String, Object>>) schema.get("definitions");
        var properties = (Map<String, Map<String, Object>>) definitions.get(Flow.class.getName()).get("properties");
        return (Map<String, Object>) properties.get("tasks").get("items");
    }

    @SuppressWarnings("unchecked")
    @Test
    void outputAssetsAcceptExpressionsAndFreeFormTypes() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);
            Map<String, Object> generate = jsonSchemaGenerator.schemas(Flow.class);
            var definitions = (Map<String, Map<String, Object>>) generate.get("definitions");

            // External is inferred, never declared, so it is not offered as an asset type
            assertThat(definitions, not(hasKey(External.class.getName())));
            // the custom asset is the free-form branch, so its type stays an open string
            var customType = properties(definitions.get(Custom.class.getName())).get("type");
            assertThat(customType.get("type"), is("string"));
            assertThat(customType, not(hasKey("const")));

            com.networknt.schema.Schema schema = SchemaRegistry.withDialect(Dialects.getDraft7()).getSchema(toolsJson(generate));
            // the whole assets.outputs declaration is rendered at runtime, so an expression is as valid as a literal
            assertThat(validate(schema, flowWithOutputAsset("id: trips", "namespace: \"{{ flow.namespace }}\"", "type: " + External.class.getName())), is(empty()));
            assertThat(validate(schema, flowWithOutputAsset("id: \"{{ taskrun.value }}_trips\"", "type: " + External.class.getName())), is(empty()));
            // a type no asset plugin provides is deserialized as a custom asset, so the schema accepts it as well
            assertThat(validate(schema, flowWithOutputAsset("id: trips", "namespace: company.team", "type: com.acme.assets.Warehouse")), is(empty()));
            // a literal is still held to its format
            assertThat(validate(schema, flowWithOutputAsset("id: trips", "namespace: Company Team", "type: " + External.class.getName())), is(not(empty())));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldAcceptExpressionWhenEnumPropertyIsDynamic() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);
            Map<String, Object> flowSchema = jsonSchemaGenerator.schemas(Flow.class);
            com.networknt.schema.Schema schema = SchemaRegistry.withDialect(Dialects.getDraft7()).getSchema(toolsJson(flowSchema));

            // untyped branches, or the no-code editor renders a type switch instead of a select
            var definitions = (Map<String, Map<String, Object>>) flowSchema.get("definitions");
            var anyOf = (List<Map<String, Object>>) properties(definitions.get(Log.class.getName())).get("level").get("anyOf");
            assertThat(anyOf, everyItem(not(hasKey("type"))));

            assertThat(validate(schema, flowWithLogLevel("WARN")), is(empty()));
            assertThat(validate(schema, flowWithLogLevel("\"{{ vars.level }}\"")), is(empty()));
            assertThat(validate(schema, flowWithLogLevel("\"{% if true %}WARN{% endif %}\"")), is(empty()));
            assertThat(validate(schema, flowWithLogLevel("WARNING")), is(not(empty())));

            // the no-code editor picks its dropdown from a top-level enum in the plugin schema
            Map<String, Object> level = properties(jsonSchemaGenerator.properties(Task.class, Log.class)).get("level");
            assertThat((List<String>) level.get("enum"), hasItems("INFO", "WARN"));
        });
    }

    private static String flowWithLogLevel(String level) {
        return """
            id: dynamic-enum
            namespace: company.team
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
                level: %s
            """.formatted(level);
    }

    private static String flowWithOutputAsset(String... assetProperties) {
        return """
            id: assets
            namespace: company.team
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
                assets:
                  outputs:
                    - %s
            """.formatted(String.join("\n" + " ".repeat(10), assetProperties));
    }

    private static List<com.networknt.schema.Error> validate(com.networknt.schema.Schema schema, String flow) {
        try {
            return schema.validate(toolsJson(JacksonMapper.ofYaml().readTree(flow)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // the schema validator reads Jackson 3 trees, the generator and the flow parser produce Jackson 2 ones
    private static JsonNode toolsJson(Object value) {
        try {
            return JsonMapper.builder().build().readTree(JacksonMapper.ofJson().writeValueAsString(value));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void flowSchemaExcludesEeOnlyInputTypes() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            String schema = jsonSchemaGenerator.schemas(Flow.class).toString();

            // @EeOnly input types (e.g. REUSABLE_INPUTS) must not surface in the open-source flow schema — neither in
            // the polymorphic anyOf/const subtype branches nor in the type/itemType enum arrays (REUSABLE_INPUTS was
            // leaking through the latter).
            assertThat(schema, not(containsString("REUSABLE_INPUTS")));
            // the class name is not the type name, so it survives the string strip: the subtype's definitions and the
            // anyOf branch reaching them by $ref have to go too, or a reusable-inputs input still validates, minus its
            // discriminator
            assertThat(schema, not(containsString("ReusableInputsInput")));
            assertThat(schema, not(containsString("TableInput")));
            assertThat(schema, not(containsString("AssetInput")));
            // sanity: ordinary input types are still present
            assertThat(schema, containsString("EMAIL"));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldOmitServerOwnedFieldsFromEditorSchemas() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            var flowDefinitions = (Map<String, Map<String, Object>>) jsonSchemaGenerator.schemas(Flow.class).get("definitions");
            var flowProperties = properties(flowDefinitions.get(Flow.class.getName()));
            assertThat(List.of("revision", "updated", "deleted", "draft"), everyItem(not(in(flowProperties.keySet()))));
            assertThat(flowProperties.keySet(), hasItems("id", "namespace", "disabled"));

            var testSuiteDefinitions = (Map<String, Map<String, Object>>) jsonSchemaGenerator.schemas(TestSuite.class).get("definitions");
            var testSuiteProperties = properties(testSuiteDefinitions.get(TestSuite.class.getName()));
            assertThat(List.of("source", "deleted"), everyItem(not(in(testSuiteProperties.keySet()))));
            assertThat(testSuiteProperties.keySet(), hasItems("id", "flowId", "testCases"));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void assertionOperatorsShouldFormARequiredGroup() {
        var definitions = (Map<String, Map<String, Object>>) jsonSchemaGenerator.schemas(TestSuite.class).get("definitions");
        var assertion = definitions.get(Assertion.class.getName());
        var assertionProperties = properties(assertion);

        assertThat((List<String>) assertion.get("$requiredGroups"), contains(Assertion.OPERATORS_GROUP));
        Arrays.stream(Assertion.Operator.values()).forEach(operator ->
            assertThat(operator.key, assertionProperties.get(operator.key).get("$group"), is(Assertion.OPERATORS_GROUP))
        );
        assertThat(assertionProperties.get("description").containsKey("$group"), is(false));
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldOmitPropertiesThatCannotHoldAValueWhenTheInputTypeIsVoid() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            var definitions = (Map<String, Map<String, Object>>) jsonSchemaGenerator.schemas(Flow.class).get("definitions");
            var formProperties = properties(definitionOf(definitions, FormInput.class));
            var intProperties = properties(definitionOf(definitions, IntInput.class));

            assertThat(List.of("defaults", "prefill"), everyItem(not(in(formProperties.keySet()))));
            assertThat(formProperties.keySet(), hasItems("id", "inputs", "displayName"));
            assertThat(intProperties.keySet(), hasItems("defaults", "prefill"));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldListOnlyOpenSourceOutputTypesWhenGeneratingTheFlowOutputSchema() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> schema = jsonSchemaGenerator.schemas(Flow.class);
            var definitions = (Map<String, Map<String, Object>>) schema.get("definitions");
            var output = definitions.get(io.kestra.core.models.flows.Output.class.getName());
            var type = (Map<String, Object>) ((Map<String, Object>) output.get("properties")).get("type");

            assertThat((List<String>) type.get("enum"), containsInAnyOrder(
                "STRING", "INT", "FLOAT", "BOOL", "DATETIME", "DATE", "TIME", "DURATION", "FILE", "JSON", "ION", "URI", "SECRET", "ARRAY", "YAML"
            ));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void excludedInputTypesLeaveNoBranchOrDefinitionBehind() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> schema = jsonSchemaGenerator.schemas(Flow.class);
            var definitions = (Map<String, Map<String, Object>>) schema.get("definitions");
            var flow = definitions.get(Flow.class.getName());
            var inputs = (Map<String, Object>) ((Map<String, Object>) flow.get("properties")).get("inputs");
            var items = (Map<String, Object>) inputs.get("items");
            var branches = (List<Map<String, Object>>) items.get("anyOf");

            String excluded = ReusableInputsInput.class.getName();
            assertThat(
                "no anyOf branch may reach the excluded subtype",
                branches.stream().map(branch -> String.valueOf(branch.get("$ref"))).toList(),
                everyItem(not(containsString(excluded)))
            );
            assertThat(
                "the excluded subtype's definitions, orphaned by the branch removal, must go with it",
                definitions.keySet().stream().filter(key -> key.startsWith(excluded)).toList(), is(empty())
            );
            // a body definition shared with the surviving subtypes must stay
            assertThat(definitions, hasKey(DependsOn.class.getName()));
            assertThat(branches, hasSize(greaterThan(1)));
        });
    }

    @Test
    void excludedInputTypesAreStrippedForTheTargetedSchemaOnly() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator standard = applicationContext.getBean(JsonSchemaGenerator.class);
            JsonSchemaGenerator excludingEmail = new JsonSchemaGenerator(applicationContext.getBean(PluginRegistry.class)) {
                @Override
                protected Set<String> excludedInputTypes(Class<?> cls) {
                    return Flow.class.equals(cls) ? Set.of("EMAIL") : super.excludedInputTypes(cls);
                }
            };

            // the default generator offers EMAIL, so its absence below is the override's doing and not a schema change
            assertThat(standard.schemas(Flow.class).toString(), containsString("EMAIL"));
            // the strip has to run before discriminator wrappers collapse: afterwards the subtype is a flat definition
            // reached by $ref, with no branch left to remove, and EMAIL would survive here
            assertThat(excludingEmail.schemas(Flow.class).toString(), not(containsString("EMAIL")));
            // a class the override does not target keeps the default (empty) exclusion set
            assertThat(excludingEmail.schemas(Dashboard.class).toString(), is(standard.schemas(Dashboard.class).toString()));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void task() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> generate = jsonSchemaGenerator.schemas(Task.class);

            var definitions = (Map<String, Map<String, Object>>) generate.get("definitions");
            var task = definitions.get(Task.class.getName());
            Assertions.assertNotNull(task.get("anyOf"));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void taskSchemaCollapsesSingleUseDiscriminatorWrapper() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> generate = jsonSchemaGenerator.schemas(Task.class);
            var definitions = (Map<String, Map<String, Object>>) generate.get("definitions");

            String base = "io.kestra.core.http.client.configurations.BasicAuthConfiguration";
            assertThat(
                "the plain definition, only ever used by its own wrapper, must be inlined away instead of kept as a separate entry",
                definitions.containsKey(base + "-1"), is(false)
            );

            var wrapper = definitions.get(base + "-2");
            assertThat("the wrapper must survive, carrying its own discriminator addition", wrapper, is(notNullValue()));
            assertThat((List<String>) wrapper.get("required"), hasItem("type"));

            var properties = (Map<String, Object>) wrapper.get("properties");
            assertThat(
                "the original class's own properties must not be lost in the merge",
                properties.keySet(), hasItems("username", "password")
            );
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void taskRunner() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> generate = jsonSchemaGenerator.schemas(TaskRunner.class);

            var definitions = (Map<String, Map<String, Object>>) generate.get("definitions");
            var taskRunner = definitions.get(TaskRunner.class.getName());
            Assertions.assertNotNull(taskRunner.get("$ref"));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void logShipper() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> generate = jsonSchemaGenerator.schemas(LogExporter.class);

            var definitions = (Map<String, Map<String, Object>>) generate.get("definitions");
            var logShipper = definitions.get(LogExporter.class.getName());
            Assertions.assertNotNull(logShipper.get("$ref"));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void trigger() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> jsonSchema = jsonSchemaGenerator.generate(AbstractTrigger.class, AbstractTrigger.class);
            assertThat(
                (Map<String, Object>) jsonSchema.get("properties"), allOf(
                    Matchers.aMapWithSize(4),
                    hasKey("stopAfter"),
                    hasKey("type"),
                    hasKey("allowConcurrent"),
                    hasKey("when")
                )
            );
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldOfferAssetFailureBehaviorOnTasksOnly() {
        Map<String, Object> schema = jsonSchemaGenerator.schemas(Flow.class, false);
        Map<String, Map<String, Object>> definitions = (Map<String, Map<String, Object>>) schema.get("definitions");

        Map<String, Object> taskAssets = (Map<String, Object>) definitions.get(AssetsDeclaration.class.getName()).get("properties");
        Map<String, Object> triggerAssets = (Map<String, Object>) definitions.get(TriggerAssetsDeclaration.class.getName()).get("properties");
        assertThat(taskAssets, hasKey("assetFailureBehavior"));
        assertThat(triggerAssets, allOf(hasKey("outputs"), not(hasKey("assetFailureBehavior"))));
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldExposeAvailableZoneIdsAndOffsetPatternWhenFieldIsAnnotatedWithTimezoneId() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(AbstractTrigger.class, Schedule.class);

        Map<String, Object> timezone = ((Map<String, Map<String, Object>>) generate.get("properties")).get("timezone");
        assertThat(timezone, is(not(nullValue())));

        // The schema is `anyOf: [{enum: [...zoneIds]}, {pattern: ...offset...}]` so YAML editors get autocomplete
        // from the enum branch while still accepting offset-style timezones (e.g. `+02:00`, `GMT-05:00`).
        List<Map<String, Object>> anyOf = (List<Map<String, Object>>) timezone.get("anyOf");
        assertThat(anyOf, is(not(nullValue())));
        assertThat(anyOf, hasSize(2));

        List<String> enumValues = (List<String>) anyOf.get(0).get("enum");
        assertThat(enumValues, hasItems("UTC", "Europe/Paris", "Asia/Tokyo", "America/New_York", "EST"));
        assertThat(enumValues.size(), greaterThanOrEqualTo(ZoneId.getAvailableZoneIds().size()));

        String pattern = (String) anyOf.get(1).get("pattern");
        assertThat(pattern, is(not(nullValue())));
        assertThat("+02:00".matches(pattern), is(true));
        assertThat("-05:30".matches(pattern), is(true));
        assertThat("Z".matches(pattern), is(true));
        assertThat("GMT+01:00".matches(pattern), is(true));
        assertThat("UTC-05:00".matches(pattern), is(true));
        assertThat("not-a-timezone".matches(pattern), is(false));
    }

    @SuppressWarnings("unchecked")
    @Test
    void dag() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> generate = jsonSchemaGenerator.schemas(Dag.class);

            var definitions = (Map<String, Map<String, Object>>) generate.get("definitions");

            var dag = definitions.get(Dag.class.getName());
            assertThat((List<String>) dag.get("required"), not(contains("errors")));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void returnTask() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> returnSchema = jsonSchemaGenerator.schemas(Return.class);
            var definitions = (Map<String, Map<String, Object>>) returnSchema.get("definitions");
            var returnTask = definitions.get(Return.class.getName());
            var metrics = (List<Object>) returnTask.get("$metrics");
            assertThat(metrics.size(), is(2));

            var properties = (Map<String, Object>) returnTask.get("properties");
            var typeProperty = (Map<String, Object>) properties.get("type");
            assertThat(typeProperty, is(notNullValue()));

            var firstMetric = (Map<String, Object>) metrics.getFirst();
            assertThat(firstMetric.get("name"), is("length"));
            assertThat(firstMetric.get("type"), is("counter"));
            var secondMetric = (Map<String, Object>) metrics.get(1);
            assertThat(secondMetric.get("name"), is("duration"));
            assertThat(secondMetric.get("type"), is("timer"));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void testEnum() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, TaskWithEnum.class);
        assertThat(generate, is(not(nullValue())));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).size(), is(7));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("stringWithDefault").get("default"), is("default"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("uri").get("$internalStorageURI"), is(true));
    }

    @SuppressWarnings("unchecked")
    @Test
    void betaTask() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, BetaTask.class);
        assertThat(generate, is(not(nullValue())));
        assertThat(generate.get("$beta"), is(true));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).size(), is(3));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("beta").get("$beta"), is(true));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("beta").get("$language"), is(MonacoLanguages.PYTHON.toString()));
    }

    @SuppressWarnings("unchecked")
    @Test
    void requiredAreRemovedIfThereIsADefault() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, RequiredWithDefault.class);
        assertThat(generate, is(not(nullValue())));
        assertThat((List<String>) generate.get("required"), not(containsInAnyOrder("requiredWithDefault", "anotherRequiredWithDefault")));
        assertThat((List<String>) generate.get("required"), containsInAnyOrder("requiredWithNoDefault"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldNotRequireSubtypedFieldWhenBuilderDefaultExists() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, RequiredSubtypedWithDefault.class);

        assertThat((List<String>) generate.get("required"), not(hasItem("taskRunner")));
        assertThat((List<String>) generate.get("required"), hasItem("taskRunnerWithNoDefault"));

        Map<String, Object> inputs = new AbstractClassDocumentation<Task>(jsonSchemaGenerator, RequiredSubtypedWithDefault.class, Task.class) {}.getInputs();
        assertThat(((Map<String, Object>) inputs.get("taskRunner")).get("$required"), is(false));
        assertThat(((Map<String, Object>) inputs.get("taskRunnerWithNoDefault")).get("$required"), is(true));
    }

    @SuppressWarnings("unchecked")
    @Test
    void testDocumentation() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, TaskWithDynamicDocumentedFields.class);
        assertThat(generate, is(not(nullValue())));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("stringProperty").get("title"), is("stringProperty title"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("stringProperty").get("description"), is("stringProperty description"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("stringProperty").get("$deprecated"), is(true));

        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("integerProperty").get("title"), is("integerProperty title"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("integerProperty").get("description"), is("integerProperty description"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("integerProperty").get("$deprecated"), is(true));

        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("stringPropertyWithDefault").get("title"), is("stringPropertyWithDefault title"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("stringPropertyWithDefault").get("description"), is("stringPropertyWithDefault description"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("stringPropertyWithDefault").get("$deprecated"), is(true));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("stringPropertyWithDefault").get("default"), is("my string"));

        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("integerPropertyWithDefault").get("title"), is("integerPropertyWithDefault title"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("integerPropertyWithDefault").get("description"), is("integerPropertyWithDefault description"));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("integerPropertyWithDefault").get("$deprecated"), is(true));
        assertThat(((Map<String, Map<String, Object>>) generate.get("properties")).get("integerPropertyWithDefault").get("default"), is("10000"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldDisplayReverseSeparatorDefaultAsEscapedNewline() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, Reverse.class);

        assertThat(properties(generate).get("separator").get("default"), is("\\n"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void dashboard() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            Map<String, Object> generate = jsonSchemaGenerator.schemas(Dashboard.class);

            var definitions = (Map<String, Map<String, Object>>) generate.get("definitions");

            String executionTimeSeriesColumnDescriptorExecutionFieldsKey = "io.kestra.plugin.core.dashboard.data.Executions_io.kestra.plugin.core.dashboard.chart.timeseries.TimeSeriesColumnDescriptor_io.kestra.plugin.core.dashboard.data.IExecutions-Fields__";
            assertThat(
                ((List<Map<String, Object>>) properties(
                    definitions.get(
                        "io.kestra.plugin.core.dashboard.chart.TimeSeries_io.kestra.plugin.core.dashboard.data.IExecutions-Fields.io.kestra.plugin.core.dashboard.data.Executions_io.kestra.plugin.core.dashboard.chart.timeseries.TimeSeriesColumnDescriptor_io.kestra.plugin.core.dashboard.data.IExecutions-Fields___"
                    )
                )
                    .get("data")
                    .get("allOf")).getFirst().get("$ref"),
                Matchers.is("#/definitions/" + executionTimeSeriesColumnDescriptorExecutionFieldsKey)
            );

            String timeseriesColumnDescriptorExecutionFields = "io.kestra.plugin.core.dashboard.chart.timeseries.TimeSeriesColumnDescriptor_io.kestra.plugin.core.dashboard.data.IExecutions-Fields_";
            assertThat(
                ((Map<String, String>) properties(
                    definitions.get(
                        "io.kestra.plugin.core.dashboard.data.Executions_io.kestra.plugin.core.dashboard.chart.timeseries.TimeSeriesColumnDescriptor_io.kestra.plugin.core.dashboard.data.IExecutions-Fields__"
                    )
                )
                    .get("columns")
                    .get("additionalProperties")).get("$ref"),
                Matchers.is("#/definitions/" + timeseriesColumnDescriptorExecutionFields)
            );

            Map<String, Map<String, Object>> executionTimeseriesProps = properties(definitions.get(timeseriesColumnDescriptorExecutionFields));

            // We verify that it holds TimeSeries-specific props
            assertThat(
                ((List<String>) (executionTimeseriesProps.get("graphStyle")).get("enum")).toArray(),
                Matchers.arrayContainingInAnyOrder(Arrays.stream(GraphStyle.values()).map(Object::toString).toArray())
            );

            // We verify that it holds Executions-specific props
            assertThat(
                ((List<String>) executionTimeseriesProps.get("field").get("enum")).toArray(),
                Matchers.arrayContainingInAnyOrder(Arrays.stream(Executions.Fields.values()).map(Object::toString).toArray())
            );
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldDocumentEveryPropertyOfADashboardAndItsCorePlugins() {
        RegisteredPlugin core = pluginRegistry.plugins().stream()
            .filter(plugin -> plugin.getCharts().stream().anyMatch(cls -> cls.getName().startsWith("io.kestra.plugin.core.dashboard")))
            .findFirst()
            .orElseThrow();

        List<Class<?>> dashboardPlugins = new ArrayList<>();
        dashboardPlugins.addAll(core.getCharts());
        dashboardPlugins.addAll(core.getDataFilters());
        dashboardPlugins.addAll(core.getDataFiltersKPI());

        Map<String, Map<String, Object>> schemas = new HashMap<>();
        schemas.put(Dashboard.class.getName(), jsonSchemaGenerator.properties(null, Dashboard.class));
        for (Class<?> cls : dashboardPlugins) {
            schemas.put(cls.getName(), jsonSchemaGenerator.properties(core.baseClass(cls.getName()), cls));
        }

        List<String> undocumented = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> schema : schemas.entrySet()) {
            Map<String, Map<String, Object>> owners = new HashMap<>((Map<String, Map<String, Object>>) schema.getValue().getOrDefault("$defs", Map.of()));
            owners.put(schema.getKey(), schema.getValue());
            for (Map.Entry<String, Map<String, Object>> owner : owners.entrySet()) {
                var properties = (Map<String, Map<String, Object>>) owner.getValue().getOrDefault("properties", Map.of());
                for (Map.Entry<String, Map<String, Object>> property : properties.entrySet()) {
                    if (!property.getValue().containsKey("title") && !property.getValue().containsKey("description")) {
                        undocumented.add(owner.getKey() + "." + property.getKey());
                    }
                }
            }
        }

        assertThat(undocumented.stream().distinct().sorted().toList(), is(empty()));
    }

    @SuppressWarnings("unchecked")
    @Test
    void subtypesTypePropertyAsConst() {
        List<RegisteredPlugin> scan = pluginRegistry.externalPlugins();
        Class<? extends Task> cls = scan.getFirst().getTasks().getFirst();

        // Assert that properties that are part of type resolution are set as const from their default value
        Map<String, Object> generate = jsonSchemaGenerator.properties(null, cls);
        assertThat(
            ((Map<String, Map<String, Object>>) ((Map<String, Map<String, Object>>) generate.get("$defs"))
                .get("io.kestra.core.models.tasks.retrys.Constant")
                .get("properties"))
                .get("type")
                .get("const"),
            is(new Constant().getType())
        );
    }

    @SuppressWarnings("unchecked")
    @Test
    void pluginSchemaShouldNotResolveTaskAndTriggerSubtypes() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(null, TaskWithSubTaskAndSubTrigger.class);
        var definitions = (Map<String, Map<String, Object>>) generate.get("$defs");
        // the assets declaration of the task base counts the custom asset, the free-form branch of assets.outputs, and the trigger base has its own
        assertThat(definitions.size(), is(14));
    }

    private static Map<String, Object> definitionOf(Map<String, Map<String, Object>> definitions, Class<?> cls) {
        return definitions.entrySet().stream()
            .filter(entry -> entry.getKey().startsWith(cls.getName()))
            .map(Map.Entry::getValue)
            .findFirst()
            .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> properties(Map<String, Object> generate) {
        return (Map<String, Map<String, Object>>) generate.get("properties");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object object) {
        return (Map<String, Object>) object;
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    public static class TaskWithEnum extends ParentClass implements RunnableTask<VoidOutput> {

        @PluginProperty
        @Schema(title = "Title from the attribute")
        private TestEnum testEnum;

        @PluginProperty
        @Schema(title = "Title from the attribute", description = "Description from the attribute")
        private TestClass testClass;

        @PluginProperty(internalStorageURI = true)
        @Schema(title = "Title from the attribute", description = "Description from the attribute")
        private String uri;

        @PluginProperty
        @Schema(
            title = "Title from the attribute",
            oneOf = { String.class, Example[].class, Example.class }
        )
        private Object testObject;

        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            return null;
        }

        @Schema(title = "Title from the enum")
        private enum TestEnum {
            VALUE1,
            VALUE2,
            VALUE3
        }

        @Schema(title = "Test class")
        @Builder
        private static class TestClass {
            @Schema(title = "Test property")
            public String testProperty;
        }
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    public static class TaskWithSubTaskAndSubTrigger extends Task implements RunnableTask<VoidOutput> {

        @PluginProperty
        @Schema(title = "Subtask")
        private Task subTask;

        @PluginProperty
        @Schema(title = "Subtrigger")
        private AbstractTrigger subTrigger;

        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            return null;
        }
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    private static abstract class ParentClass extends Task {
        @Builder.Default
        private Property<String> stringWithDefault = Property.ofValue("default");
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    @Plugin(
        beta = true
    )
    public static class BetaTask extends Task {
        @PluginProperty(beta = true, language = MonacoLanguages.PYTHON)
        private String beta;
    }

    public static class TestLogExporter extends LogExporter<VoidOutput> {

        @Override
        public VoidOutput sendLogs(RunContext runContext, Flux<LogRecord> logRecord) throws Exception {
            return null;
        }
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    @Plugin
    public static class RequiredWithDefault extends Task {
        @PluginProperty
        @NotNull
        @Builder.Default
        private Property<TaskWithEnum.TestClass> requiredWithDefault = Property.ofValue(TaskWithEnum.TestClass.builder().testProperty("test").build());

        @PluginProperty
        @NotNull
        @Builder.Default
        private Property<TaskWithEnum.TestClass> anotherRequiredWithDefault = Property.ofValue(TaskWithEnum.TestClass.builder().testProperty("test2").build());

        @PluginProperty
        @NotNull
        private Property<TaskWithEnum.TestClass> requiredWithNoDefault;
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    public static class RequiredSubtypedWithDefault extends Task {
        @PluginProperty
        @NotNull
        @Builder.Default
        private TaskRunner<?> taskRunner = io.kestra.plugin.core.runner.Process.instance();

        @PluginProperty
        @NotNull
        private TaskRunner<?> taskRunnerWithNoDefault;
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    public static class TaskWithDynamicDocumentedFields extends Task implements RunnableTask<VoidOutput> {

        @Deprecated(since = "deprecation_version_1", forRemoval = true)
        @Schema(
            title = "integerPropertyWithDefault title",
            description = "integerPropertyWithDefault description"
        )
        @Builder.Default
        protected Property<Integer> integerPropertyWithDefault = Property.ofValue(10000);

        @Deprecated(since = "deprecation_version_1", forRemoval = true)
        @Schema(
            title = "stringPropertyWithDefault title",
            description = "stringPropertyWithDefault description"
        )
        @Builder.Default
        protected Property<String> stringPropertyWithDefault = Property.ofValue("my string");

        @Deprecated(since = "deprecation_version_1", forRemoval = true)
        @Schema(
            title = "stringProperty title",
            description = "stringProperty description"
        )
        protected Property<String> stringProperty;

        @Deprecated(since = "deprecation_version_1", forRemoval = true)
        @Schema(
            title = "integerProperty title",
            description = "integerProperty description"
        )
        protected Property<Integer> integerProperty;

        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            return null;
        }
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    @Plugin
    public static class TaskWithOptionalField extends Task implements RunnableTask<VoidOutput> {
        @PluginProperty
        @Schema(title = "An optional string field")
        private Optional<String> optionalString;

        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void optionalFieldShouldNotContainNullType() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, TaskWithOptionalField.class);
            Map<String, Map<String, Object>> props = (Map<String, Map<String, Object>>) generate.get("properties");

            // Optional<String> should be unwrapped to String, not anyOf with null
            Map<String, Object> optionalStringProp = props.get("optionalString");
            assertThat(optionalStringProp.get("type"), is("string"));
            assertThat(optionalStringProp.containsKey("anyOf"), is(false));
        });
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    @Plugin
    public static class TaskWithGroupedBooleanProperty extends Task implements RunnableTask<VoidOutput> {
        @PluginProperty(group = "reliability")
        @Builder.Default
        private Property<Boolean> failOnMissing = Property.ofValue(false);

        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void propertyBooleanWithGroupShouldHaveGroupAtTopLevel() throws URISyntaxException {
        Helpers.runApplicationContext((applicationContext) ->
        {
            JsonSchemaGenerator jsonSchemaGenerator = applicationContext.getBean(JsonSchemaGenerator.class);

            // Check via properties() - the path TaskObject uses for single-task schema
            Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, TaskWithGroupedBooleanProperty.class);
            Map<String, Map<String, Object>> props = (Map<String, Map<String, Object>>) generate.get("properties");
            Map<String, Object> prop = props.get("failOnMissing");

            // Check via schemas() - the path the flow schema uses (full definitions)
            Map<String, Object> fullSchema = jsonSchemaGenerator.schemas(TaskWithGroupedBooleanProperty.class);
            var defs = (Map<String, Map<String, Object>>) fullSchema.get("definitions");
            var taskDef = defs.entrySet().stream()
                .filter(e -> e.getKey().contains("TaskWithGroupedBooleanProperty"))
                .findFirst().orElseThrow().getValue();
            var defProps = (Map<String, Map<String, Object>>) taskDef.get("properties");

            // $group must be at top level so the no-code editor can pick it up
            assertThat(
                "properties() path: $group must be at top level for Property<Boolean>",
                prop.get("$group"), is("reliability")
            );

            // Check schemas() path — what does the definition actually look like?
            Map<String, Object> taskDefFailOnMissing = null;
            if (defProps != null) {
                taskDefFailOnMissing = defProps.get("failOnMissing");
            } else if (taskDef.get("allOf") != null) {
                var allOfList = (java.util.List<?>) taskDef.get("allOf");
                for (var allOfItem : allOfList) {
                    var allOfProps = (Map<String, Object>) ((Map<?, ?>) allOfItem).get("properties");
                    if (allOfProps != null && allOfProps.containsKey("failOnMissing")) {
                        taskDefFailOnMissing = (Map<String, Object>) allOfProps.get("failOnMissing");
                        break;
                    }
                }
            }
            assertThat("schemas() path: failOnMissing definition must be found", taskDefFailOnMissing, is(notNullValue()));

            // $group must be at top level in the full schemas() path too
            assertThat(
                "schemas() path: $group must be at top level for Property<Boolean>",
                taskDefFailOnMissing.get("$group"), is("reliability")
            );
        });
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    @Plugin
    public static class TaskWithTicketingFields extends Task implements RunnableTask<TaskWithTicketingFields.Output> {
        @TicketingField(role = TicketingField.Role.CASE_TITLE)
        private Property<String> subject;

        @TicketingField(defaultValue = "incident")
        private String table;

        @TicketingField(defaultValue = "3")
        private Property<Integer> priority;

        @TicketingField(role = TicketingField.Role.CASE_SEVERITY, valueMap = {@TicketingField.Mapping(from = "CRITICAL", to = "urgent"), @TicketingField.Mapping(from = "HIGH", to = "high")})
        private Property<String> urgency;

        @TicketingField(role = TicketingField.Role.CASE_SEVERITY, valueMap = {@TicketingField.Mapping(from = "CRITICAL", to = "1"), @TicketingField.Mapping(from = "HIGH", to = "2")})
        private Property<Integer> level;

        private String untouched;

        @Override
        public Output run(RunContext runContext) throws Exception {
            return null;
        }

        @Builder
        @Getter
        public static class Output implements io.kestra.core.models.tasks.Output {
            @TicketingField(role = TicketingField.Role.TICKET_KEY)
            private final Integer number;

            @TicketingField(role = TicketingField.Role.TICKET_URL)
            private final URL link;
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldExposeTicketingHintsWhenPropertyIsAnnotated() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, TaskWithTicketingFields.class);
        Map<String, Map<String, Object>> props = (Map<String, Map<String, Object>>) generate.get("properties");

        assertThat(props.get("subject").get("$ticketingRole"), is("CASE_TITLE"));
        assertThat(props.get("subject").containsKey("$ticketingDefault"), is(false));
        assertThat(props.get("table").get("$ticketingDefault"), is("incident"));
        assertThat(props.get("table").containsKey("$ticketingRole"), is(false));
        assertThat(props.get("untouched").keySet().stream().filter(k -> k.startsWith("$ticketing")).toList(), is(List.of()));
        assertThat(props.get("priority").get("$ticketingDefault"), is("3"));
        assertThat(props.get("urgency").get("$ticketingRole"), is("CASE_SEVERITY"));
        assertThat(props.get("urgency").get("$ticketingValueMap"), is(Map.of("CRITICAL", "urgent", "HIGH", "high")));
        assertThat(props.get("level").get("$ticketingRole"), is("CASE_SEVERITY"));
        assertThat(props.get("level").get("$ticketingValueMap"), is(Map.of("CRITICAL", "1", "HIGH", "2")));
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldExposeTicketingRoleWhenOutputIsAnnotated() {
        Map<String, Object> generate = jsonSchemaGenerator.outputs(Task.class, TaskWithTicketingFields.class);
        Map<String, Map<String, Object>> props = (Map<String, Map<String, Object>>) generate.get("properties");

        assertThat(props.get("number").get("$ticketingRole"), is("TICKET_KEY"));
        assertThat(props.get("link").get("$ticketingRole"), is("TICKET_URL"));
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    @Plugin
    public static class TaskWithMapProperties extends Task implements RunnableTask<VoidOutput> {
        private Map<String, Integer> plainMap;

        @PluginProperty(dynamic = true)
        private Map<String, Integer> dynamicMap;

        @PluginProperty
        private Map<String, List<String>> listMap;

        private Property<Map<String, String>> propertyMap;

        private Map<String, URI> uriMap;

        @SuppressWarnings("removal")
        @PluginProperty(additionalProperties = Double.class)
        private Object legacyOverride;

        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldInferMapValueTypeWhenPluginPropertyOmitsAdditionalProperties() {
        Map<String, Object> generate = jsonSchemaGenerator.properties(Task.class, TaskWithMapProperties.class);
        Map<String, Map<String, Object>> props = (Map<String, Map<String, Object>>) generate.get("properties");

        assertThat(((Map<String, Object>) props.get("plainMap").get("additionalProperties")).get("type"), is("integer"));
        assertThat(((Map<String, Object>) props.get("dynamicMap").get("additionalProperties")).get("type"), is("integer"));
        assertThat(props.get("dynamicMap").get("$dynamic"), is(true));

        Map<String, Object> listMapAdditional = (Map<String, Object>) props.get("listMap").get("additionalProperties");
        assertThat(listMapAdditional.get("type"), is("array"));
        assertThat(((Map<String, Object>) listMapAdditional.get("items")).get("type"), is("string"));

        assertThat(((Map<String, Object>) props.get("propertyMap").get("additionalProperties")).get("type"), is("string"));
        assertThat(props.get("propertyMap").get("$dynamic"), is(true));

        Map<String, Object> uriMapAdditional = (Map<String, Object>) props.get("uriMap").get("additionalProperties");
        assertThat(uriMapAdditional.get("type"), is("string"));
        assertThat(uriMapAdditional.get("format"), is("uri"));

        assertThat(((Map<String, Object>) props.get("legacyOverride").get("additionalProperties")).get("type"), is("number"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldKeepInferredAndSchemaAdditionalPropertiesOnCorePlugins() {
        var labels = properties(jsonSchemaGenerator.properties(Task.class, io.kestra.plugin.core.execution.Labels.class)).get("labels");
        assertThat(((Map<String, Object>) labels.get("additionalProperties")).get("type"), is("string"));
        assertThat(labels.get("$dynamic"), is(true));

        var switchCases = properties(jsonSchemaGenerator.properties(Task.class, io.kestra.plugin.core.flow.Switch.class)).get("cases");
        var switchAdditional = (Map<String, Object>) switchCases.get("additionalProperties");
        assertThat(switchAdditional.get("type"), is("array"));
        assertThat(((Map<String, Object>) switchAdditional.get("items")).get("$ref"), is("#/$defs/io.kestra.core.models.tasks.Task"));
        assertThat(switchCases.get("$dynamic"), is(false));

        var webhookHeaders = properties(jsonSchemaGenerator.properties(AbstractTrigger.class, io.kestra.plugin.core.trigger.Webhook.class)).get("responseHeaders");
        assertThat(((Map<String, Object>) webhookHeaders.get("additionalProperties")).get("type"), is("string"));
        assertThat(webhookHeaders.get("$dynamic"), is(true));

        var requestHeaders = properties(jsonSchemaGenerator.outputs(Task.class, io.kestra.plugin.core.http.Request.class)).get("headers");
        var requestHeadersAdditional = (Map<String, Object>) requestHeaders.get("additionalProperties");
        assertThat(requestHeadersAdditional.get("type"), is("array"));
        assertThat(((Map<String, Object>) requestHeadersAdditional.get("items")).get("type"), is("string"));
    }
}
