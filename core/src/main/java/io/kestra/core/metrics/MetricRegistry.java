package io.kestra.core.metrics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.apache.commons.lang3.ArrayUtils;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKilled;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.TriggerEvaluationResult;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.runners.SubflowExecutionResult;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.core.runners.WorkerTrigger;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.worker.WorkerGroups;
import io.kestra.core.worker.WorkerQueues;

import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.search.Search;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
public class MetricRegistry {
    public static final String METRIC_WORKER_JOB_THREAD_COUNT = "worker.job.thread";
    public static final String METRIC_WORKER_JOB_THREAD_COUNT_DESCRIPTION = "The number of worker threads";
    public static final String METRIC_WORKER_MAX_CONCURRENCY = "worker.max.concurrency";
    public static final String METRIC_WORKER_MAX_CONCURRENCY_DESCRIPTION = "Maximum number of in-flight jobs the worker can hold (threads currently executing + jobs pending in the buffer)";
    public static final String METRIC_WORKER_RUNNING_COUNT = "worker.running.count";
    public static final String METRIC_WORKER_RUNNING_COUNT_DESCRIPTION = "The number of tasks currently running inside the Worker";
    public static final String METRIC_WORKER_ABANDONED_COUNT = "worker.abandoned.count";
    public static final String METRIC_WORKER_ABANDONED_COUNT_DESCRIPTION = "The number of jobs the Worker stopped waiting for that are still holding a Worker thread";
    public static final String METRIC_WORKER_PENDING_COUNT = "worker.pending.count";
    public static final String METRIC_WORKER_PENDING_COUNT_DESCRIPTION = "The number of tasks currently pending for a runnable thread inside the Worker";
    public static final String METRIC_WORKER_QUEUED_DURATION = "worker.queued.duration";
    public static final String METRIC_WORKER_QUEUED_DURATION_DESCRIPTION = "Task queued duration inside the Worker";
    public static final String METRIC_WORKER_STARTED_COUNT = "worker.started.count";
    public static final String METRIC_WORKER_STARTED_COUNT_DESCRIPTION = "The total number of tasks started by the Worker";
    public static final String METRIC_WORKER_TIMEOUT_COUNT = "worker.timeout.count";
    public static final String METRIC_WORKER_TIMEOUT_COUNT_DESCRIPTION = "The total number of tasks that timeout inside the Worker";
    public static final String METRIC_WORKER_ENDED_COUNT = "worker.ended.count";
    public static final String METRIC_WORKER_ENDED_COUNT_DESCRIPTION = "The total number of tasks ended by the Worker";
    public static final String METRIC_WORKER_TASKS_RATE = "worker.tasks.rate";
    public static final String METRIC_WORKER_TASKS_RATE_DESCRIPTION = "The smoothed rate of tasks completed by the Worker, in tasks per second";
    public static final String METRIC_WORKER_TASKS_RUNNING_COUNT = "worker.tasks.running.count";
    public static final String METRIC_WORKER_TASKS_RUNNING_COUNT_DESCRIPTION = "The number of tasks currently evaluating inside the Worker";
    public static final String METRIC_WORKER_ENDED_DURATION = "worker.ended.duration";
    public static final String METRIC_WORKER_ENDED_DURATION_DESCRIPTION = "Task run duration inside the Worker";
    public static final String METRIC_WORKER_TASK_DURATION = "worker.task.duration";
    public static final String METRIC_WORKER_TASK_DURATION_DESCRIPTION = "Time spent by the Worker processing a task attempt, from the moment it picks the task up, excluding queue time";
    public static final String METRIC_WORKER_TRIGGER_DURATION = "worker.trigger.duration";
    public static final String METRIC_WORKER_TRIGGER_DURATION_DESCRIPTION = "Trigger evaluation duration inside the Worker";
    public static final String METRIC_WORKER_TRIGGER_RUNNING_COUNT = "worker.trigger.running.count";
    public static final String METRIC_WORKER_TRIGGER_RUNNING_COUNT_DESCRIPTION = "The number of triggers currently evaluating inside the Worker";
    public static final String METRIC_WORKER_TRIGGER_STARTED_COUNT = "worker.trigger.started.count";
    public static final String METRIC_WORKER_TRIGGER_STARTED_COUNT_DESCRIPTION = "The total number of trigger evaluations started by the Worker";
    public static final String METRIC_WORKER_TRIGGER_ENDED_COUNT = "worker.trigger.ended.count";
    public static final String METRIC_WORKER_TRIGGER_ENDED_COUNT_DESCRIPTION = "The total number of trigger evaluations ended by the Worker";
    public static final String METRIC_WORKER_TRIGGER_ERROR_COUNT = "worker.trigger.error.count";
    public static final String METRIC_WORKER_TRIGGER_ERROR_COUNT_DESCRIPTION = "The total number of trigger evaluations that failed inside the Worker";
    public static final String METRIC_WORKER_TRIGGER_EXECUTION_COUNT = "worker.trigger.execution.count";
    public static final String METRIC_WORKER_TRIGGER_EXECUTION_COUNT_DESCRIPTION = "The total number of triggers evaluated by the Worker";
    public static final String METRIC_WORKER_KILLED_COUNT = "worker.killed.count";
    public static final String METRIC_WORKER_KILLED_COUNT_DESCRIPTION = "The total number of executions killed events received the Worker";
    public static final String METRIC_WORKER_STREAM_RECONNECT_COUNT = "worker.stream.reconnect.count";
    public static final String METRIC_WORKER_STREAM_RECONNECT_COUNT_DESCRIPTION = "The total number of times the Worker opened a new job stream to the controller after losing the previous one";

    // Controller (WorkerJobDispatcher) metrics
    public static final String METRIC_CONTROLLER_WORKER_ACTIVE = "controller.worker.active";
    public static final String METRIC_CONTROLLER_WORKER_ACTIVE_DESCRIPTION = "The number of active workers in a worker queue";
    public static final String METRIC_CONTROLLER_PERMITS_AVAILABLE = "controller.permits.available";
    public static final String METRIC_CONTROLLER_PERMITS_AVAILABLE_DESCRIPTION = "The total available permits (remaining capacity) in a worker queue";
    public static final String METRIC_CONTROLLER_JOB_INFLIGHT = "controller.job.inflight";
    public static final String METRIC_CONTROLLER_JOB_INFLIGHT_DESCRIPTION = "The number of in-flight jobs in a worker queue";
    public static final String METRIC_CONTROLLER_WORKER_ACTIVE_ALL = "controller.worker.active.all";
    public static final String METRIC_CONTROLLER_WORKER_ACTIVE_ALL_DESCRIPTION = "The number of active workers across all worker queues";
    public static final String METRIC_CONTROLLER_PERMITS_AVAILABLE_ALL = "controller.permits.available.all";
    public static final String METRIC_CONTROLLER_PERMITS_AVAILABLE_ALL_DESCRIPTION = "The total available permits across all worker queues";
    public static final String METRIC_CONTROLLER_JOB_DISPATCHED_TOTAL = "controller.job.dispatched.total";
    public static final String METRIC_CONTROLLER_JOB_DISPATCHED_TOTAL_DESCRIPTION = "The total number of jobs dispatched to workers";
    public static final String METRIC_CONTROLLER_JOB_REQUEUED_TOTAL = "controller.job.requeued.total";
    public static final String METRIC_CONTROLLER_JOB_REQUEUED_TOTAL_DESCRIPTION = "The total number of jobs re-queued due to no worker capacity";
    public static final String METRIC_CONTROLLER_JOB_KILLED_TOTAL = "controller.job.killed.total";
    public static final String METRIC_CONTROLLER_JOB_KILLED_TOTAL_DESCRIPTION = "The total number of jobs skipped because the execution was killed";
    public static final String METRIC_CONTROLLER_JOB_DISPATCH_FAILED_TOTAL = "controller.job.dispatch.failed.total";
    public static final String METRIC_CONTROLLER_JOB_DISPATCH_FAILED_TOTAL_DESCRIPTION = "The total number of job dispatch failures";
    public static final String METRIC_CONTROLLER_JOB_RESUBMITTED_TOTAL = "controller.job.resubmitted.total";
    public static final String METRIC_CONTROLLER_JOB_RESUBMITTED_TOTAL_DESCRIPTION = "The total number of jobs resubmitted because the worker they were sent to never received them";
    public static final String METRIC_CONTROLLER_WORKER_REGISTERED_TOTAL = "controller.worker.registered.total";
    public static final String METRIC_CONTROLLER_WORKER_REGISTERED_TOTAL_DESCRIPTION = "The total number of (worker, worker queue) subscription registrations; a worker subscribed to N queues bumps this counter N times";
    public static final String METRIC_CONTROLLER_WORKER_UNREGISTERED_TOTAL = "controller.worker.unregistered.total";
    public static final String METRIC_CONTROLLER_WORKER_UNREGISTERED_TOTAL_DESCRIPTION = "The total number of (worker, worker queue) subscription removals; a worker disconnected from N queues bumps this counter N times";
    public static final String METRIC_CONTROLLER_SUBSCRIPTION_PAUSED_TOTAL = "controller.subscription.paused.total";
    public static final String METRIC_CONTROLLER_SUBSCRIPTION_PAUSED_TOTAL_DESCRIPTION = "The total number of queue subscription pauses";
    public static final String METRIC_CONTROLLER_SUBSCRIPTION_RESUMED_TOTAL = "controller.subscription.resumed.total";
    public static final String METRIC_CONTROLLER_SUBSCRIPTION_RESUMED_TOTAL_DESCRIPTION = "The total number of queue subscription resumes";
    public static final String METRIC_CONTROLLER_CAPACITY_SUBSCRIPTION_ALLOCATED = "controller.capacity.subscription.allocated";
    public static final String METRIC_CONTROLLER_CAPACITY_SUBSCRIPTION_ALLOCATED_DESCRIPTION = "Reserved slots allocated to a worker queue subscription, aggregated across workers in the worker group";
    public static final String METRIC_CONTROLLER_CAPACITY_SUBSCRIPTION_USED = "controller.capacity.subscription.used";
    public static final String METRIC_CONTROLLER_CAPACITY_SUBSCRIPTION_USED_DESCRIPTION = "Reserved slots currently used by a worker queue subscription, aggregated across workers in the worker group";
    public static final String METRIC_CONTROLLER_CAPACITY_SHARED_ALLOCATED = "controller.capacity.shared.allocated";
    public static final String METRIC_CONTROLLER_CAPACITY_SHARED_ALLOCATED_DESCRIPTION = "Shared (unreserved) slots allocated, aggregated across workers in the worker group";
    public static final String METRIC_CONTROLLER_CAPACITY_SHARED_USED = "controller.capacity.shared.used";
    public static final String METRIC_CONTROLLER_CAPACITY_SHARED_USED_DESCRIPTION = "Shared (unreserved) slots currently used, aggregated across workers in the worker group";
    public static final String METRIC_CONTROLLER_WORKER_GROUP_JOB_INFLIGHT = "controller.worker.group.job.inflight";
    public static final String METRIC_CONTROLLER_WORKER_GROUP_JOB_INFLIGHT_DESCRIPTION = "The number of in-flight jobs being processed by workers in a worker group";

    public static final String METRIC_EXECUTOR_THREAD_COUNT = "executor.thread.count";
    public static final String METRIC_EXECUTOR_THREAD_COUNT_DESCRIPTION = "The number of executor threads";
    public static final String METRIC_EXECUTOR_TASKRUN_CREATED_COUNT = "executor.taskrun.created.count";
    public static final String METRIC_EXECUTOR_TASKRUN_CREATED_COUNT_DESCRIPTION = "The total number of tasks created by the Executor";
    public static final String METRIC_EXECUTOR_TASKRUN_ENDED_COUNT = "executor.taskrun.ended.count";
    public static final String METRIC_EXECUTOR_TASKRUN_ENDED_COUNT_DESCRIPTION = "The total number of tasks ended by the Executor";
    public static final String METRIC_EXECUTOR_TASKRUN_ENDED_DURATION = "executor.taskrun.ended.duration";
    public static final String METRIC_EXECUTOR_TASKRUN_ENDED_DURATION_DESCRIPTION = "Task duration inside the Executor";
    public static final String METRIC_EXECUTOR_FLOWABLE_EXECUTION_COUNT = "executor.flowable.execution.count";
    public static final String METRIC_EXECUTOR_FLOWABLE_EXECUTION_COUNT_DESCRIPTION = "The total number of flowable tasks executed by the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_STARTED_COUNT = "executor.execution.started.count";
    public static final String METRIC_EXECUTOR_EXECUTION_STARTED_COUNT_DESCRIPTION = "The total number of executions started by the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_END_COUNT = "executor.execution.end.count";
    public static final String METRIC_EXECUTOR_EXECUTION_END_COUNT_DESCRIPTION = "The total number of executions ended by the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_DURATION = "executor.execution.duration";
    public static final String METRIC_EXECUTOR_EXECUTION_DURATION_DESCRIPTION = "Execution duration inside the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_MESSAGE_PROCESS_DURATION = "executor.execution.message.process";
    public static final String METRIC_EXECUTOR_EXECUTION_MESSAGE_PROCESS_DURATION_DESCRIPTION = "Duration of a single execution message processed by the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_COMMAND_LATENCY = "executor.execution.command.latency";
    public static final String METRIC_EXECUTOR_EXECUTION_COMMAND_LATENCY_DESCRIPTION = "Time between an execution command being sent and the Executor starting to process it";
    public static final String METRIC_EXECUTOR_EXECUTION_COMMAND_PROCESS_DURATION = "executor.execution.command.process.duration";
    public static final String METRIC_EXECUTOR_EXECUTION_COMMAND_PROCESS_DURATION_DESCRIPTION = "Duration of a single execution command processed by the Executor";
    public static final String METRIC_EXECUTOR_KILLED_COUNT = "executor.killed.count";
    public static final String METRIC_EXECUTOR_KILLED_COUNT_DESCRIPTION = "The total number of executions killed events received the Executor";
    public static final String METRIC_EXECUTOR_SLA_EXPIRED_COUNT = "executor.sla.expired.count";
    public static final String METRIC_EXECUTOR_SLA_EXPIRED_COUNT_DESCRIPTION = "The total number of expired SLA (i.e. executions with SLA of type MAX_DURATION or AVG_DURATION that took longer than the SLA) evaluated by the Executor";
    public static final String METRIC_EXECUTOR_SLA_VIOLATION_COUNT = "executor.sla.violation.count";
    public static final String METRIC_EXECUTOR_SLA_VIOLATION_COUNT_DESCRIPTION = "The total number of SLA violations evaluated by the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_DELAY_CREATED_COUNT = "executor.execution.delay.created.count";
    public static final String METRIC_EXECUTOR_EXECUTION_DELAY_CREATED_COUNT_DESCRIPTION = "The total number of execution delays created by the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_DELAY_ENDED_COUNT = "executor.execution.delay.ended.count";
    public static final String METRIC_EXECUTOR_EXECUTION_DELAY_ENDED_COUNT_DESCRIPTION = "The total number of execution delays ended (resumed) by the Executor";
    public static final String METRIC_EXECUTOR_WORKER_JOB_RESUBMIT_COUNT = "executor.worker.job.resubmit.count";
    public static final String METRIC_EXECUTOR_WORKER_JOB_RESUBMIT_COUNT_DESCRIPTION = "The total number of worker jobs resubmitted to the Worker by the Executor";
    public static final String METRIC_EXECUTOR_WORKER_JOB_ORPHAN_COUNT = "executor.worker.job.orphan.count";
    public static final String METRIC_EXECUTOR_WORKER_JOB_ORPHAN_COUNT_DESCRIPTION = "The total number of running worker jobs reclaimed by the Executor from a worker that left the cluster";
    public static final String METRIC_EXECUTOR_EXECUTION_QUEUED_COUNT = "executor.execution.queued.count";
    public static final String METRIC_EXECUTOR_EXECUTION_QUEUED_COUNT_DESCRIPTION = "The total number of executions queued by the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_POPPED_COUNT = "executor.execution.popped.count";
    public static final String METRIC_EXECUTOR_EXECUTION_POPPED_COUNT_DESCRIPTION = "The total number of executions popped by the Executor";
    public static final String METRIC_EXECUTOR_FLOW_TRIGGER_PROCESSING_DURATION = "executor.processing.flow.trigger.duration";
    public static final String METRIC_EXECUTOR_FLOW_TRIGGER_PROCESSING_DURATION_DESCRIPTION = "Flow trigger processing duration inside the Executor";
    public static final String METRIC_EXECUTOR_SLA_MONITOR_LOOP_DURATION = "executor.loop.sla.duration";
    public static final String METRIC_EXECUTOR_SLA_MONITOR_LOOP_DURATION_DESCRIPTION = "SLA monitor loop duration inside the Executor";
    public static final String METRIC_EXECUTOR_EXECUTION_DELAY_LOOP_DURATION = "executor.loop.delay.duration";
    public static final String METRIC_EXECUTOR_EXECUTION_DELAY_LOOP_DURATION_DESCRIPTION = "Execution delay loop duration inside the Executor";
    public static final String METRIC_EXECUTOR_MULTIPLE_CONDITION_PURGE_LOOP_DURATION = "executor.loop.multiple-condition-purge.duration";
    public static final String METRIC_EXECUTOR_MULTIPLE_CONDITION_PURGE_LOOP_DURATION_DESCRIPTION = "Multiple condition window purge loop duration inside the Executor";
    public static final String METRIC_EXECUTOR_QUOTA_EXCEEDED_COUNT = "executor.quota.exceeded.total";
    public static final String METRIC_EXECUTOR_QUOTA_EXCEEDED_COUNT_DESCRIPTION = "The total number of exceeded quotas evaluated by the Executor";

    public static final String METRIC_INDEXER_REQUEST_COUNT = "indexer.request.count";
    public static final String METRIC_INDEXER_REQUEST_COUNT_DESCRIPTION = "Total number of batches of records received by the Indexer";
    public static final String METRIC_INDEXER_REQUEST_DURATION = "indexer.request.duration";
    public static final String METRIC_INDEXER_REQUEST_DURATION_DESCRIPTION = "Batch of records duration inside the Indexer";
    public static final String METRIC_INDEXER_MESSAGE_IN_COUNT = "indexer.message.in.count";
    public static final String METRIC_INDEXER_MESSAGE_IN_COUNT_DESCRIPTION = "Total number of records received by the Indexer";
    public static final String METRIC_INDEXER_MESSAGE_OUT_COUNT = "indexer.message.out.count";
    public static final String METRIC_INDEXER_MESSAGE_OUT_COUNT_DESCRIPTION = "Total number of records indexed by the Indexer";

    public static final String METRIC_SCHEDULER_LOOP_COUNT = "scheduler.loop.count";
    public static final String METRIC_SCHEDULER_LOOP_COUNT_DESCRIPTION = "Total number of evaluation loops executed by the Scheduler";
    public static final String METRIC_SCHEDULER_TRIGGER_EVALUATION_DURATION = "scheduler.trigger.evaluation.duration";
    public static final String METRIC_SCHEDULER_TRIGGER_EVALUATION_DURATION_DESCRIPTION = "Trigger evaluation duration for trigger executed inside the Scheduler (Schedulable triggers)";
    public static final String METRIC_SCHEDULER_TRIGGER_COUNT = "scheduler.trigger.count";
    public static final String METRIC_SCHEDULER_TRIGGER_COUNT_DESCRIPTION = "Total number of executions triggered by the Scheduler";
    public static final String METRIC_SCHEDULER_TRIGGER_DELAY_DURATION = "scheduler.trigger.delay.duration";
    public static final String METRIC_SCHEDULER_TRIGGER_DELAY_DURATION_DESCRIPTION = "Trigger delay duration inside the Scheduler";
    public static final String METRIC_SCHEDULER_EVALUATE_COUNT = "scheduler.evaluate.count";
    public static final String METRIC_SCHEDULER_EVALUATE_COUNT_DESCRIPTION = "Total number of triggers evaluated by the Scheduler";
    public static final String METRIC_SCHEDULER_EXECUTION_LOCK_DURATION = "scheduler.execution.lock.duration";
    public static final String METRIC_SCHEDULER_EXECUTION_LOCK_DURATION_DESCRIPTION = "Trigger lock duration waiting for an execution to be terminated";
    public static final String METRIC_SCHEDULER_EXECUTION_MISSING_DURATION = "scheduler.execution.missing.duration";
    public static final String METRIC_SCHEDULER_EXECUTION_MISSING_DURATION_DESCRIPTION = "Missing execution duration inside the Scheduler. A missing execution is an execution that was triggered by the Scheduler but not yet started by the Executor";
    public static final String METRIC_SCHEDULER_EXECUTION_TERMINATED_RELEASED_COUNT = "scheduler.execution.terminated.released.count";
    public static final String METRIC_SCHEDULER_EXECUTION_TERMINATED_RELEASED_COUNT_DESCRIPTION = "Total number of trigger locks released by the Scheduler because the locking execution terminated without the trigger being reset";
    public static final String METRIC_SCHEDULER_EVALUATION_LOOP_DURATION = "scheduler.evaluation.loop.duration";
    public static final String METRIC_SCHEDULER_EVALUATION_LOOP_DURATION_DESCRIPTION = "Trigger evaluation loop duration inside the Scheduler";
    public static final String METRIC_SCHEDULER_EVENTLOOP_THREAD_MAX = "scheduler.eventloop.thread.max";
    public static final String METRIC_SCHEDULER_EVENTLOOP_THREAD_MAX_DESCRIPTION = "The maximum number of event-loop threads.";
    public static final String METRIC_SCHEDULER_EVENTLOOP_TICK_DURATION = "scheduler.eventloop.tick.duration";
    public static final String METRIC_SCHEDULER_EVENTLOOP_TICK_DURATION_DESCRIPTION = "The duration of a single event-loop tick.";
    public static final String METRIC_SCHEDULER_EVENTLOOP_EVENT_RECEIVED_TOTAL = "scheduler.eventloop.event.received.total";
    public static final String METRIC_SCHEDULER_EVENTLOOP_EVENT_RECEIVED_TOTAL_DESCRIPTION = "The total number of events received by the event-loop.";
    public static final String METRIC_SCHEDULER_EVENTLOOP_EVENT_PROCESS_DURATION = "scheduler.eventloop.event.process.duration";
    public static final String METRIC_SCHEDULER_EVENTLOOP_EVENT_PROCESS_DURATION_DESCRIPTION = "The duration spent processing individual events within the event-loop.";
    public static final String METRIC_SCHEDULER_ASSIGNED_VNODES_COUNT = "scheduler.assigned.vnodes.count";
    public static final String METRIC_SCHEDULER_ASSIGNED_VNODES_COUNT_DESCRIPTION = "The number of virtual nodes assigned to the scheduler";

    public static final String METRIC_WEBSERVER_EXECUTION_RESTART_TOTAL = "webserver.execution.restart.total";
    public static final String METRIC_WEBSERVER_EXECUTION_RESTART_TOTAL_DESCRIPTION = "The total number of execution restarted from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_REPLAY_TOTAL = "webserver.execution.replay.total";
    public static final String METRIC_WEBSERVER_EXECUTION_REPLAY_TOTAL_DESCRIPTION = "The total number of execution replayed from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_PAUSE_TOTAL = "webserver.execution.pause.total";
    public static final String METRIC_WEBSERVER_EXECUTION_PAUSE_TOTAL_DESCRIPTION = "The total number of execution paused from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_RESUME_TOTAL = "webserver.execution.resume.total";
    public static final String METRIC_WEBSERVER_EXECUTION_RESUME_TOTAL_DESCRIPTION = "The total number of execution resumed from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_RESUME_FROM_BREAKPOINT_TOTAL = "webserver.execution.resumefrombreakpoint.total";
    public static final String METRIC_WEBSERVER_EXECUTION_RESUME_FROM_BREAKPOINT_TOTAL_DESCRIPTION = "The total number of execution resumed from a breakpoint from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_FORCE_RUN_TOTAL = "webserver.execution.forcerun.total";
    public static final String METRIC_WEBSERVER_EXECUTION_FORCE_RUN_TOTAL_DESCRIPTION = "The total number of execution force run from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_RESCHEDULE_TOTAL = "webserver.execution.reschedule.total";
    public static final String METRIC_WEBSERVER_EXECUTION_RESCHEDULE_TOTAL_DESCRIPTION = "The total number of execution rescheduled from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_KILL_TOTAL = "webserver.execution.kill.total";
    public static final String METRIC_WEBSERVER_EXECUTION_KILL_TOTAL_DESCRIPTION = "The total number of execution kill from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_CHANGE_STATUS_TOTAL = "webserver.execution.changestatus.total";
    public static final String METRIC_WEBSERVER_EXECUTION_CHANGE_STATUS_TOTAL_DESCRIPTION = "The total number of execution changed status from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_UPDATE_LABELS_TOTAL = "webserver.execution.updatelabels.total";
    public static final String METRIC_WEBSERVER_EXECUTION_UPDATE_LABELS_TOTAL_DESCRIPTION = "The total number of execution updated labels from the API.";
    public static final String METRIC_WEBSERVER_EXECUTION_UNQUEUE_TOTAL = "webserver.execution.unqueue.total";
    public static final String METRIC_WEBSERVER_EXECUTION_UNQUEUE_TOTAL_DESCRIPTION = "The total number of execution unqueued from the API.";
    public static final String METRIC_WEBSERVER_TASKRUN_CHANGE_STATE_TOTAL = "webserver.taskrun.changestate.total";
    public static final String METRIC_WEBSERVER_TASKRUN_CHANGE_STATE_TOTAL_DESCRIPTION = "The total number of taskrun changed state from the API.";

    public static final String METRIC_MAINTENANCE_ENTER_COUNT = "server.maintenance.enter.count";
    public static final String METRIC_MAINTENANCE_ENTER_COUNT_DESCRIPTION = "The total number of times maintenance mode was entered";
    public static final String METRIC_MAINTENANCE_EXIT_COUNT = "server.maintenance.exit.count";
    public static final String METRIC_MAINTENANCE_EXIT_COUNT_DESCRIPTION = "The total number of times maintenance mode was exited";

    public static final String METRIC_JDBC_QUERY_DURATION = "jdbc.query.duration";
    public static final String METRIC_JDBC_QUERY_DURATION_DESCRIPTION = "Duration of database queries, including row fetch, tagged with sanitized SQL (IN-lists collapsed, identifiers and sort columns redacted). Only queries above the 'kestra.jdbc.metrics.query-duration-threshold-ms' threshold (default 10ms) are monitored";

    public static final String METRIC_JDBC_EXECUTION_STATISTICS_COMPACTOR_DURATION = "jdbc.execution-statistics.compactor.duration";
    public static final String METRIC_JDBC_EXECUTION_STATISTICS_COMPACTOR_DURATION_DESCRIPTION = "Duration of a single execution statistics compaction run";

    public static final String METRIC_QUEUE_MESSAGE_BIG_TOTAL = "queue.message.big.total";
    public static final String METRIC_QUEUE_MESSAGE_BIG_TOTAL_DESCRIPTION = "Total number of big messages";
    public static final String METRIC_QUEUE_MESSAGE_EMITTED_TOTAL = "queue.message.emitted.total";
    public static final String METRIC_QUEUE_MESSAGE_EMITTED_TOTAL_DESCRIPTION = "Total number of emitted messages";
    public static final String METRIC_QUEUE_CONSUME_DURATION = "queue.consume.duration";
    public static final String METRIC_QUEUE_CONSUME_DURATION_DESCRIPTION = "Queue message consumer duration for each message";
    public static final String METRIC_QUEUE_CONSUME_BATCH_DURATION = "queue.consume.batch.duration";
    public static final String METRIC_QUEUE_CONSUME_BATCH_DURATION_DESCRIPTION = "Queue message consumer duration for a batch of messages";
    public static final String METRIC_QUEUE_MESSAGE_LAG = "queue.message.lag";
    public static final String METRIC_QUEUE_MESSAGE_LAG_DESCRIPTION = "Number of messages in the queue that are not yet consumed";
    public static final String METRIC_QUEUE_SUBSCRIBERS_ACTIVE = "queue.subscribers.active";
    public static final String METRIC_QUEUE_SUBSCRIBERS_ACTIVE_DESCRIPTION = "Number of active queue subscribers";
    public static final String METRIC_QUEUE_SUBSCRIBERS_PAUSED_TOTAL = "queue.subscribers.paused.total";
    public static final String METRIC_QUEUE_SUBSCRIBERS_PAUSED_TOTAL_DESCRIPTION = "The total number of queue subscribers pause operations";
    public static final String METRIC_QUEUE_SUBSCRIBERS_RESUMED_TOTAL = "queue.subscribers.resumed.total";
    public static final String METRIC_QUEUE_SUBSCRIBERS_RESUMED_TOTAL_DESCRIPTION = "The total number of queue subscribers resume operations";
    public static final String METRIC_SSE_CONNECTIONS_ACTIVE = "sse.connections.active";
    public static final String METRIC_SSE_CONNECTIONS_ACTIVE_DESCRIPTION = "Number of currently-open Server-Sent Events (SSE) follow connections";
    public static final String METRIC_SSE_CONNECTIONS_OPENED_TOTAL = "sse.connections.opened.total";
    public static final String METRIC_SSE_CONNECTIONS_OPENED_TOTAL_DESCRIPTION = "The total number of Server-Sent Events (SSE) follow connections opened";

    // AI Copilot usage metrics
    public static final String METRIC_AI_MODEL_CALL_TOTAL = "ai.model.call.total";
    public static final String METRIC_AI_MODEL_CALL_TOTAL_DESCRIPTION = "The total number of AI model calls the Copilot made";
    public static final String METRIC_AI_TOKEN_PROMPT_TOTAL = "ai.token.prompt.total";
    public static final String METRIC_AI_TOKEN_PROMPT_TOTAL_DESCRIPTION = "The total number of prompt tokens the Copilot consumed, inclusive of the cached share";
    public static final String METRIC_AI_TOKEN_PROMPT_CACHED_TOTAL = "ai.token.prompt.cached.total";
    public static final String METRIC_AI_TOKEN_PROMPT_CACHED_TOTAL_DESCRIPTION = "The cached share of the prompt tokens the Copilot consumed, which bills at a fraction of the cold rate";
    public static final String METRIC_AI_TOKEN_COMPLETION_TOTAL = "ai.token.completion.total";
    public static final String METRIC_AI_TOKEN_COMPLETION_TOTAL_DESCRIPTION = "The total number of generated tokens produced for the Copilot, excluding thinking tokens";
    public static final String METRIC_AI_TOKEN_THOUGHT_TOTAL = "ai.token.thought.total";
    public static final String METRIC_AI_TOKEN_THOUGHT_TOTAL_DESCRIPTION = "The total number of thinking tokens produced for the Copilot, which bill at the output rate";
    public static final String METRIC_AI_USAGE_RECORD_FAILED_TOTAL = "ai.usage.record.failed.total";
    public static final String METRIC_AI_USAGE_RECORD_FAILED_TOTAL_DESCRIPTION = "The total number of AI model calls whose usage could not be stored, and which therefore undercount spend";
    public static final String METRIC_AI_USAGE_REFUSED_TOTAL = "ai.usage.refused.total";
    public static final String METRIC_AI_USAGE_REFUSED_TOTAL_DESCRIPTION = "The total number of Copilot turns stopped because an AI provider reached its usage limit";
    public static final String METRIC_AI_USAGE_WEIGHT = "ai.usage.weight";
    public static final String METRIC_AI_USAGE_WEIGHT_DESCRIPTION = "Weighted tokens spent installation-wide against an AI provider's ceiling in the current window";
    public static final String METRIC_AI_USAGE_WEIGHT_LIMIT = "ai.usage.weight.limit";
    public static final String METRIC_AI_USAGE_WEIGHT_LIMIT_DESCRIPTION = "The installation-wide ceiling, in weighted tokens, an AI provider is held to per window";
    public static final String METRIC_AI_USAGE_REMAINING_RATIO = "ai.usage.remaining.ratio";
    public static final String METRIC_AI_USAGE_REMAINING_RATIO_DESCRIPTION = "Share of an AI provider's allowance left on its tightest axis, as last observed";

    public static final String TAG_TASK_TYPE = "task_type";
    public static final String TAG_TRIGGER_TYPE = "trigger_type";
    public static final String TAG_FLOW_ID = "flow_id";
    public static final String TAG_NAMESPACE_ID = "namespace_id";
    public static final String TAG_STATE = "state";
    public static final String TAG_ATTEMPT_COUNT = "attempt_count";
    public static final String TAG_WORKER_GROUP = "worker_group";
    public static final String TAG_WORKER_QUEUE = "worker_queue";
    public static final String TAG_REASON = "reason";
    public static final String TAG_QUEUE_NAME = "queue_name";
    public static final String TAG_SSE_TYPE = "sse_type";
    public static final String TAG_AI_PROVIDER_ID = "ai_provider_id";
    public static final String TAG_AI_MODEL = "ai_model";
    public static final String TAG_AI_USAGE_AXIS = "ai_usage_axis";
    public static final String TAG_TENANT_ID = "tenant_id";
    public static final String TAG_CLASS_NAME = "class_name";
    public static final String TAG_EXECUTION_KILLED_TYPE = "execution_killed_type";
    public static final String TAG_EXECUTION_COMMAND_TYPE = "execution_command_type";
    public static final String TAG_LABEL_PREFIX = "label";
    /**
     * Sentinel value representing logical absence of label.
     * <br />
     * <a href="https://docs.micrometer.io/micrometer/reference/implementations/prometheus.html?utm_source=chatgpt.com#_limitation_on_same_name_with_different_set_of_tag_keys">
     * Micrometer - Limitation on same name with different set of tag keys
     * </a>
     */
    public static final String TAG_LABEL_PLACEHOLDER = "__none__";

    private final MeterRegistry meterRegistry;

    private final MetricConfig metricConfig;

    private final Map<GaugeKey, Map<Object, Supplier<? extends Number>>> summedGauges = new ConcurrentHashMap<>();

    public MetricRegistry(MeterRegistry meterRegistry, MetricConfig metricConfig) {
        this.meterRegistry = meterRegistry;
        this.metricConfig = metricConfig;
    }

    /**
     * Tracks a monotonically increasing value.
     *
     * @param name The base metric name
     * @param description The metric description
     * @param tags MUST be an even number of arguments representing key/value pairs of tags.
     * @return A new or existing counter.
     */
    public Counter counter(String name, String description, String... tags) {
        return Counter.builder(metricName(name))
            .description(description)
            .tags(tags)
            .register(this.meterRegistry);
    }

    /**
     * Register a gauge that reports the value of the {@link Number}.
     *
     * @param name Name of the gauge being registered.
     * @param description The metric description
     * @param number Thread-safe implementation of {@link Number} used to access the value.
     * @param tags Sequence of dimensions for breaking down the name.
     * @param <T> The type of the number from which the gauge value is extracted.
     * @return The number that was passed in so the registration can be done as part of an assignment
     *         statement.
     */
    public <T extends Number> T gauge(String name, String description, T number, String... tags) {
        register(name, description, number, (Supplier<T>) () -> number, tags);
        return number;
    }

    /**
     * Register a gauge that reports the value of the {@link Number}.
     *
     * @param name Name of the gauge being registered.
     * @param description The metric description
     * @param supplier A function that yields a double value for the gauge.
     * @param tags Sequence of dimensions for breaking down the name.
     * @param <T> The type of the number from which the gauge value is extracted.
     * @return The number that was passed in so the registration can be done as part of an assignment
     *         statement.
     */
    public <T extends Number> Gauge gauge(String name, String description, Supplier<T> supplier, String... tags) {
        return register(name, description, supplier, supplier, tags);
    }

    /**
     * Gauges that become identical once the excluded tags are dropped would otherwise be silently ignored by
     * Micrometer, so they are reported as the sum of their sources.
     */
    private <T extends Number> Gauge register(String name, String description, Object source, Supplier<T> supplier, String[] tags) {
        String[] keptTags = withoutExcludedTags(metricName(name), tags);
        if (keptTags.length == tags.length) {
            return Gauge.builder(metricName(name), supplier)
                .description(description)
                .tags(tags)
                .register(this.meterRegistry);
        }

        Map<Object, Supplier<? extends Number>> sources = summedGauges.computeIfAbsent(
            new GaugeKey(metricName(name), Tags.of(keptTags)),
            key -> new ConcurrentHashMap<>()
        );
        sources.put(source, supplier);

        return Gauge.builder(metricName(name), () -> sources.values().stream().mapToDouble(s -> s.get().doubleValue()).sum())
            .description(description)
            .tags(keptTags)
            .register(this.meterRegistry);
    }

    private String[] withoutExcludedTags(String meterName, String[] tags) {
        List<String> kept = new ArrayList<>(tags.length);
        for (int i = 0; i + 1 < tags.length; i += 2) {
            if (!metricConfig.isTagExcluded(meterName, tags[i])) {
                kept.add(tags[i]);
                kept.add(tags[i + 1]);
            }
        }
        return kept.size() == tags.length ? tags : kept.toArray(String[]::new);
    }

    private record GaugeKey(String name, Tags tags) {
    }

    /**
     * Measures the time taken for short tasks and the count of these tasks.
     *
     * @param name The base metric name
     * @param description The metric description
     * @param tags MUST be an even number of arguments representing key/value pairs of tags.
     * @return A new or existing timer.
     */
    public Timer timer(String name, String description, String... tags) {
        return Timer.builder(metricName(name))
            .description(description)
            .tags(tags)
            .register(this.meterRegistry);
    }

    /**
     * Measures the distribution of samples.
     *
     * @param name The base metric name
     * @param description The metric description
     * @param tags MUST be an even number of arguments representing key/value pairs of tags.
     * @return A new or existing distribution summary.
     */
    public DistributionSummary summary(String name, String description, String... tags) {
        return DistributionSummary.builder(metricName(name))
            .description(description)
            .tags(tags)
            .register(this.meterRegistry);
    }

    /**
     * Search for an existing Meter in the meter registry
     *
     * @param name The base metric name
     */
    public Search find(String name) {
        return this.meterRegistry.find(metricName(name));
    }

    /**
     * Search for an existing Counter in the meter registry
     *
     * @param name The base metric name
     */
    public Counter findCounter(String name) {
        return this.meterRegistry.find(metricName(name)).counter();
    }

    /**
     * Search for an existing Gauge in the meter registry
     *
     * @param name The base metric name
     */
    public Gauge findGauge(String name) {
        return this.meterRegistry.find(metricName(name)).gauge();
    }

    /**
     * Search for an existing Gauges in the meter registry
     *
     * @param name The base metric name
     */
    public Collection<Gauge> findGauges(String name) {
        return this.meterRegistry.find(metricName(name)).gauges();
    }

    /**
     * Search for an existing Timer in the meter registry
     *
     * @param name The base metric name
     */
    public Timer findTimer(String name) {
        return this.meterRegistry.find(metricName(name)).timer();
    }

    /**
     * Search for an existing DistributionSummary in the meter registry
     *
     * @param name The base metric name
     */
    public DistributionSummary findDistributionSummary(String name) {
        return this.meterRegistry.find(metricName(name)).summary();
    }

    /**
     * Remove existing Meter in the meter registry
     *
     * @param meter The meter to remove
     */
    public void removeMeter(Meter meter) {
        summedGauges.remove(new GaugeKey(meter.getId().getName(), Tags.of(meter.getId().getTags())));
        meterRegistry.remove(meter);
    }

    /**
     * Return the tag with prefix from configuration
     *
     * @param name the metric to prefix
     * @return The complete metric with prefix
     */
    private String metricName(String name) {
        return (metricConfig.getPrefix() != null ? metricConfig.getPrefix() + "." : "") + name;
    }

    /**
     * Return tags for current {@link WorkerTask}.
     * We don't include current state since it will break up the values per state which make no sense.
     *
     * @param workerTask the current WorkerTask
     * @param workerGroupId the worker group id, optional
     * @return tags to apply to metrics
     */
    public String[] tags(WorkerTask workerTask, String workerGroupId, String... tags) {
        var baseTags = ArrayUtils.addAll(
            ArrayUtils.addAll(
                this.tags(workerTask.getTask()),
                tags
            ),
            TAG_NAMESPACE_ID, workerTask.getTaskRun().getNamespace(),
            TAG_FLOW_ID, workerTask.getTaskRun().getFlowId(),
            TAG_ATTEMPT_COUNT, String.valueOf(workerTask.getTaskRun().attemptNumber() + 1)
        );
        baseTags = ArrayUtils.addAll(baseTags, TAG_WORKER_GROUP, WorkerGroups.normalize(workerGroupId));
        return workerTask.getTaskRun().getTenantId() == null ? baseTags : ArrayUtils.addAll(baseTags, TAG_TENANT_ID, workerTask.getTaskRun().getTenantId());
    }

    /**
     * Return tags for current {@link WorkerTrigger}.
     * We don't include current state since it will break up the values per state which make no sense.
     *
     * @param workerTrigger the current WorkerTrigger
     * @param workerGroupId the worker group id, optional
     * @return tags to apply to metrics
     */
    public String[] tags(WorkerTrigger workerTrigger, String workerGroupId, String... tags) {
        var baseTags = ArrayUtils.addAll(
            ArrayUtils.addAll(
                this.tags(workerTrigger.getTrigger()),
                tags
            ),
            TAG_NAMESPACE_ID, workerTrigger.triggerId().getNamespace(),
            TAG_FLOW_ID, workerTrigger.triggerId().getFlowId()
        );
        baseTags = ArrayUtils.addAll(baseTags, TAG_WORKER_GROUP, WorkerGroups.normalize(workerGroupId));
        return workerTrigger.triggerId().getTenantId() == null ? baseTags : ArrayUtils.addAll(baseTags, TAG_TENANT_ID, workerTrigger.triggerId().getTenantId());
    }

    public String[] workerGroupTags(String workerGroupId, String... tags) {
        return ArrayUtils.addAll(tags, TAG_WORKER_GROUP, WorkerGroups.normalize(workerGroupId));
    }

    public String[] workerQueueTags(String workerQueueId, String... tags) {
        return ArrayUtils.addAll(tags, TAG_WORKER_QUEUE, WorkerQueues.normalize(workerQueueId));
    }

    /**
     * Returns tags carrying both worker_queue and worker_group labels for per-worker
     * dispatcher metrics. Empty/null values are normalized to the
     * {@link WorkerGroups#DEFAULT_ID} / {@link WorkerQueues#DEFAULT_ID} sentinel ({@code "default"}).
     */
    public String[] workerGroupAndQueueTags(String workerGroupId, String workerQueueId, String... tags) {
        String[] withQueue = ArrayUtils.addAll(tags, TAG_WORKER_QUEUE, WorkerQueues.normalize(workerQueueId));
        return ArrayUtils.addAll(withQueue, TAG_WORKER_GROUP, WorkerGroups.normalize(workerGroupId));
    }

    /**
     * Return tags for current {@link WorkerTaskResult}
     *
     * @param workerTaskResult the current WorkerTaskResult
     * @return tags to apply to metrics
     */
    public String[] tags(WorkerTaskResult workerTaskResult, String... tags) {
        var baseTags = ArrayUtils.addAll(
            tags,
            TAG_NAMESPACE_ID, workerTaskResult.getTaskRun().getNamespace(),
            TAG_FLOW_ID, workerTaskResult.getTaskRun().getFlowId(),
            TAG_STATE, workerTaskResult.getTaskRun().getState().getCurrent().name()
        );
        return workerTaskResult.getTaskRun().getTenantId() == null ? baseTags : ArrayUtils.addAll(baseTags, TAG_TENANT_ID, workerTaskResult.getTaskRun().getTenantId());
    }

    /**
     * Return tags for current {@link WorkerTaskResult}
     *
     * @param subflowExecutionResult the current WorkerTaskResult
     * @return tags to apply to metrics
     */
    public String[] tags(SubflowExecutionResult subflowExecutionResult, String... tags) {
        var baseTags = ArrayUtils.addAll(
            tags,
            TAG_NAMESPACE_ID, subflowExecutionResult.getParentTaskRun().getNamespace(),
            TAG_FLOW_ID, subflowExecutionResult.getParentTaskRun().getFlowId(),
            TAG_STATE, subflowExecutionResult.getParentTaskRun().getState().getCurrent().name()
        );
        return subflowExecutionResult.getParentTaskRun().getTenantId() == null ? baseTags : ArrayUtils.addAll(baseTags, TAG_TENANT_ID, subflowExecutionResult.getParentTaskRun().getTenantId());
    }

    /**
     * Return tags for current {@link Task}
     *
     * @param task the current Task
     * @return tags to apply to metrics
     */
    public String[] tags(Task task) {
        return new String[] {
            TAG_TASK_TYPE, task.getType(),
        };
    }

    /**
     * Return tags for current {@link AbstractTrigger}
     *
     * @param trigger the current Trigger
     * @return tags to apply to metrics
     */
    public String[] tags(AbstractTrigger trigger) {
        var baseTags = new String[] {
            TAG_TRIGGER_TYPE, trigger.getType(),
        };
        var labelTags = getLabelTags(ListUtils.emptyOnNull(trigger.getLabels()));
        return ArrayUtils.addAll(baseTags, labelTags);
    }

    /**
     * Return tags for current {@link Execution}
     *
     * @param execution the current Execution
     * @return tags to apply to metrics
     */
    public String[] tags(Execution execution) {
        var baseTags = new String[] {
            TAG_FLOW_ID, execution.getFlowId(),
            TAG_NAMESPACE_ID, execution.getNamespace(),
            TAG_STATE, execution.getState().getCurrent().name(),
        };
        var labelTags = getLabelTags(execution.getLabels());
        var tenantTag = getTenantTag(execution.getTenantId());
        return ArrayUtils.addAll(ArrayUtils.addAll(baseTags, labelTags), tenantTag);
    }

    /**
     * Return tags for a trigger evaluation, tagged like the execution it produces.
     *
     * @param evaluationResult the evaluation result, carrying the trigger's own labels
     * @param triggerId the evaluated trigger
     * @param flowLabels the labels of the flow owning the trigger, which the evaluation result does not carry
     * @return tags to apply to metrics
     */
    public String[] tags(TriggerEvaluationResult evaluationResult, TriggerId triggerId, @Nullable List<Label> flowLabels) {
        var baseTags = new String[] {
            TAG_FLOW_ID, triggerId.getFlowId(),
            TAG_NAMESPACE_ID, triggerId.getNamespace(),
            TAG_STATE, evaluationResult.stateType().name(),
        };
        // trigger labels first: getLabelTags keeps the first match, which is how the trigger overrides the
        // flow on the execution these metrics describe (there, flow labels come first and dedup keeps the last)
        var labelTags = getLabelTags(ListUtils.emptyOnNull(ListUtils.concat(evaluationResult.labels(), flowLabels)));
        var tenantTag = getTenantTag(triggerId.getTenantId());
        return ArrayUtils.addAll(ArrayUtils.addAll(baseTags, labelTags), tenantTag);
    }

    /**
     * Return tags for current {@link TriggerId}
     *
     * @param triggerId the trigger
     * @return tags to apply to metrics
     */
    public String[] tags(TriggerId triggerId) {
        var baseTags = new String[] {
            TAG_FLOW_ID, triggerId.getFlowId(),
            TAG_NAMESPACE_ID, triggerId.getNamespace()
        };
        return triggerId.getTenantId() == null ? baseTags : ArrayUtils.addAll(baseTags, TAG_TENANT_ID, triggerId.getTenantId());
    }

    /**
     * Return tags for current {@link ExecutionKilled}
     *
     * @param executionKilled the current Trigger
     * @return tags to apply to metrics
     */
    public String[] tags(ExecutionKilled executionKilled) {
        var baseTags = new String[] {
            TAG_EXECUTION_KILLED_TYPE, executionKilled.getType(),
        };
        return executionKilled.getTenantId() == null ? baseTags : ArrayUtils.addAll(baseTags, TAG_TENANT_ID, executionKilled.getTenantId());
    }

    public String[] tags(ExecutionCommand command) {
        var baseTags = new String[] {
            TAG_EXECUTION_COMMAND_TYPE, command.type().name(),
        };
        return command.tenantId() == null ? baseTags : ArrayUtils.addAll(baseTags, TAG_TENANT_ID, command.tenantId());
    }

    /**
     * Return globals tags
     *
     * @return tags to apply to metrics
     */
    public Tags tags(String... tags) {
        return Tags.of(tags);
    }

    /**
     * Attach a {@link MeterBinder} to current registry
     *
     * @param meterBinder the {@link MeterBinder} to bind to current registry
     */
    public void bind(MeterBinder meterBinder) {
        try {
            meterBinder.bindTo(this.meterRegistry);
        } catch (Exception e) {
            log.warn("Error on metrics", e);
        }
    }

    private String[] getTenantTag(@Nullable String tenantId) {
        return tenantId == null ? null : new String[] { TAG_TENANT_ID, tenantId };
    }

    /**
     * Speed-optimized version of {@link Label}s to tags conversion.
     *
     * @param labels The labels to evaluate against configured keys
     * @return tags based on matching label keys
     */
    private String[] getLabelTags(@NonNull List<Label> labels) {
        final List<String> configuredKeys = metricConfig.getLabels();
        if (configuredKeys == null)
            return null;

        int size = configuredKeys.size() * 2;
        String[] tags = new String[size];
        int i = 0;

        for (String labelKey : configuredKeys) {
            tags[i++] = TAG_LABEL_PREFIX + "_" + labelKey;
            String labelValue = TAG_LABEL_PLACEHOLDER;

            for (Label label : labels) {
                if (labelKey.equals(label.key())) {
                    labelValue = label.value();
                    break;
                }
            }

            tags[i++] = labelValue;
        }

        return tags;
    }
}
