package io.kestra.core.models.operations;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import jakarta.annotation.Nullable;

/**
 * What an operation acts for: it carries the tenant, and decides what the operation can reach.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes(
    {
        @JsonSubTypes.Type(value = OperationScope.Instance.class, name = "instance"),
        @JsonSubTypes.Type(value = OperationScope.Tenant.class, name = "tenant"),
        @JsonSubTypes.Type(value = OperationScope.Namespace.class, name = "namespace"),
        @JsonSubTypes.Type(value = OperationScope.Flow.class, name = "flow")
    }
)
public sealed interface OperationScope {

    /**
     * @return the tenant of the scope, or {@code null} for the instance.
     */
    @Nullable
    String tenantId();

    /**
     * The whole instance, for an operation an instance administrator runs on a worker.
     */
    record Instance() implements OperationScope {
        @JsonIgnore
        @Override
        public String tenantId() {
            return null;
        }
    }

    record Tenant(String tenantId) implements OperationScope {
    }

    record Namespace(String tenantId, String namespace) implements OperationScope {
    }

    record Flow(String tenantId, String namespace, String flowId, @Nullable Integer revision) implements OperationScope {
    }
}
