package io.kestra.jdbc;

import io.kestra.core.ai.agent.models.AgentMessage;
import io.kestra.core.ai.agent.models.AgentThread;
import io.kestra.core.checkpoint.Checkpoint;
import io.kestra.core.ai.usage.models.AiUsage;
import io.kestra.core.events.EventWaiter;
import io.kestra.core.lock.Lock;
import io.kestra.core.mcp.models.McpServer;
import io.kestra.core.mcp.models.McpSession;
import io.kestra.core.models.Setting;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionOutput;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.executions.MetricEntry;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.models.executions.statistics.ExecutionStatistic;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.sla.SLAMonitor;
import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.models.namespaces.files.NamespaceFileMetadata;
import io.kestra.core.models.topologies.FlowTopology;
import io.kestra.core.models.triggers.multipleflows.MultipleConditionWindow;
import io.kestra.core.notification.model.Notification;
import io.kestra.core.notification.model.NotificationItem;
import io.kestra.core.runners.*;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.searchable.SearchableData;
import io.kestra.core.server.ServiceInstance;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Named;

@Factory
@Requires(missingProperty = "kestra.jdbc.tables")
public class JdbcTableConfigsFactory {

    @Bean
    @Named("queues")
    public InstantiableJdbcTableConfig queues() {
        return new InstantiableJdbcTableConfig("queues", JdbcQueueItem.class, "queues");
    }

    @Bean
    @Named("flows")
    public InstantiableJdbcTableConfig flows() {
        return new InstantiableJdbcTableConfig("flows", FlowInterface.class, "flows");
    }

    @Bean
    @Named("executions")
    public InstantiableJdbcTableConfig executions() {
        return new InstantiableJdbcTableConfig("executions", Execution.class, "executions");
    }

    @Bean
    @Named("triggers")
    public InstantiableJdbcTableConfig triggers() {
        return new InstantiableJdbcTableConfig("triggers", TriggerState.class, "triggers");
    }

    @Bean
    @Named("logs")
    public InstantiableJdbcTableConfig logs() {
        return new InstantiableJdbcTableConfig("logs", LogEntry.class, "logs");
    }

    @Bean
    @Named("metrics")
    public InstantiableJdbcTableConfig metrics() {
        return new InstantiableJdbcTableConfig("metrics", MetricEntry.class, "metrics");
    }

    @Bean
    @Named("multipleconditions")
    public InstantiableJdbcTableConfig multipleConditions() {
        return new InstantiableJdbcTableConfig("multipleconditions", MultipleConditionWindow.class, "multipleconditions");
    }

    @Bean
    @Named("executionstatistics")
    public InstantiableJdbcTableConfig executionStatistics() {
        return new InstantiableJdbcTableConfig("executionstatistics", ExecutionStatistic.class, "execution_statistics");
    }

    @Bean
    @Named("executordelayed")
    public InstantiableJdbcTableConfig executorDelayed() {
        return new InstantiableJdbcTableConfig("executordelayed", ExecutionDelay.class, "executordelayed");
    }

    @Bean
    @Named("settings")
    public InstantiableJdbcTableConfig settings() {
        return new InstantiableJdbcTableConfig("settings", Setting.class, "settings");
    }

    @Bean
    @Named("flowtopologies")
    public InstantiableJdbcTableConfig flowTopologies() {
        return new InstantiableJdbcTableConfig("flowtopologies", FlowTopology.class, "flow_topologies");
    }

    @Bean
    @Named("serviceinstance")
    public InstantiableJdbcTableConfig serviceInstance() {
        return new InstantiableJdbcTableConfig("serviceinstance", ServiceInstance.class, "service_instance");
    }

    @Bean
    @Named("workerjobrunning")
    public InstantiableJdbcTableConfig workerJobRunning() {
        return new InstantiableJdbcTableConfig("workerjobrunning", WorkerJobRunning.class, "worker_job_running");
    }

    @Bean
    @Named("executionqueued")
    public InstantiableJdbcTableConfig executionQueued() {
        return new InstantiableJdbcTableConfig("executionqueued", ExecutionQueued.class, "execution_queued");
    }

    @Bean
    @Named("slamonitor")
    public InstantiableJdbcTableConfig slaMonitor() {
        return new InstantiableJdbcTableConfig("slamonitor", SLAMonitor.class, "sla_monitor");
    }

    @Bean
    @Named("concurrencylimit")
    public InstantiableJdbcTableConfig concurrencyLimit() {
        return new InstantiableJdbcTableConfig("concurrencylimit", ConcurrencyLimit.class, "concurrency_limit");
    }

    @Bean
    @Named("kvmetadata")
    public InstantiableJdbcTableConfig kvMetadata() {
        return new InstantiableJdbcTableConfig("kvmetadata", PersistedKvMetadata.class, "kv_metadata");
    }

    @Bean
    @Named("namespacefilemetadata")
    public InstantiableJdbcTableConfig namespaceFileMetadata() {
        return new InstantiableJdbcTableConfig("namespacefilemetadata", NamespaceFileMetadata.class, "namespace_file_metadata");
    }

    @Bean
    @Named("locks")
    public InstantiableJdbcTableConfig locks() {
        return new InstantiableJdbcTableConfig("locks", Lock.class, "locks");
    }

    @Bean
    @Named("taskoutputs")
    public InstantiableJdbcTableConfig outputs() {
        return new InstantiableJdbcTableConfig("taskoutputs", TaskOutput.class, "task_outputs");
    }

    @Bean
    @Named("checkpoints")
    public InstantiableJdbcTableConfig checkpoints() {
        return new InstantiableJdbcTableConfig("checkpoints", Checkpoint.class, "checkpoints");
    }

    @Bean
    @Named("executionoutputs")
    public InstantiableJdbcTableConfig executionOutputs() {
        return new InstantiableJdbcTableConfig("executionoutputs", ExecutionOutput.class, "execution_outputs");
    }

    @Bean
    @Named("mcp")
    public InstantiableJdbcTableConfig mcp() {
        return new InstantiableJdbcTableConfig("mcp", McpServer.class, "mcp");
    }

    @Bean
    @Named("mcpsession")
    public InstantiableJdbcTableConfig mcpSession() {
        return new InstantiableJdbcTableConfig("mcpsession", McpSession.class, "mcp_session");
    }

    @Bean
    @Named("aiusage")
    public InstantiableJdbcTableConfig aiUsage() {
        return new InstantiableJdbcTableConfig("aiusage", AiUsage.class, "ai_usage");
    }

    @Bean
    @Named("eventwaiters")
    public InstantiableJdbcTableConfig eventWaiters() {
        return new InstantiableJdbcTableConfig("eventwaiters", EventWaiter.class, "event_waiters");
    }

    @Bean
    @Named("agentthread")
    public InstantiableJdbcTableConfig agentThread() {
        return new InstantiableJdbcTableConfig("agentthread", AgentThread.class, "ai_agent_thread");
    }

    @Bean
    @Named("agentmessage")
    public InstantiableJdbcTableConfig agentMessage() {
        return new InstantiableJdbcTableConfig("agentmessage", AgentMessage.class, "ai_agent_message");
    }

    @Bean
    @Named("notifications")
    public InstantiableJdbcTableConfig notifications() {
        return new InstantiableJdbcTableConfig("notifications", Notification.class, "notifications");
    }

    @Bean
    @Named("notification_items")
    public InstantiableJdbcTableConfig notificationItems() {
        return new InstantiableJdbcTableConfig("notification_items", NotificationItem.class, "notification_items");
    }

    @Bean
    @Named("searchabledata")
    public InstantiableJdbcTableConfig searchableOutputs() {
        return new InstantiableJdbcTableConfig("searchabledata", SearchableData.class, "searchable_data");
    }

    public static class InstantiableJdbcTableConfig extends JdbcTableConfig {
        public InstantiableJdbcTableConfig(String name, @Nullable Class<?> cls, String table) {
            super(name, cls, table);
        }
    }
}
