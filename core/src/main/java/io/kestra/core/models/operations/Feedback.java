package io.kestra.core.models.operations;

/**
 * What observers see while an operation runs. Updates may be coalesced to about one a second, the last one winning,
 * so it is safe to call them inside a loop.
 *
 * @param <O> the answer of the operation.
 */
public interface Feedback<O extends OperationOutput> {

    /**
     * @param totalWork the expected amount of work, or a negative value when it is unknown.
     */
    void updateProgress(long workDone, long totalWork);

    /**
     * Replaces the previous intermediate value: a snapshot of the answer so far, never a delta.
     */
    void updateValue(O intermediate);
}
