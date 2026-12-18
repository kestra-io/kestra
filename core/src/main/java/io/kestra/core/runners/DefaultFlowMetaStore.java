package io.kestra.core.runners;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.services.FlowListenersInterface;

import jakarta.inject.Singleton;
import lombok.Setter;

@Singleton
public class DefaultFlowMetaStore implements FlowMetaStoreInterface {
    private final FlowRepositoryInterface flowRepository;

    @Setter
    private List<FlowWithSource> allFlows;

    public DefaultFlowMetaStore(FlowListenersInterface flowListeners, FlowRepositoryInterface flowRepository) {
        this.flowRepository = flowRepository;
        flowListeners.listen(flows -> allFlows = flows);
    }

    @Override
    public Collection<FlowWithSource> allLastVersion() {
        return this.allFlows;
    }

    @Override
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public Optional<FlowInterface> findById(String tenantId, String namespace, String id, Optional<Integer> revision) {
        Optional<FlowInterface> find = this.allFlows
            .stream()
            .filter(
                flow -> ((flow.getTenantId() == null && tenantId == null) || Objects.equals(flow.getTenantId(), tenantId)) &&
                    flow.getNamespace().equals(namespace) &&
                    flow.getId().equals(id) &&
                    (revision.isEmpty() || revision.get().equals(flow.getRevision()))
            )
            .map(it -> (FlowInterface) it)
            .findFirst();

        if (find.isPresent()) {
            return find;
        } else {
            return (Optional) flowRepository.findByIdWithSource(tenantId, namespace, id, revision);
        }
    }

    @Override
    public Optional<FlowInterface> findByIdFromTask(String tenantId, String namespace, String id, Optional<Integer> revision, String fromTenant, String fromNamespace, String fromId) {
        if (revision.isEmpty()) {
            return findById(tenantId, namespace, id, revision);
        }

        // A delete adds a deleted revision, so the older ones still resolve when named explicitly.
        return isLive(tenantId, namespace, id) ? findById(tenantId, namespace, id, revision).filter(flow -> !flow.isDeleted()) : Optional.empty();
    }

    private boolean isLive(String tenantId, String namespace, String id) {
        // A flow missing from the cache was either deleted, or created too recently for its event to be received.
        return this.allFlows.stream().anyMatch(flow -> Objects.equals(flow.getTenantId(), tenantId) && flow.getNamespace().equals(namespace) && flow.getId().equals(id))
            || flowRepository.findByIdWithoutAcl(tenantId, namespace, id, Optional.empty()).filter(flow -> !flow.isDeleted()).isPresent();
    }

    @Override
    public Boolean isReady() {
        return true;
    }
}
