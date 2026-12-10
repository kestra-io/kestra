package io.kestra.controller;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

import io.kestra.controller.config.ControllerConfiguration;
import io.kestra.controller.config.GrpcConfiguration;
import io.kestra.controller.grpc.services.WorkerJobDispatcher;
import io.kestra.core.contexts.KestraContext;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.ServerType;

import io.micronaut.context.event.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DefaultControllerBindAddressTest {

    private static final int PORT = 50051;

    @AfterEach
    void tearDown() {
        KestraContext.setContext(null);
    }

    @Test
    void shouldBindLoopbackForStandaloneWhenNoAddressConfigured() {
        useServerType(ServerType.STANDALONE);

        InetSocketAddress address = controller(null).bindAddress(PORT);

        assertThat(address.getAddress().isLoopbackAddress()).isTrue();
        assertThat(address.getPort()).isEqualTo(PORT);
    }

    @ParameterizedTest
    @EnumSource(value = ServerType.class, names = { "WEBSERVER", "CONTROLLER" })
    void shouldBindAllInterfacesForOtherServerTypesWhenNoAddressConfigured(ServerType serverType) {
        useServerType(serverType);

        InetSocketAddress address = controller(null).bindAddress(PORT);

        assertThat(address.getAddress().isAnyLocalAddress()).isTrue();
    }

    @Test
    void shouldBindConfiguredAddressWhateverTheServerType() {
        useServerType(ServerType.CONTROLLER);

        InetSocketAddress address = controller("127.0.0.1").bindAddress(PORT);

        assertThat(address.getAddress().isLoopbackAddress()).isTrue();
    }

    @Test
    void shouldFailWhenConfiguredAddressCannotBeResolved() {
        DefaultController controller = controller("unknown-host.invalid");

        assertThatThrownBy(() -> controller.bindAddress(PORT))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("unknown-host.invalid")
            .hasMessageContaining("kestra.controller.bind-address");
    }

    @Test
    void shouldWarnWhenListeningOnAllInterfacesWithoutAuthentication() {
        InetSocketAddress wildcard = new InetSocketAddress(PORT);

        assertThat(DefaultController.unauthenticatedBindWarning(wildcard, false, "kestra.grpc.basic-auth.enabled"))
            .hasValueSatisfying(
                warning -> assertThat(warning)
                    .contains("without client authentication")
                    .contains("kestra.grpc.basic-auth.enabled")
                    .contains("kestra.controller.bind-address")
            );
    }

    @Test
    void shouldNotWarnWhenAuthenticated() {
        InetSocketAddress wildcard = new InetSocketAddress(PORT);

        assertThat(DefaultController.unauthenticatedBindWarning(wildcard, true, "any")).isEmpty();
    }

    @Test
    void shouldNotWarnWhenListeningOnLoopback() {
        InetSocketAddress loopback = new InetSocketAddress("127.0.0.1", PORT);

        assertThat(DefaultController.unauthenticatedBindWarning(loopback, false, "any")).isEmpty();
    }

    private static void useServerType(ServerType serverType) {
        KestraContext context = Mockito.mock(KestraContext.class);
        Mockito.when(context.getServerType()).thenReturn(serverType);
        KestraContext.setContext(context);
    }

    private static DefaultController controller(String bindAddress) {
        return new DefaultController(
            List.of(),
            new GrpcConfiguration(false, 10485760),
            new ControllerConfiguration(PORT, bindAddress, Duration.ZERO, Duration.ZERO),
            Mockito.mock(MetricRegistry.class),
            Mockito.mock(ApplicationEventPublisher.class),
            null,
            Mockito.mock(WorkerJobDispatcher.class),
            null
        );
    }
}
