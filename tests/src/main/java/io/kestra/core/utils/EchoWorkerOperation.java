package io.kestra.core.utils;

import java.time.Duration;
import java.time.Instant;

import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.operations.Operation;
import io.kestra.core.models.operations.OperationContext;
import io.kestra.core.models.operations.OperationOutput;
import io.kestra.core.models.operations.OperationSpec;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Operation used in testing: echoes a message from the worker that ran it."
)
@Plugin(internal = true)
public class EchoWorkerOperation extends Operation<EchoWorkerOperation.Spec, EchoWorkerOperation.Output> {
    private static final Duration PROGRESS_INTERVAL = Duration.ofSeconds(1);

    @Override
    public Output run(OperationContext<Output> context) throws InterruptedException {
        Duration delay = spec.delay() == null ? Duration.ZERO : spec.delay();
        long total = delay.toMillis();
        long elapsed = 0;
        while (elapsed < total && !context.isStopping()) {
            long step = Math.min(PROGRESS_INTERVAL.toMillis(), total - elapsed);
            Thread.sleep(step);
            elapsed += step;
            context.feedback().updateProgress(elapsed, total);
        }
        context.logger().debug("Answering ping {} after {} ms", context.operationId(), elapsed);
        return new Output(spec.message(), context.worker().id(), context.worker().name(), context.worker().groupId(), Instant.now());
    }

    /**
     * @param message echoed back in the answer.
     * @param delay how long to run before answering.
     */
    public record Spec(@Nullable String message, @Nullable Duration delay) implements OperationSpec {
    }

    public record Output(@Nullable String message, String workerId, @Nullable String workerName, @Nullable String workerGroupId, Instant respondedAt) implements OperationOutput {
    }
}
