package io.kestra.core.runners;

import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.ExecuteFlow;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.queues.QueueException;
import io.kestra.plugin.core.flow.RetryCaseTest;

import jakarta.inject.Inject;

@KestraTest(startRunner = true)
public abstract class AbstractRunnerRetryTest {

    @Inject
    private RetryCaseTest retryCaseTest;

    @Test
    @ExecuteFlow("flows/valids/retry-success.yaml")
    void retrySuccess(Execution execution) {
        retryCaseTest.retrySuccess(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-success-first-attempt.yaml")
    void retrySuccessAtFirstAttempt(Execution execution) {
        retryCaseTest.retrySuccessAtFirstAttempt(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-failed.yaml")
    void retryFailed(Execution execution) {
        retryCaseTest.retryFailed(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-random.yaml")
    void retryRandom(Execution execution) {
        retryCaseTest.retryRandom(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-expo.yaml")
    void retryExpo(Execution execution) {
        retryCaseTest.retryExpo(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-fail.yaml")
    void retryFail(Execution execution) {
        retryCaseTest.retryFail(execution);
    }

    @Test
    @LoadFlows(value = { "flows/valids/retry-new-execution-task-duration.yml" }, tenantId = "retrynewexecutiontaskdurationtenant")
    void retryNewExecutionTaskDuration() throws TimeoutException, QueueException {
        retryCaseTest.retryNewExecutionTaskDuration("retrynewexecutiontaskdurationtenant");
    }

    @Test
    @LoadFlows(value = { "flows/valids/retry-new-execution-task-attempts.yml" }, tenantId = "retrynewexecutiontaskattempts")
    void retryNewExecutionTaskAttempts() throws TimeoutException, QueueException {
        retryCaseTest.retryNewExecutionTaskAttempts("retrynewexecutiontaskattempts");
    }

    @Test
    @LoadFlows(value = { "flows/valids/retry-new-execution-flow-duration.yml" }, tenantId = "retrynewexecutionflowdurationtenant")
    void retryNewExecutionFlowDuration() throws TimeoutException, QueueException {
        retryCaseTest.retryNewExecutionFlowDuration("retrynewexecutionflowdurationtenant");
    }

    @Test
    @LoadFlows(value = { "flows/valids/retry-new-execution-flow-attempts.yml" }, tenantId = "retrynewexecutionflowattemptstenant")
    void retryNewExecutionFlowAttempts() throws TimeoutException, QueueException {
        retryCaseTest.retryNewExecutionFlowAttempts("retrynewexecutionflowattemptstenant");
    }

    @Test
    @LoadFlows(
        value = { "flows/valids/subflow-retry-new-execution-parent.yaml", "flows/valids/subflow-retry-new-execution-child.yaml" },
        tenantId = "retrynewexecutionsubflowtenant"
    )
    void retryNewExecutionSubflowOutputs() throws TimeoutException, QueueException {
        retryCaseTest.retryNewExecutionSubflowOutputs("retrynewexecutionsubflowtenant");
    }

    @Test
    @LoadFlows(value = { "flows/valids/loop-retry-new-execution.yaml" }, tenantId = "retrynewexecutionlooptenant")
    void retryNewExecutionInLoop() throws TimeoutException, QueueException, InternalException {
        retryCaseTest.retryNewExecutionInLoop("retrynewexecutionlooptenant");
    }

    @Test
    @ExecuteFlow("flows/valids/retry-failed-task-duration.yml")
    void retryFailedTaskDuration(Execution execution) {
        retryCaseTest.retryFailedTaskDuration(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-failed-task-attempts.yml")
    void retryFailedTaskAttempts(Execution execution) {
        retryCaseTest.retryFailedTaskAttempts(execution);
    }

    @Test
    @ExecuteFlow(value = "flows/valids/retry-failed-flow-duration.yml", tenantId = "retry-flow-duration")
    void retryFailedFlowDuration(Execution execution) {
        retryCaseTest.retryFailedFlowDuration(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-failed-flow-attempts.yml")
    void retryFailedFlowAttempts(Execution execution) {
        retryCaseTest.retryFailedFlowAttempts(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable.yaml")
    void retryFlowable(Execution execution) {
        retryCaseTest.retryFlowable(execution);
    }

    @Test
    @LoadFlows(value = { "flows/valids/retry-subflow.yaml", "flows/valids/failed-first.yaml" }, tenantId = "retrysubflowtenant")
    void retrySubflow() throws TimeoutException, QueueException {
        retryCaseTest.retrySubflow("retrysubflowtenant");
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable-child.yaml")
    void retryFlowableChild(Execution execution) {
        retryCaseTest.retryFlowableChild(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable-nested-child.yaml")
    void retryFlowableNestedChild(Execution execution) {
        retryCaseTest.retryFlowableNestedChild(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable-parallel.yaml")
    void retryFlowableParallel(Execution execution) {
        retryCaseTest.retryFlowableParallel(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-dynamic-task.yaml")
    void retryDynamicTask(Execution execution) {
        retryCaseTest.retryDynamicTask(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-with-flowable-errors.yaml")
    void retryWithFlowableErrors(Execution execution) {
        retryCaseTest.retryWithFlowableErrors(execution);
    }

    @Test
    @ExecuteFlow(value = "flows/valids/retry-flowable-errors-task.yaml", timeout = "PT20S")
    void shouldRetryTaskWhenItIsInFlowableErrors(Execution execution) {
        retryCaseTest.shouldRetryTaskWhenItIsInFlowableErrors(execution);
    }

    @Test
    @ExecuteFlow(value = "flows/valids/retry-flowable-finally-task.yaml", timeout = "PT20S")
    void shouldRetryTaskWhenItIsInFlowableFinally(Execution execution) {
        retryCaseTest.shouldRetryTaskWhenItIsInFlowableFinally(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable-behavior.yaml")
    void retryFlowableBehavior(Execution execution) {
        retryCaseTest.retryFlowableBehavior(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable-behavior-success.yaml")
    void retryFlowableBehaviorSuccess(Execution execution) {
        retryCaseTest.retryFlowableBehaviorSuccess(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable-behavior-allow-failure.yaml")
    void retryFlowableBehaviorAllowFailure(Execution execution) {
        retryCaseTest.retryFlowableBehaviorAllowFailure(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable-behavior-nested-leaf.yaml")
    void retryFlowableBehaviorNestedLeaf(Execution execution) {
        retryCaseTest.retryFlowableBehaviorNestedLeaf(execution);
    }

    @Test
    @ExecuteFlow("flows/valids/retry-flowable-loop.yaml")
    void retryFlowableLoop(Execution execution) {
        retryCaseTest.retryFlowableLoop(execution);
    }
}
