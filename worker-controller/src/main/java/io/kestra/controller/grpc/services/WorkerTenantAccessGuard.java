package io.kestra.controller.grpc.services;

import io.kestra.controller.grpc.WorkerConnectionInfo;
import io.kestra.core.server.ServiceInstance;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Secondary;
import jakarta.inject.Singleton;

/**
 * Checks the identity a worker claims on its job stream, which is only known once the payload is decoded
 * and therefore cannot be checked by a server interceptor. The default (OSS) implementation applies no
 * restriction; EE binds the claim to the worker's access token.
 */
public interface WorkerTenantAccessGuard {

    /**
     * Checks the worker id and worker group a job stream claims, before the worker is registered under them.
     *
     * @throws io.grpc.StatusRuntimeException with {@code PERMISSION_DENIED} when the calling worker may not claim them
     */
    void checkStreamIdentity(WorkerConnectionInfo connectionInfo);

    /**
     * Checks that a heartbeat only reports, or changes the state of, the service instance of the calling worker.
     *
     * @param instance the service instance the heartbeat payload names
     * @throws io.grpc.StatusRuntimeException with {@code PERMISSION_DENIED} when the calling worker does not own this instance
     */
    void checkHeartbeatIdentity(ServiceInstance instance);

    @Singleton
    @Requires(missingBeans = WorkerTenantAccessGuard.class)
    @Secondary
    class Default implements WorkerTenantAccessGuard {

        @Override
        public void checkStreamIdentity(WorkerConnectionInfo connectionInfo) {
        }

        @Override
        public void checkHeartbeatIdentity(ServiceInstance instance) {
        }
    }
}
