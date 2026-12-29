package io.kestra.core.docs;

import java.util.jar.Manifest;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.assets.AssetExporter;
import io.kestra.core.models.assets.AssetLineage;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.tasks.VoidOutput;
import io.kestra.core.plugins.PluginScanner;
import io.kestra.core.plugins.RegisteredPlugin;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.core.dashboard.data.Flows;
import io.kestra.plugin.core.storage.Delete;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.NoArgsConstructor;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;

class PluginTest {

    @Test
    void titleForFallsBackToThePluginsOwnTitleWhenTheClassIsNotInARegisteredSubGroup() {
        // Real-world equivalent: io.kestra.plugin.mongodb.Trigger and
        // io.kestra.plugin.debezium.mongodb.Trigger are both conventionally named `Trigger` and both
        // live in a package ending in "mongodb" — a package-name-derived guess would collide the two.
        // Each plugin's own declared title (from its metadata/index.yaml, surfaced via
        // RegisteredPlugin#title) must disambiguate them regardless of package shape.
        RegisteredPlugin mongodb = pluginWithTitle("MongoDB");
        RegisteredPlugin debeziumMongodb = pluginWithTitle("Debezium MongoDB");

        // The concrete class only matters for its package here; it isn't a real trigger of either
        // plugin, it just stands in for "some class that isn't part of a declared subgroup".
        String mongodbTitle = Plugin.titleFor(mongodb, Flow.class);
        String debeziumMongodbTitle = Plugin.titleFor(debeziumMongodb, Flow.class);

        assertThat(mongodbTitle).isEqualTo("MongoDB");
        assertThat(debeziumMongodbTitle).isEqualTo("Debezium MongoDB");
        assertThat(mongodbTitle).isNotEqualTo(debeziumMongodbTitle);
    }

    @Test
    void titleForUsesTheSubGroupsOwnDeclaredTitleWhenPresent() {
        RegisteredPlugin core = pluginWithTitleAndGroup("core", "io.kestra.plugin.core");

        // io.kestra.plugin.core.dashboard.data declares @PluginSubGroup(title = "Data Filter", ...)
        assertThat(Plugin.titleFor(core, Flows.class)).isEqualTo("Data Filter");
    }

    @Test
    void titleForFallsBackToTheRawSubGroupSegmentWhenTheSubGroupDeclaresNoTitle() {
        RegisteredPlugin core = pluginWithTitleAndGroup("core", "io.kestra.plugin.core");

        // io.kestra.plugin.core.storage declares @PluginSubGroup(categories = CORE) with no title.
        assertThat(Plugin.titleFor(core, Delete.class)).isEqualTo("storage");
    }

    @Test
    void ofExposesAliasesOnPluginElementMetadata() {
        RegisteredPlugin core = new PluginScanner(PluginTest.class.getClassLoader()).scan();
        Plugin result = Plugin.of(core, null);

        assertThat(result.getAliases()).isNotEmpty();

        Plugin.PluginElementMetadata httpRequest = result.getTasks().stream()
            .filter(t -> t.cls().equals("io.kestra.plugin.core.http.Request"))
            .findFirst()
            .orElseThrow();
        assertThat(httpRequest.aliases()).containsExactly("io.kestra.plugin.fs.http.Request");

        Plugin.PluginElementMetadata delete = result.getTasks().stream()
            .filter(t -> t.cls().equals(Delete.class.getName()))
            .findFirst()
            .orElseThrow();
        assertThat(delete.aliases()).isNull();
    }

    @Test
    void shouldExposeAssetExportersWhenPluginShipsOne() {
        RegisteredPlugin plugin = new PluginScanner(PluginTest.class.getClassLoader()).scan();

        assertThat(Plugin.of(plugin, null).getAssetExporters())
            .contains(new Plugin.PluginElementMetadata(TestAssetExporter.class.getName(), null, "Export assets.", null, null));
        assertThat(Plugin.of(plugin, "io.kestra.plugin.core.storage").getAssetExporters()).isEmpty();
    }

    private static RegisteredPlugin pluginWithTitle(String title) {
        return pluginWithTitleAndGroup(title, null);
    }

    private static RegisteredPlugin pluginWithTitleAndGroup(String title, String group) {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putValue("X-Kestra-Title", title);
        if (group != null) {
            manifest.getMainAttributes().putValue("X-Kestra-Group", group);
        }

        return RegisteredPlugin.builder().manifest(manifest).build();
    }

    @NoArgsConstructor
    @Schema(title = "Export assets.")
    public static class TestAssetExporter extends AssetExporter<VoidOutput> {
        @Override
        public VoidOutput sendAssets(RunContext runContext, Flux<AssetLineage> records) {
            return null;
        }
    }
}
