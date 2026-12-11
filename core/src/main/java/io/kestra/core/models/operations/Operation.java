package io.kestra.core.models.operations;

import io.kestra.core.models.Plugin;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import static io.kestra.core.utils.RegexPatterns.JAVA_IDENTIFIER_REGEX;

/**
 * A job Kestra sends to a worker outside any flow, that reads an outside system and answers with an {@code O}.
 * <p>
 * An operation never changes Kestra. It runs on the worker only, where its plugin is loaded: the webserver and the
 * controller handle it as an {@link UntypedOperation}.
 *
 * @param <S> the properties of the operation.
 * @param <O> the answer of the operation.
 */
@SuperBuilder(toBuilder = true)
@Getter
@NoArgsConstructor
public abstract class Operation<S extends OperationSpec, O extends OperationOutput> implements Plugin {
    @NotNull
    @NotBlank
    @Pattern(regexp = JAVA_IDENTIFIER_REGEX)
    protected String type;

    @NotNull
    @Valid
    protected S spec;

    /**
     * Runs the operation on the calling thread. A thrown exception ends it as {@link OperationResult.Failed}.
     *
     * @param context the capabilities of the run, valid until this method returns.
     */
    public abstract O run(OperationContext<O> context) throws Exception;
}
