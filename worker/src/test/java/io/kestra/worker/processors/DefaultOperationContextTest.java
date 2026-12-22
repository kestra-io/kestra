package io.kestra.worker.processors;

import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.operations.OperationScope;
import io.kestra.core.operations.UntypedOperation;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.runners.RunContextInitializer;
import io.kestra.core.runners.WorkerOperation;
import io.kestra.core.services.KVStoreService;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.core.utils.EchoWorkerOperation;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.core.worker.models.WorkerContext;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@KestraTest
class DefaultOperationContextTest {
    private static final EchoWorkerOperation OPERATION = EchoWorkerOperation.builder()
        .type(EchoWorkerOperation.class.getName())
        .spec(new EchoWorkerOperation.Spec(null, null))
        .build();

    @Inject
    private RunContextInitializer runContextInitializer;

    @Inject
    private KVStoreService kvStoreService;

    @Inject
    private StorageInterface storageInterface;

    private final ApplicationContext applicationContext = mock(ApplicationContext.class);

    @Test
    void shouldResolveSecretsAndReadTheKVStoreOfItsNamespace() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        String namespace = TestsUtils.randomNamespace();
        kvStoreService.get(tenantId, namespace, namespace).put("endpoint", new KVValueAndMetadata(null, "https://example.com"));

        try (DefaultOperationContext<EchoWorkerOperation.Output> context = context(new OperationScope.Namespace(tenantId, namespace))) {
            assertThat(context.render(Property.<String>ofExpression("{{ secret('WEBHOOK_KEY') }}")).as(String.class)).contains("secretKey");
            assertThat(context.render(Property.<String>ofExpression("{{ kv('endpoint') }}")).as(String.class)).contains("https://example.com");
        }
    }

    @Test
    void shouldReachNeitherSecretsNorTheKVStoreForTheInstance() {
        try (DefaultOperationContext<EchoWorkerOperation.Output> context = context(new OperationScope.Instance())) {
            assertThatThrownBy(() -> context.render(Property.<String>ofExpression("{{ secret('WEBHOOK_KEY') }}")).as(String.class))
                .isInstanceOf(IllegalVariableEvaluationException.class);
            assertThatThrownBy(() -> context.render(Property.<String>ofExpression("{{ kv('endpoint') }}")).as(String.class))
                .isInstanceOf(IllegalVariableEvaluationException.class);
        }
    }

    @Test
    void shouldDeleteItsWorkingDirectoryOnceClosed() throws Exception {
        DefaultOperationContext<EchoWorkerOperation.Output> context = context(new OperationScope.Tenant(TestsUtils.randomTenant()));
        Path file = context.workingDir().createFile("state.txt", "x".getBytes());

        context.close();

        assertThat(file).doesNotExist();
        assertThatThrownBy(context::workingDir).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldKeepAnAttachedFileInTheStorageOfTheNamespace() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        String namespace = TestsUtils.randomNamespace();
        try (DefaultOperationContext<EchoWorkerOperation.Output> context = context(new OperationScope.Namespace(tenantId, namespace))) {
            Path file = context.workingDir().createFile("threads.txt", "dump".getBytes());

            URI uri = context.attach("threads.txt", file);

            try (InputStream content = storageInterface.get(tenantId, namespace, uri)) {
                assertThat(content.readAllBytes()).isEqualTo("dump".getBytes());
            }
            assertThat(uri.getPath()).startsWith("/" + StorageContext.namespaceAsPath(namespace) + "/_operations/" + context.operationId() + "/");
        }
    }

    @Test
    void shouldRefuseToAttachAFileToAnOperationOfTheInstance() throws Exception {
        try (DefaultOperationContext<EchoWorkerOperation.Output> context = context(new OperationScope.Instance())) {
            Path file = context.workingDir().createFile("threads.txt", "dump".getBytes());

            assertThatThrownBy(() -> context.attach("threads.txt", file)).isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    void shouldRefuseAnAttachedFileNameThatIsNotAPlainFileName() throws Exception {
        try (DefaultOperationContext<EchoWorkerOperation.Output> context = context(new OperationScope.Tenant(TestsUtils.randomTenant()))) {
            Path file = context.workingDir().createFile("threads.txt", "dump".getBytes());

            assertThatThrownBy(() -> context.attach("../threads.txt", file)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void shouldGiveTheServicesOfTheWorker() throws Exception {
        when(applicationContext.getBean(StorageInterface.class)).thenReturn(storageInterface);

        try (DefaultOperationContext<EchoWorkerOperation.Output> context = context(new OperationScope.Tenant(TestsUtils.randomTenant()))) {
            assertThat(context.service(StorageInterface.class)).isSameAs(storageInterface);
        }
    }

    private DefaultOperationContext<EchoWorkerOperation.Output> context(OperationScope scope) {
        WorkerOperation job = WorkerOperation.builder()
            .operationId(IdUtils.create())
            .scope(scope)
            .operation(UntypedOperation.of(OPERATION.getType(), OPERATION.getSpec()))
            .timeout(Duration.ofSeconds(10))
            .expiresAt(Instant.now().plusSeconds(10))
            .build();
        return new DefaultOperationContext<>(
            job,
            new WorkerContext("worker-1", null, 1),
            null,
            mock(PluginRegistry.class),
            LoggerFactory.getLogger(DefaultOperationContextTest.class),
            Duration.ofSeconds(1),
            ignored -> {},
            () -> false,
            runContextInitializer.forOperation(scope),
            storageInterface,
            applicationContext
        );
    }
}
