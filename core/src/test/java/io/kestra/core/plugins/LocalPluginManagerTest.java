package io.kestra.core.plugins;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalPluginManagerTest {
    @TempDir
    private Path tempDir;

    @Test
    void shouldInstallPluginInLocalRepository() throws IOException {
        Path repository = Files.createDirectories(tempDir.resolve("repository"));

        PluginArtifact installed = new LocalPluginManager(null).install(pluginJar("plugin-test"), false, repository, false);

        assertThat(Path.of(installed.uri()).getParent()).isEqualTo(repository);
    }

    @Test
    void shouldRejectPluginWhenNameLeavesLocalRepository() throws IOException {
        Path repository = Files.createDirectories(tempDir.resolve("repository"));
        File jar = pluginJar("x/../../escaped");

        assertThatThrownBy(() -> new LocalPluginManager(null).install(jar, false, repository, false))
            .isInstanceOf(IllegalArgumentException.class);
        try (var files = Files.walk(tempDir)) {
            assertThat(files.filter(path -> path.getFileName().toString().startsWith("escaped"))).isEmpty();
        }
    }

    private File pluginJar(String name) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("X-Kestra-Group", "io.kestra.plugin");
        manifest.getMainAttributes().putValue("X-Kestra-Name", name);
        manifest.getMainAttributes().putValue("X-Kestra-Version", "1.0.0");
        File jar = Files.createTempFile(tempDir, "plugin", ".jar").toFile();
        try (JarOutputStream ignored = new JarOutputStream(new FileOutputStream(jar), manifest)) {
            return jar;
        }
    }
}
