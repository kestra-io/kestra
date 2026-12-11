package io.kestra.executor.testkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.queues.VNodeDispatchQueueInterface;
import io.kestra.core.queues.event.VNodeDispatchEvent;

public class RecordingVNodeDispatchQueue<T extends VNodeDispatchEvent> extends RecordingQueue<T> implements VNodeDispatchQueueInterface<T> {
    private RuntimeException failure;

    public RecordingVNodeDispatchQueue(String name) {
        this(name, new ArrayList<>());
    }

    public RecordingVNodeDispatchQueue(String name, List<Trace.Emission> journal) {
        super(name, journal);
    }

    public void failWith(RuntimeException failure) {
        this.failure = failure;
    }

    @Override
    public void emit(T message) {
        if (failure != null) {
            throw failure;
        }
        super.emit(message);
    }

    @Override
    public QueueSubscriber<T> subscriber(Set<Integer> vNodes) {
        return this;
    }
}
