package io.kestra.webserver.services;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import io.kestra.core.contexts.configuration.SystemFlowsConfiguration;
import io.kestra.core.models.collectors.FlowUsage;
import io.kestra.core.models.namespaces.NamespaceInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public class NamespaceTreeService {
    private final FlowRepositoryInterface flowRepository;
    private final SystemFlowsConfiguration systemFlowsConfiguration;

    @Inject
    public NamespaceTreeService(FlowRepositoryInterface flowRepository, SystemFlowsConfiguration systemFlowsConfiguration) {
        this.flowRepository = flowRepository;
        this.systemFlowsConfiguration = systemFlowsConfiguration;
    }

    public List<String> findNamespaceIds(String tenantId) {
        return Stream.concat(
            flowRepository.findDistinctNamespace(tenantId).stream(),
            Stream.of(systemFlowsConfiguration.namespace())
        )
            .flatMap(namespace -> NamespaceInterface.asTree(namespace).stream())
            .distinct()
            .toList();
    }

    public long countUserNamespaces(String tenantId) {
        Set<String> excluded = Set.of(FlowUsage.TUTORIAL_NAMESPACE, systemFlowsConfiguration.namespace());
        return findNamespaceIds(tenantId).stream()
            .filter(namespace -> !excluded.contains(namespace))
            .count();
    }
}
