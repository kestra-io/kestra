package io.kestra.controller;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;

import io.kestra.controller.config.ControllerConfiguration;
import io.kestra.controller.config.GrpcBasicAuthConfiguration;
import io.kestra.controller.config.GrpcConfiguration;
import io.kestra.controller.grpc.InternalCallServerInterceptor;
import io.kestra.controller.grpc.WorkerControllerService;
import io.kestra.controller.grpc.auth.BasicAuthServerInterceptor;
import io.kestra.controller.grpc.services.StickyJobVNodeSubscriber;
import io.kestra.controller.grpc.services.WorkerJobDispatcher;
import io.kestra.controller.grpc.services.WorkerStreamContext;
import io.kestra.core.contexts.KestraContext;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.ServerType;
import io.kestra.core.server.AbstractService;
import io.kestra.core.server.Metric;
import io.kestra.core.server.ServiceStateChangeEvent;
import io.kestra.core.server.ServiceType;
import io.kestra.core.utils.ExecutorsUtils;
import io.kestra.core.worker.Controller;
import io.kestra.core.worker.StickyWorkerRouting;

import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.ServerCredentials;
import io.grpc.ServerServiceDefinition;
import io.grpc.health.v1.HealthCheckResponse.ServingStatus;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.services.HealthStatusManager;
import io.grpc.protobuf.services.ProtoReflectionServiceV1;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * The Controller service that manages worker nodes.
 *
 * @see <a href="https://github.com/grpc/grpc-java/blob/master/examples/src/main/java/io/grpc/examples/healthservice/HealthServiceServer.java">.HealthServiceServer</a>
 */
@Singleton
public class DefaultController extends AbstractService implements Controller {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultController.class);

    /**
     * 
     * Service name used for health checks.
     */
    protected static final String HEALTH_SERVICE_NAME = "kestra.controller";

    private Server server;

    /**
     * gRPC would otherwise hand every call to a shared, unbounded cached pool of platform threads.
     * Controller RPCs block on storage — a streamed plugin artifact for the length of the transfer —
     * so a fleet-wide resync would cost one platform thread per worker.
     */
    private final ExecutorService serverExecutor = Executors.newThreadPerTaskExecutor(
        Thread.ofVirtual().name("grpc-controller-", 0).factory()
    );

    private final List<WorkerControllerService> workerControllerServices;

    protected final HealthStatusManager healthStatusManager;

    protected final ControllerConfiguration controllerConfiguration;

    protected final GrpcConfiguration grpcConfiguration;

    protected final MetricRegistry metricRegistry;

    @Nullable
    private final BasicAuthServerInterceptor basicAuthServerInterceptor;

    private final WorkerJobDispatcher workerJobDispatcher;

    @Nullable
    private final StickyJobVNodeSubscriber stickyJobVNodeSubscriber;

    @Inject
    public DefaultController(
        List<WorkerControllerService> workerControllerServices,
        GrpcConfiguration grpcConfiguration,
        ControllerConfiguration controllerConfiguration,
        MetricRegistry metricRegistry,
        ApplicationEventPublisher<ServiceStateChangeEvent> eventPublisher,
        @Nullable BasicAuthServerInterceptor basicAuthServerInterceptor,
        WorkerJobDispatcher workerJobDispatcher,
        @Nullable StickyJobVNodeSubscriber stickyJobVNodeSubscriber) {
        super(ServiceType.CONTROLLER, eventPublisher);
        this.grpcConfiguration = grpcConfiguration;
        this.workerControllerServices = workerControllerServices;
        this.controllerConfiguration = controllerConfiguration;
        this.metricRegistry = metricRegistry;
        this.basicAuthServerInterceptor = basicAuthServerInterceptor;
        this.workerJobDispatcher = workerJobDispatcher;
        this.stickyJobVNodeSubscriber = stickyJobVNodeSubscriber;
        this.healthStatusManager = new HealthStatusManager();
        setState(ServiceState.CREATED);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<Metric> getMetrics() {
        if (this.metricRegistry == null) {
            return Set.of();
        }
        Stream<String> metrics = Stream.of(
            MetricRegistry.METRIC_CONTROLLER_CAPACITY_SUBSCRIPTION_ALLOCATED,
            MetricRegistry.METRIC_CONTROLLER_CAPACITY_SUBSCRIPTION_USED,
            MetricRegistry.METRIC_CONTROLLER_CAPACITY_SHARED_ALLOCATED,
            MetricRegistry.METRIC_CONTROLLER_CAPACITY_SHARED_USED,
            MetricRegistry.METRIC_CONTROLLER_WORKER_GROUP_JOB_INFLIGHT
        );
        return metrics
            .flatMap(metric -> metricRegistry.findGauges(metric).stream())
            .map(Metric::of)
            .collect(Collectors.toSet());
    }

    @Override
    public Map<String, Object> getProps() {
        List<String> workerIds = workerJobDispatcher.activeStreams().stream()
            .map(WorkerStreamContext::getWorkerId)
            .toList();
        Set<Integer> vNodes = stickyJobVNodeSubscriber == null ? Set.of() : stickyJobVNodeSubscriber.assignedVNodes();
        return Map.of(StickyWorkerRouting.WORKERS_PROP, workerIds, StickyWorkerRouting.VNODES_PROP, vNodes);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void start() {
        guardedStart(this::doStart, () ->
        {
            setState(ServiceState.RUNNING);
            LOG.info("Controller started, listening on {}", controllerConfiguration.port());
        });
    }

    private void doStart() {
        LOG.info("Starting Controller");
        int port = controllerConfiguration.port();
        try {
            server = buildServer(port).build().start();
            // Mark as serving after server starts
            healthStatusManager.setStatus(HEALTH_SERVICE_NAME, ServingStatus.SERVING);
            healthStatusManager.setStatus("", ServingStatus.SERVING);
        } catch (IOException e) {
            throw new UncheckedIOException("Error while building gRPC server", e);
        }
        if (stickyJobVNodeSubscriber != null) {
            stickyJobVNodeSubscriber.start(getId());
        }
    }

    /**
     * Returns the underlying gRPC server. Exposed for testing to retrieve the assigned port.
     */
    @VisibleForTesting
    public Server getServer() {
        return server;
    }

    /**
     * Creates server credentials for the gRPC server.
     * Returns plaintext (insecure) credentials by default. EE overrides this to add TLS support.
     *
     * @return the server credentials.
     */
    protected ServerCredentials createServerCredentials() {
        return InsecureServerCredentials.create();
    }

    /**
     * Whether the server rejects calls that do not carry a worker credential.
     * EE overrides this to account for worker authentication and mutual TLS.
     */
    protected boolean isClientAuthenticated() {
        return basicAuthServerInterceptor != null;
    }

    /**
     * The property that enables client authentication, named in the startup warning.
     */
    protected String clientAuthenticationProperty() {
        return GrpcBasicAuthConfiguration.ENABLED_PROPERTY;
    }

    @VisibleForTesting
    InetSocketAddress bindAddress(int port) {
        String configured = controllerConfiguration.bindAddress();
        if (configured != null && !configured.isBlank()) {
            InetSocketAddress address = new InetSocketAddress(configured, port);
            if (address.isUnresolved()) {
                throw new IllegalArgumentException(
                    "Cannot resolve the controller bind address '%s' set by 'kestra.controller.bind-address'.".formatted(configured)
                );
            }
            return address;
        }
        if (ServerType.STANDALONE == KestraContext.getContext().getServerType()) {
            return new InetSocketAddress("localhost", port);
        }
        return new InetSocketAddress(port);
    }

    @VisibleForTesting
    static Optional<String> unauthenticatedBindWarning(InetSocketAddress address, boolean isAuthenticated, String authenticationProperty) {
        if (isAuthenticated || address.getAddress().isLoopbackAddress()) {
            return Optional.empty();
        }
        return Optional.of(
            "The controller listens on %s:%d without client authentication, so any client able to reach it can act as a worker. Set '%s' to true, or bind a loopback address with 'kestra.controller.bind-address'."
                .formatted(address.getHostString(), address.getPort(), authenticationProperty)
        );
    }

    protected ServerBuilder<?> buildServer(int port) {
        ServerCredentials credentials = createServerCredentials();
        InetSocketAddress address = bindAddress(port);
        LOG.info("Controller binding the gRPC server to {}:{}", address.getHostString(), address.getPort());
        unauthenticatedBindWarning(address, isClientAuthenticated(), clientAuthenticationProperty()).ifPresent(LOG::warn);
        ServerBuilder<?> serverBuilder = NettyServerBuilder.forAddress(address, credentials)
            .executor(serverExecutor)
            .intercept(new InternalCallServerInterceptor())
            .addService(healthStatusManager.getHealthService());

        if (basicAuthServerInterceptor != null) {
            serverBuilder.intercept(basicAuthServerInterceptor);
            LOG.info("gRPC basic authentication is enabled");
        }

        if (grpcConfiguration.reflectionEnabled()) {
            LOG.info("gRPC proto reflection is enabled");
            serverBuilder = serverBuilder.addService(ProtoReflectionServiceV1.newInstance());
        }

        // Configure maxConnectionAge for load balancing across multiple controllers
        // This forces workers to periodically reconnect, redistributing them across available controllers
        if (controllerConfiguration.maxConnectionAge() != null && !controllerConfiguration.maxConnectionAge().isZero()) {
            long maxAgeMillis = controllerConfiguration.maxConnectionAge().toMillis();
            serverBuilder
                .maxConnectionAge(maxAgeMillis, TimeUnit.MILLISECONDS)
                // Grace period allows in-flight RPCs to complete before forcing disconnect
                .maxConnectionAgeGrace(controllerConfiguration.maxConnectionAgeGrace().toMillis(), TimeUnit.MILLISECONDS);
            LOG.info("Controller configured with maxConnectionAge={}ms", maxAgeMillis);
        }

        serverBuilder.maxInboundMessageSize(grpcConfiguration.maxInboundMessageSize());

        List<String> serviceNames = new ArrayList<>(workerControllerServices.size());
        for (WorkerControllerService service : workerControllerServices) {
            ServerServiceDefinition definition = service.bindService();
            serviceNames.add(definition.getServiceDescriptor().getName());
            serverBuilder = serverBuilder.addService(definition);
        }
        // Logged because a service missing from the context is otherwise only visible to workers as an UNIMPLEMENTED error at task runtime.
        LOG.debug("Controller registered {} gRPC services: {}", serviceNames.size(), serviceNames.stream().sorted().toList());

        return serverBuilder;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected ServiceState doStop() throws InterruptedException {
        // Mark health service as not serving before shutdown
        LOG.info("Marking controller as NOT_SERVING");
        healthStatusManager.setStatus(HEALTH_SERVICE_NAME, ServingStatus.NOT_SERVING);
        healthStatusManager.setStatus("", ServingStatus.NOT_SERVING);

        // Close all worker controller services to complete active worker streams,
        // so gRPC has no more open RPCs to wait for.
        for (WorkerControllerService service : workerControllerServices) {
            try {
                service.close();
            } catch (Exception e) {
                LOG.warn("Error closing worker controller service: {}", e.getMessage());
            }
        }

        if (server != null && !server.isTerminated()) {
            shutdownServerAndWait();
        }
        ExecutorsUtils.closeExecutorService("grpc-controller", serverExecutor, controllerConfiguration.maxConnectionAgeGrace());
        return ServiceState.TERMINATED_GRACEFULLY;
    }

    private void shutdownServerAndWait() throws InterruptedException {
        server.shutdown();
        if (!server.awaitTermination(controllerConfiguration.maxConnectionAgeGrace().toMillis(), TimeUnit.MILLISECONDS)) {
            LOG.warn("gRPC server did not terminate within grace period, forcing shutdown");
            server.shutdownNow();
        }
    }
}
