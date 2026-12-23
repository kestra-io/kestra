package io.kestra.plugin.core.storage;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.commons.io.input.ReversedLinesFileReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;

import com.google.common.io.CharStreams;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@KestraTest
class ReverseTest {
    @Inject
    RunContextFactory runContextFactory;

    @Inject
    StorageInterface storageInterface;

    @Test
    void run() throws Exception {
        RunContext runContext = runContextFactory.of();

        URI put = storageInterface.put(
            MAIN_TENANT,
            null,
            new URI("/file/storage/get.yml"),
            new ByteArrayInputStream("1\n2\n3\n".getBytes())
        );

        Reverse result = Reverse.builder()
            .from(Property.ofValue(put.toString()))
            .build();

        Reverse.Output run = result.run(runContext);

        assertThat(StorageContext.logicalPath(run.getUri())).endsWith(".yml");
        assertThat(CharStreams.toString(new InputStreamReader(storageInterface.get(MAIN_TENANT, null, run.getUri())))).isEqualTo("3\n2\n1\n");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldCloseStorageInputStreamWhenCopying(boolean failOnRead) throws Exception {
        URI from = putFile();
        RunContext runContext = spy(runContextFactory.of());
        var storage = spy(runContext.storage());
        doReturn(storage).when(runContext).storage();
        var closed = new AtomicBoolean(false);
        doAnswer(invocation -> new FilterInputStream((InputStream) invocation.callRealMethod()) {
            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                if (failOnRead) {
                    throw new IOException("Simulated storage read failure");
                }
                return super.read(bytes, offset, length);
            }

            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        }).when(storage).getFile(from);

        Reverse task = Reverse.builder().from(Property.ofValue(from.toString())).build();

        if (failOnRead) {
            assertThatThrownBy(() -> task.run(runContext)).hasMessage("Simulated storage read failure");
        } else {
            task.run(runContext);
        }
        assertThat(closed).isTrue();
    }

    @Test
    void shouldCloseReversedLinesFileReader() throws Exception {
        URI from = putFile();
        Reverse task = Reverse.builder().from(Property.ofValue(from.toString())).build();

        try (MockedConstruction<ReversedLinesFileReader> readers = mockConstruction(ReversedLinesFileReader.class)) {
            task.run(runContextFactory.of());

            assertThat(readers.constructed()).hasSize(1);
            verify(readers.constructed().getFirst()).close();
        }
    }

    private URI putFile() throws Exception {
        return storageInterface.put(
            MAIN_TENANT,
            null,
            new URI("/" + IdUtils.create() + ".txt"),
            new ByteArrayInputStream("1\n2\n3\n".getBytes())
        );
    }
}
