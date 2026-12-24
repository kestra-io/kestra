package io.kestra.plugin.core.storage;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.Test;

import com.google.common.io.CharStreams;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class ConcatTest {
    @Inject
    RunContextFactory runContextFactory;

    @Inject
    StorageInterface storageInterface;

    void run(Boolean json) throws Exception {
        RunContext runContext = runContextFactory.of();
        URL resource = ConcatTest.class.getClassLoader().getResource("application-test.yml");

        File file = new File(
            Objects.requireNonNull(
                ConcatTest.class.getClassLoader()
                    .getResource("application-test.yml")
            )
                .toURI()
        );

        URI put = storageInterface.put(
            MAIN_TENANT,
            null,
            new URI("/file/storage/get-%s.yml".formatted(IdUtils.create())),
            new FileInputStream(Objects.requireNonNull(resource).getFile())
        );

        List<String> files = Arrays.asList(put.toString(), put.toString());

        Concat result = Concat.builder()
            .files(json ? JacksonMapper.ofJson().writeValueAsString(files) : files)
            .separator(Property.ofValue("\n"))
            .extension(Property.ofValue(".yml"))
            .build();

        Concat.Output run = result.run(runContext);
        String s = CharStreams.toString(new InputStreamReader(new FileInputStream(file)));

        assertThat(CharStreams.toString(new InputStreamReader(storageInterface.get(MAIN_TENANT, null, run.getUri())))).isEqualTo(s + "\n" + s + "\n");
        assertThat(run.getUri().getPath()).endsWith(".yml");
    }

    @Test
    void list() throws Exception {
        this.run(false);
    }

    @Test
    void json() throws Exception {
        this.run(true);
    }

    @Test
    void shouldRenderEachFileOfAList() throws Exception {
        URI uri = storageInterface.put(
            MAIN_TENANT,
            null,
            new URI("/file/storage/get-%s.yml".formatted(IdUtils.create())),
            new ByteArrayInputStream("content".getBytes(StandardCharsets.UTF_8))
        );
        RunContext runContext = runContextFactory.of(Map.of("uri", uri.toString()));

        Concat.Output output = Concat.builder().files(List.of("{{ uri }}")).build().run(runContext);

        assertThat(storageInterface.get(MAIN_TENANT, null, output.getUri())).hasContent("content");
    }

    @Test
    void shouldNotRenderFilesTwice() throws Exception {
        URI uri = storageInterface.put(
            MAIN_TENANT,
            null,
            new URI("/file/storage/get-%s.yml".formatted(IdUtils.create())),
            new ByteArrayInputStream("content".getBytes(StandardCharsets.UTF_8))
        );
        RunContext runContext = runContextFactory.of(Map.of("uri", uri.toString(), "data", "[\"{{ uri }}\"]"));
        Concat task = Concat.builder().files("{{ data }}").build();

        assertThatThrownBy(() -> task.run(runContext)).isInstanceOf(URISyntaxException.class);
    }
}
