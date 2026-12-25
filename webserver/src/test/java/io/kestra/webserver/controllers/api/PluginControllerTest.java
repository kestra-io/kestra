package io.kestra.webserver.controllers.api;

import java.net.URI;
import java.net.URL;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.jar.Manifest;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.kestra.core.Helpers;
import io.kestra.core.docs.DocumentationWithSchema;
import io.kestra.core.docs.InputType;
import io.kestra.core.docs.Plugin;
import io.kestra.core.docs.PluginIcon;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.annotations.PluginSubGroup;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.TicketingTaskInterface;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.ui.PluginDistribution;
import io.kestra.core.models.ui.PluginUiManifest;
import io.kestra.core.models.ui.PluginUiModuleWithGroup;
import io.kestra.core.models.ui.TaskWithVersion;
import io.kestra.core.plugins.ExternalPlugin;
import io.kestra.core.plugins.RegisteredPlugin;
import io.kestra.core.utils.ListUtils;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.log.Log;
import io.kestra.plugin.core.trigger.Schedule;
import io.kestra.plugin.core.trigger.Webhook;
import io.kestra.webserver.controllers.api.PluginController.ApiTicketingSystem;
import io.kestra.webserver.controllers.api.PluginController.ApiTriggerPlugin;
import io.kestra.webserver.filter.TestAuthFilter;
import io.kestra.webserver.responses.PagedResults;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class PluginControllerTest {

    @Inject
    @Client("/")
    ReactorHttpClient client;

    public static final String PATH = "/api/v1/plugins";

    @BeforeAll
    public static void beforeAll() {
        Helpers.loadExternalPluginsFromClasspath();
    }

    @Test
    void plugins() {
        PagedResults<Plugin> page = client.toBlocking().retrieve(
            HttpRequest.GET(PATH),
            Argument.of(PagedResults.class, Plugin.class)
        );
        List<Plugin> list = page.getResults();

        assertThat(list.size()).isEqualTo(3);

        Plugin template = list.stream()
            .filter(plugin -> plugin.getTitle().equals("plugin-template-test"))
            .findFirst()
            .orElseThrow();

        assertThat(template.getTitle()).isEqualTo("plugin-template-test");
        assertThat(template.getGroup()).isEqualTo("io.kestra.plugin.templates");
        assertThat(template.getDescription()).isEqualTo("Plugin template for Kestra");

        assertThat(template.getTasks().size()).isEqualTo(1);
        assertThat(template.getTasks().getFirst().cls()).isEqualTo("io.kestra.plugin.templates.ExampleTask");

        assertThat(template.getGuides().size()).isEqualTo(2);
        assertThat(template.getGuides().getFirst()).isEqualTo("authentication");

        Plugin core = list.stream()
            .filter(plugin -> plugin.getTitle().equals("core"))
            .findFirst()
            .orElseThrow();

        assertThat(core.getCategories()).containsExactlyInAnyOrder(PluginSubGroup.PluginCategory.CORE);

        // classLoader can lead to duplicate plugins for the core, just verify that the response is still the same
        PagedResults<Plugin> page2 = client.toBlocking().retrieve(
            HttpRequest.GET(PATH),
            Argument.of(PagedResults.class, Plugin.class)
        );
        list = page2.getResults();

        assertThat(list.size()).isEqualTo(3);
    }

    @Test
    void assetsAreListedSoTheUiNeedsNoHardcodedTypeList() {
        PagedResults<Plugin> page = client.toBlocking().retrieve(
            HttpRequest.GET(PATH),
            Argument.of(PagedResults.class, Plugin.class)
        );

        List<String> assets = page.getResults().stream()
            .flatMap(plugin -> ListUtils.emptyOnNull(plugin.getAssets()).stream())
            .map(Plugin.PluginElementMetadata::cls)
            .toList();

        // External is inferred and Custom is the fallback an unknown type deserializes into, so neither is a type to offer.
        assertThat(assets).doesNotContain("io.kestra.core.models.assets.External", "io.kestra.core.models.assets.Custom");
    }

    @Test
    void icons() {
        Map<String, PluginIcon> list = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons"),
            Argument.mapOf(String.class, PluginIcon.class)
        );

        PluginIcon log = list.get(Log.class.getName());
        assertThat(log).isNotNull();
        assertThat(log.getHash()).isNotBlank();
        // test an alias
        PluginIcon alias = list.get("io.kestra.core.runners.test.task.Alias");
        assertThat(alias).isNotNull();
        assertThat(alias.getHash()).isNotBlank();
    }

    @Test
    void shouldNotInlineIconBytesInIconsIndex() {
        Map<String, PluginIcon> list = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons"),
            Argument.mapOf(String.class, PluginIcon.class)
        );

        assertThat(list).isNotEmpty();
        assertThat(list.values()).allSatisfy(icon -> assertThat(icon.getIcon()).isNull());
    }

    @Test
    void shouldAnswerGroupsRatherThanClassesForGroupIcons() {
        // Ask for the class index first: both indexes are keyed by no argument, so before they were split apart
        // this call is what filled the shared cache key that the group index then answered from. Without it the
        // assertions below would pass against the unsplit code whenever this test happened to run first.
        client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons"),
            Argument.mapOf(String.class, PluginIcon.class)
        );

        Map<String, PluginIcon> groups = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons/groups"),
            Argument.mapOf(String.class, PluginIcon.class)
        );

        assertThat(groups).isNotEmpty();
        assertThat(groups).doesNotContainKey(Log.class.getName());
        assertThat(groups.values()).allSatisfy(icon -> assertThat(icon.getIcon()).isNull());
    }

    @Test
    void iconByClass() {
        PluginController.PluginIconResponse response = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons/" + Log.class.getName()),
            PluginController.PluginIconResponse.class
        );

        assertThat(response.icon()).isNotNull();
        assertThat(response.icon().getIcon()).isNotNull();
        assertThat(response.icon().getName()).isEqualTo(Log.class.getSimpleName());
        assertThat(response.icon().getMonochrome()).isFalse();
        assertThat(response.icon().getHash()).isNotBlank();
    }

    @Test
    void iconHashIsStableAndContentAddressed() {
        PluginController.PluginIconResponse first = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons/" + Log.class.getName()),
            PluginController.PluginIconResponse.class
        );
        PluginController.PluginIconResponse second = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons/" + Log.class.getName()),
            PluginController.PluginIconResponse.class
        );
        PluginController.PluginIconResponse other = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons/" + Return.class.getName()),
            PluginController.PluginIconResponse.class
        );

        assertThat(first.icon().getHash()).isEqualTo(second.icon().getHash());
        assertThat(first.icon().getHash()).isNotEqualTo(other.icon().getHash());
    }

    @Test
    void iconSvg() {
        PluginController.PluginIconResponse jsonResponse = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons/" + Log.class.getName()),
            PluginController.PluginIconResponse.class
        );

        HttpResponse<byte[]> response = client.toBlocking().exchange(
            HttpRequest.GET(PATH + "/icons/" + Log.class.getName() + "/icon.svg"),
            byte[].class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getContentType().orElseThrow().toString()).isEqualTo("image/svg+xml");
        assertThat(response.body()).isEqualTo(Base64.getDecoder().decode(jsonResponse.icon().getIcon()));
        assertThat(response.getHeaders().get(HttpHeaders.CACHE_CONTROL)).contains("immutable");
    }

    @Test
    void iconSvgNotFound() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.GET(PATH + "/icons/io.kestra.plugin.unknown.Task/icon.svg"),
                byte[].class
            )
        );

        assertThat(exception.code()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void iconByClassNotFound() {
        // must answer 200 with a null icon, not 404: the frontend's shared HTTP client treats
        // any 404 as a global error and would otherwise take over the whole page for what's just
        // a normal "this class has no icon" outcome.
        HttpResponse<PluginController.PluginIconResponse> response = client.toBlocking().exchange(
            HttpRequest.GET(PATH + "/icons/io.kestra.plugin.unknown.Task"),
            PluginController.PluginIconResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.body().icon()).isNull();
    }

    @Test
    void iconByClassFallsBackToPluginDefault() {
        // A registered class that ships no class- or package-specific icon still resolves one:
        // it inherits its plugin's default (plugin-icon.svg), so hasIcon is truthful and matches
        // what the icon.svg endpoint actually serves.
        PluginController.PluginIconResponse response = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/icons/io.kestra.core.plugins.test.SuperclassTask"),
            PluginController.PluginIconResponse.class
        );

        assertThat(response.icon()).isNotNull();
        assertThat(response.icon().getIcon()).isNotNull();
        assertThat(response.icon().getName()).isEqualTo("SuperclassTask");
    }

    @SuppressWarnings("unchecked")
    @Test
    void returnTask() {
        DocumentationWithSchema doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/" + Return.class.getName()),
            DocumentationWithSchema.class
        );

        assertThat(doc.getMarkdown()).contains("io.kestra.plugin.core.debug.Return");
        assertThat(doc.getMarkdown()).contains("Return a value for debugging purposes.");
        assertThat(doc.getMarkdown()).contains("The templated string to render");
        assertThat(doc.getMarkdown()).contains("The generated string");
        assertThat(((Map<String, Object>) doc.getSchema().getProperties().get("properties")).size()).isEqualTo(2);
        assertThat(((Map<String, Object>) doc.getSchema().getOutputs().get("properties")).size()).isEqualTo(1);
    }

    @SuppressWarnings("unchecked")
    @Test
    void docs() {
        DocumentationWithSchema doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/io.kestra.plugin.templates.ExampleTask"),
            DocumentationWithSchema.class
        );

        assertThat(doc.getMarkdown()).contains("io.kestra.plugin.templates.ExampleTask");
        assertThat(((Map<String, Object>) doc.getSchema().getProperties().get("properties")).size()).isEqualTo(6);
        assertThat(((Map<String, Object>) doc.getSchema().getOutputs().get("properties")).size()).isEqualTo(1);
    }

    @Test
    void docWithAlert() {
        DocumentationWithSchema doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/io.kestra.core.plugins.test.DeprecatedTask"),
            DocumentationWithSchema.class
        );

        assertThat(doc.getMarkdown()).contains("io.kestra.core.plugins.test.DeprecatedTask");
        // alert blocks must use three-colon remark-directive container syntax, not two-colon Nuxt syntax
        assertThat(doc.getMarkdown()).contains(":::alert{type=\"warning\"}");
        assertThat(doc.getMarkdown()).doesNotContain("::: warning");
    }

    @SuppressWarnings("unchecked")
    @Test
    void schemaDescriptionAlertConversion() {
        // Flow has ::alert{type="info"} in states.description and ::alert{type="warning"} in inputs.description
        DocumentationWithSchema doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/io.kestra.plugin.core.trigger.Flow"),
            DocumentationWithSchema.class
        );

        Map<String, Object> properties = (Map<String, Object>) doc.getSchema().getProperties().get("properties");

        String statesDescription = (String) ((Map<String, Object>) properties.get("states")).get("description");
        assertThat(statesDescription).contains(":::alert{type=\"info\"}");
        // ^::alert matches the bare two-colon form; :::alert starts with ::: so ^::alert does NOT match it
        assertThat(statesDescription).doesNotContainPattern("(?m)^::alert\\{type=\"info\"\\}$");
        assertThat(statesDescription).contains(":::");
        assertThat(statesDescription).doesNotContain("::: info");

        String inputsDescription = (String) ((Map<String, Object>) properties.get("inputs")).get("description");
        assertThat(inputsDescription).contains(":::alert{type=\"warning\"}");
        assertThat(inputsDescription).doesNotContainPattern("(?m)^::alert\\{type=\"warning\"\\}$");
    }

    @SuppressWarnings("unchecked")
    @Test
    void taskWithBase() {
        DocumentationWithSchema doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/io.kestra.plugin.templates.ExampleTask?all=true"),
            DocumentationWithSchema.class
        );

        Map<String, Map<String, Object>> properties = (Map<String, Map<String, Object>>) doc.getSchema().getProperties().get("properties");

        assertThat(doc.getMarkdown()).contains("io.kestra.plugin.templates.ExampleTask");
        assertThat(properties.size()).isEqualTo(20);
        assertThat(properties.get("id").size()).isEqualTo(5);
        assertThat(((Map<String, Object>) doc.getSchema().getOutputs().get("properties")).size()).isEqualTo(1);
    }

    @Test
    void flowSchema() {
        Map<String, Object> doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/schemas/flow"),
            Argument.mapOf(String.class, Object.class)
        );

        assertThat(doc.get("$ref")).isEqualTo("#/definitions/io.kestra.core.models.flows.Flow");
    }

    @Test
    void flowSchemaIsRevalidatedWithEtag() {
        // The flow schema depends on the installed plugin set, which can change while the server runs, so it
        // must be revalidated on every use (ETag) instead of being cached blindly for an hour — otherwise the
        // editor keeps completing/validating against a stale schema after a plugin is added or removed (#12102).
        HttpResponse<Map<String, Object>> response = client.toBlocking().exchange(
            HttpRequest.GET(PATH + "/schemas/flow"),
            Argument.mapOf(String.class, Object.class)
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getHeaders().get(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-cache");
        String etag = response.getHeaders().get(HttpHeaders.ETAG);
        assertThat(etag).isNotBlank();

        // A conditional request carrying the current ETag is answered 304 Not Modified (no re-download).
        HttpResponse<?> conditional;
        try {
            conditional = client.toBlocking().exchange(
                HttpRequest.GET(PATH + "/schemas/flow").header(HttpHeaders.IF_NONE_MATCH, etag)
            );
        } catch (HttpClientResponseException e) {
            conditional = e.getResponse();
        }
        assertThat(conditional.getStatus().getCode()).isEqualTo(HttpStatus.NOT_MODIFIED.getCode());
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldCompleteAStubOfTheFlowSchemaWithTheDefinitionsOfItsType() {
        // Given
        Map<String, Object> flow = client.toBlocking().retrieve(HttpRequest.GET(PATH + "/schemas/flow?stubs=true"), Argument.mapOf(String.class, Object.class));
        assertThat((Map<String, Object>) ((Map<String, Object>) flow.get("definitions")).get(Log.class.getName())).containsEntry("$stub", true);

        // When
        HttpResponse<Map<String, Object>> response = client.toBlocking()
            .exchange(HttpRequest.GET(PATH + "/schemas/definitions/" + Log.class.getName()), Argument.mapOf(String.class, Object.class));

        // Then
        assertThat((Map<String, Object>) response.body().get(Log.class.getName())).containsKey("properties").doesNotContainKey("$stub");
        HttpStatus revalidated;
        try {
            revalidated = client.toBlocking().exchange(
                HttpRequest.GET(PATH + "/schemas/definitions/" + Log.class.getName()).header(HttpHeaders.IF_NONE_MATCH, response.header(HttpHeaders.ETAG))
            ).getStatus();
        } catch (HttpClientResponseException e) {
            revalidated = e.getStatus();
        }
        assertThat(revalidated.getCode()).isEqualTo(HttpStatus.NOT_MODIFIED.getCode());
    }

    @Test
    void shouldResolveAnAliasToItsDefinitions() {
        Map<String, Object> definitions = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/schemas/definitions/io.kestra.plugin.core.flow.WaitFor"),
            Argument.mapOf(String.class, Object.class)
        );

        assertThat(definitions).containsKey("io.kestra.plugin.core.flow.LoopUntil");
    }

    @Test
    void shouldReturnNotFoundForDefinitionsOfAnUnknownType() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.GET(PATH + "/schemas/definitions/io.kestra.plugin.Unknown"))
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void shouldRequireAuthenticationForDefinitionsAsForSchemas() {
        TestAuthFilter.ENABLED = false;
        try {
            for (String path : List.of("/schemas/flow", "/schemas/definitions/" + Log.class.getName())) {
                HttpClientResponseException exception = assertThrows(
                    HttpClientResponseException.class,
                    () -> client.toBlocking().exchange(HttpRequest.GET(PATH + path))
                );

                assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
            }
        } finally {
            TestAuthFilter.ENABLED = true;
        }
    }

    @Test
    void flowProperties() {
        Map<String, Object> doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/properties/flow"),
            Argument.mapOf(String.class, Object.class)
        );

        assertThat((Map<String, Object>) doc.get("properties"))
            .as("flow schema exposes every property an author writes, but none of the server-owned ones")
            .hasSize(20)
            .doesNotContainKeys("revision", "updated", "deleted", "draft");
        assertThat((List<String>) doc.get("required")).hasSize(3);
    }

    @Test
    void task() {
        Map<String, Object> doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/schemas/task"),
            Argument.mapOf(String.class, Object.class)
        );

        assertThat(doc.get("$ref")).isEqualTo("#/definitions/io.kestra.core.models.tasks.Task");
    }

    @Test
    void catalogMergedSchemaRevalidatesViaEtagLikeTheLocalOnlySchema() {
        HttpResponse<Map> local = client.toBlocking().exchange(HttpRequest.GET(PATH + "/schemas/task"), Map.class);
        HttpResponse<Map> merged = client.toBlocking().exchange(HttpRequest.GET(PATH + "/schemas/task?includeCatalog=true"), Map.class);

        // Both variants revalidate on every use via ETag (no-cache, see #12102); the merged tag also
        // covers the bundle fingerprint so it changes when a different bundle is loaded.
        assertThat(local.header("Cache-Control")).isEqualTo("no-cache");
        assertThat(merged.header("Cache-Control")).isEqualTo("no-cache");
        assertThat(merged.header("ETag")).isNotNull();
        assertThat(merged.header("ETag")).isNotEqualTo(local.header("ETag"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldHoistTaskSubtypeListsWithOrWithoutTheCatalog() {
        Map<String, Object> local = client.toBlocking().retrieve(HttpRequest.GET(PATH + "/schemas/flow"), Argument.mapOf(String.class, Object.class));
        Map<String, Object> merged = client.toBlocking().retrieve(HttpRequest.GET(PATH + "/schemas/flow?includeCatalog=true"), Argument.mapOf(String.class, Object.class));

        assertThat(flowTasksItems(local)).containsOnlyKeys("$ref");
        assertThat((String) flowTasksItems(local).get("$ref")).startsWith("#/definitions/shared-subtypes");
        assertThat(flowTasksItems(merged)).isEqualTo(flowTasksItems(local));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> flowTasksItems(Map<String, Object> schema) {
        Map<String, Map<String, Object>> definitions = (Map<String, Map<String, Object>>) schema.get("definitions");
        Map<String, Map<String, Object>> properties = (Map<String, Map<String, Object>>) definitions.get("io.kestra.core.models.flows.Flow").get("properties");
        return (Map<String, Object>) properties.get("tasks").get("items");
    }

    @Test
    void inputs() {
        List<InputType> doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/inputs"),
            Argument.listOf(InputType.class)
        );

        assertThat(doc.size()).isEqualTo(19);
    }

    @SuppressWarnings("unchecked")
    @Test
    void input() {
        DocumentationWithSchema doc = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/inputs/STRING"),
            DocumentationWithSchema.class
        );

        assertThat(doc.getSchema().getProperties().size()).isEqualTo(3);
        Map<String, Object> properties = (Map<String, Object>) doc.getSchema().getProperties().get("properties");
        assertThat(properties.size()).isEqualTo(10);
    }

    @Test
    void should_get_plugin_manifest_for_tasks() {
        PluginUiManifest manifest = client.toBlocking().retrieve(
            HttpRequest.POST(
                PATH + "/pluginUiManifest", List.of(
                    new TaskWithVersion("io.kestra.plugin.redis.list.ListPop", null),
                    new TaskWithVersion("io.kestra.plugin.redis.json.Get", null)
                )
            ),
            PluginUiManifest.class
        );

        assertThat(manifest.manifest()).hasSize(1);
        assertThat(manifest.manifest()).containsKey("io.kestra.plugin.redis.list.ListPop");
        List<PluginUiModuleWithGroup> pluginUiModules = manifest.manifest().get("io.kestra.plugin.redis.list.ListPop");
        assertThat(pluginUiModules).containsExactly(
            new PluginUiModuleWithGroup(
                "topology-details", "io.kestra.plugin.redis", Map.of("height", 80), List.of("assets/style-D6_t4U2l.css"), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                PluginDistribution.OSS
            ),
            new PluginUiModuleWithGroup(
                "log-details", "io.kestra.plugin.redis", null, List.of("assets/style-D6_t4U2l.css"), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", PluginDistribution.OSS
            )
        );
    }

    @Test
    void shouldReturnEmptyManifestGivenUnresolvedClasses() {
        // A group name (not a task class) does not resolve to any task; the endpoint must
        // return an empty manifest with HTTP 200 rather than a hard 404.
        PluginUiManifest manifest = client.toBlocking().retrieve(
            HttpRequest.POST(
                PATH + "/pluginUiManifest",
                List.of(new TaskWithVersion("io.kestra.plugin.redis", null))
            ),
            PluginUiManifest.class
        );

        assertThat(manifest.manifest()).isEmpty();
    }

    @Test
    void shouldReturnEmptyManifestGivenPluginsNotInstalled() {
        // Blueprints may reference plugins that aren't installed on this instance; the
        // endpoint must degrade gracefully (empty manifest, HTTP 200) so the UI keeps
        // rendering instead of navigating to the global "Page not found" page.
        PluginUiManifest manifest = client.toBlocking().retrieve(
            HttpRequest.POST(
                PATH + "/pluginUiManifest",
                List.of(
                    new TaskWithVersion("io.kestra.plugin.ai.rag.IngestDocument", null),
                    new TaskWithVersion("io.kestra.plugin.slack.notifications.SlackIncomingWebhook", null)
                )
            ),
            PluginUiManifest.class
        );

        assertThat(manifest.manifest()).isEmpty();
    }

    @Test
    void should_get_plugin_ui_for_group() {
        String file = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/io.kestra.plugin.redis/pluginUi/plugin-ui.js"),
            String.class
        );

        assertThat(file).contains("import{i as l,p}from\"./assets/plugin_mf_2_redis__mf_v__runtimeInit__mf_v__-CRaG84pD.js\";");
    }

    @Test
    void should_not_get_plugin_ui_for_task() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.GET(PATH + "/io.kestra.plugin.redis.list.ListPop/pluginUi/plugin-ui.js"),
                String.class
            )
        );
        assertThat(exception.code()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void should_list_plugins() {
        PagedResults<ApiTriggerPlugin> result = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/triggers"),
            Argument.of(PagedResults.class, PluginController.ApiTriggerPlugin.class)

        );

        assertThat(result.getTotal()).isGreaterThan(0);
        assertThat(result.getResults())
            .map(ApiTriggerPlugin::name)
            .contains("Webhook");
    }

    @Test
    void triggerPluginTitleDisambiguatesPluginsThatShareAPackageSegment() {
        // Regression test for the "Add Trigger" picker showing colliding, wrongly-cased labels for
        // unrelated plugins whose package happens to share a segment (e.g. io.kestra.plugin.mongodb
        // vs io.kestra.plugin.debezium.mongodb, both conventionally named `Trigger`). The picker label
        // must come from each plugin's own declared title, not from the trigger class' package name -
        // this only exercises the resolution, using two real trigger classes as arbitrary stand-ins.
        PluginController controller = new PluginController();

        RegisteredPlugin mongodb = pluginWithTitle("MongoDB");
        RegisteredPlugin debeziumMongodb = pluginWithTitle("Debezium MongoDB");

        ApiTriggerPlugin mongodbTrigger = controller.toApiTriggerPlugin(mongodb, Schedule.class);
        ApiTriggerPlugin debeziumMongodbTrigger = controller.toApiTriggerPlugin(debeziumMongodb, Webhook.class);

        assertThat(mongodbTrigger.pluginTitle()).isEqualTo("MongoDB");
        assertThat(debeziumMongodbTrigger.pluginTitle()).isEqualTo("Debezium MongoDB");
        assertThat(mongodbTrigger.pluginTitle()).isNotEqualTo(debeziumMongodbTrigger.pluginTitle());
        assertThat(mongodbTrigger.pluginGroupTitle()).isEqualTo("MongoDB");
    }

    @Test
    void shouldReturnASingleCatalogEntryPerTriggerTypeWhenAPluginIsRegisteredInSeveralVersions() {
        // Regression test for https://github.com/kestra-io/kestra/issues/18419: a plugin installed
        // in several versions registers one RegisteredPlugin per version, and the duplicated trigger
        // types corrupted the "Add Trigger" grid, which keys its cards by type.
        PluginController controller = new PluginController();

        RegisteredPlugin plugin = pluginWithTriggers(Schedule.class, Webhook.class);
        RegisteredPlugin samePluginOtherVersion = pluginWithTriggers(Schedule.class, Webhook.class);

        List<ApiTriggerPlugin> catalog = controller.toTriggerPluginCatalog(List.of(plugin, samePluginOtherVersion));

        assertThat(catalog).map(ApiTriggerPlugin::type).containsExactlyInAnyOrder(Schedule.class.getName(), Webhook.class.getName());
    }

    @Test
    void shouldReturnOneTicketingSystemPerPluginTitle() {
        PluginController controller = new PluginController();

        RegisteredPlugin github = pluginWithTasks("GitHub", CreateTicketTask.class, CloseTicketTask.class);
        RegisteredPlugin githubOtherVersion = pluginWithTasks("GitHub", CreateTicketTask.class, CloseTicketTask.class);
        RegisteredPlugin jira = pluginWithTasks("Atlassian Jira", CreateTicketTask.class);

        List<ApiTicketingSystem> catalog = controller.toTicketingSystemCatalog(List.of(github, githubOtherVersion, jira));

        assertThat(catalog).map(ApiTicketingSystem::name).containsExactly("Atlassian Jira", "GitHub");
        assertThat(catalog)
            .filteredOn(system -> system.name().equals("GitHub"))
            .singleElement()
            .extracting(ApiTicketingSystem::icon)
            .isEqualTo(CreateTicketTask.class.getName());
    }

    @Test
    void shouldIgnoreTasksThatDoNotImplementTheMarker() {
        PluginController controller = new PluginController();

        assertThat(controller.toTicketingSystemCatalog(List.of(pluginWithTasks("GitHub", SearchIssuesTask.class)))).isEmpty();
    }

    @Test
    void shouldSkipAPluginWhoseManifestDeclaresNoTitle() throws Exception {
        PluginController controller = new PluginController();

        RegisteredPlugin uberJar = RegisteredPlugin.builder()
            .manifest(new Manifest())
            .externalPlugin(new ExternalPlugin(URI.create("file:/plugins/plugin-github-0.24.0.jar").toURL(), new URL[0]))
            .tasks(List.of(CreateTicketTask.class))
            .build();

        // Without the guard the system would be named after the jar, be stored verbatim on a case,
        // and never group with "GitHub".
        assertThat(uberJar.title()).isEqualTo("plugin-github-0.24.0");
        assertThat(controller.toTicketingSystemCatalog(List.of(uberJar))).isEmpty();
    }

    @Test
    void should_list_ticketing_systems() {
        PagedResults<ApiTicketingSystem> result = client.toBlocking().retrieve(
            HttpRequest.GET(PATH + "/ticketing-systems"),
            Argument.of(PagedResults.class, PluginController.ApiTicketingSystem.class)
        );

        assertThat(result.getTotal()).isZero();
    }

    private static RegisteredPlugin pluginWithTitle(String title) {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putValue("X-Kestra-Title", title);
        return RegisteredPlugin.builder().manifest(manifest).build();
    }

    @SafeVarargs
    private static RegisteredPlugin pluginWithTriggers(Class<? extends AbstractTrigger>... triggers) {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putValue("X-Kestra-Title", "Core");
        return RegisteredPlugin.builder().manifest(manifest).triggers(List.of(triggers)).build();
    }

    @SafeVarargs
    private static RegisteredPlugin pluginWithTasks(String title, Class<? extends Task>... tasks) {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putValue("X-Kestra-Title", title);
        return RegisteredPlugin.builder().manifest(manifest).tasks(List.of(tasks)).build();
    }

    private abstract static class CreateTicketTask extends Task implements TicketingTaskInterface {
    }

    private abstract static class CloseTicketTask extends Task implements TicketingTaskInterface {
    }

    private abstract static class SearchIssuesTask extends Task {
    }
}
