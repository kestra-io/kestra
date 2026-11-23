package io.kestra.webserver.controllers;

import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;

import io.kestra.webserver.exceptions.BulkValidationException;
import io.kestra.core.exceptions.ValidationErrorException;
import io.kestra.webserver.errors.ProblemDetail;
import io.kestra.core.models.validations.ValidationError;
import io.kestra.webserver.errors.ProblemError;
import io.kestra.webserver.errors.ProblemTypes;
import io.kestra.webserver.errors.ProblemFactory;

import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Error;
import io.micronaut.http.server.exceptions.NotAllowedException;
import io.micronaut.json.JsonSyntaxException;
import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.ElementKind;
import jakarta.validation.Path;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.InputCoercionException;

/**
 * Translates every exception reaching the HTTP layer into an RFC 9457 problem document.
 *
 * <p>Which {@link io.kestra.webserver.errors.ProblemType} an exception maps to is decided by
 * {@link io.kestra.webserver.errors.ProblemMapperRegistry}, not here, so the catch-all below covers the vast
 * majority of cases. The remaining handlers exist only because they can populate the {@code errors} array,
 * which needs knowledge of the specific exception's structure.
 *
 * <p>Micronaut resolves {@code @Error} routes ahead of {@code ExceptionHandler} beans, and the catch-all here
 * always matches — which is why registering an {@code ExceptionHandler} for a server exception has no effect.
 */
@Controller
public class ErrorController {
    private final ProblemFactory problems;

    @Inject
    public ErrorController(final ProblemFactory problems) {
        this.problems = Objects.requireNonNull(problems, "problems must not be null");
    }

    @Error(global = true)
    public HttpResponse<ProblemDetail> error(HttpRequest<?> request, Throwable e) {
        MutableHttpResponse<ProblemDetail> response = this.problems.response(request, e);
        // A 405 must advertise the methods that would have worked (RFC 9110 §15.5.6). Micronaut's own handler
        // did this, but it is shadowed by the catch-all above, so the header is set here instead.
        if (e instanceof NotAllowedException notAllowed && notAllowed.getAllowedMethods() != null) {
            response.header(HttpHeaders.ALLOW, String.join(", ", notAllowed.getAllowedMethods()));
        }
        return response;
    }

    /** Bean validation: one {@code errors} entry per violated constraint. */
    @Error(global = true)
    public HttpResponse<ProblemDetail> error(HttpRequest<?> request, ConstraintViolationException e) {
        List<ProblemError> errors = ProblemError.ofViolations(ValidationError.reportedViolations(e));
        // The default message of a method-level validation starts with the controller method and parameter names.
        String detail = isMethodValidation(e)
            ? errors.stream().map(error -> error.path() + ": " + error.detail()).collect(Collectors.joining(", "))
            : e.getMessage();
        return this.problems.response(request, e, ProblemTypes.VALIDATION_FAILED, detail, errors);
    }

    /** Bulk endpoints: one {@code errors} entry per rejected item. */
    @Error(global = true)
    public HttpResponse<ProblemDetail> error(HttpRequest<?> request, BulkValidationException e) {
        return this.problems.response(request, e, ProblemTypes.BULK_VALIDATION_FAILED, e.errors());
    }

    /** Resource validation, which reports its problems as plain strings with no path. */
    @Error(global = true)
    public HttpResponse<ProblemDetail> error(HttpRequest<?> request, ValidationErrorException e) {
        return this.problems.response(
            request,
            e,
            ProblemTypes.VALIDATION_FAILED,
            e.getInvalids() == null ? List.of() : e.getInvalids().stream().map(ProblemError::of).toList()
        );
    }

    /**
     * Body decoding failed. The underlying Jackson exception knows where in the document the problem is, which
     * is the only reason this is handled separately from the catch-all.
     */
    @Error(global = true)
    public HttpResponse<ProblemDetail> error(HttpRequest<?> request, ConversionErrorException e) {
        return jacksonBodyError(request, e, e.getConversionError().getCause());
    }

    /**
     * Some Jackson 3 body-binding failures — e.g. a plain JSON string posted where an object DTO is expected —
     * reach here directly rather than wrapped in a {@link ConversionErrorException} as their Jackson 2
     * equivalent is. Handled the same way: never echo the raw message, which names the internal DTO class.
     */
    @Error(global = true)
    public HttpResponse<ProblemDetail> error(HttpRequest<?> request, JacksonException e) {
        return jacksonBodyError(request, e, e);
    }

    /** Micronaut 5 wraps every Jackson stream-read failure in this, copying the raw parser message that names the DTO class. */
    @Error(global = true)
    public HttpResponse<ProblemDetail> error(HttpRequest<?> request, JsonSyntaxException e) {
        return jacksonBodyError(request, e, e.getCause());
    }

    private HttpResponse<ProblemDetail> jacksonBodyError(HttpRequest<?> request, Throwable reported, Throwable cause) {
        if (cause instanceof InvalidTypeIdException invalidTypeId) {
            return this.problems.response(
                request,
                reported,
                ProblemTypes.INVALID_PLUGIN_TYPE,
                List.of(ProblemError.of(
                    "Unknown type '%s'.".formatted(invalidTypeId.getTypeId()),
                    null,
                    pathOf(invalidTypeId)
                ))
            );
        }

        if (cause instanceof tools.jackson.databind.exc.InvalidTypeIdException invalidTypeId) {
            return this.problems.response(
                request,
                reported,
                ProblemTypes.INVALID_PLUGIN_TYPE,
                List.of(ProblemError.of(
                    "Unknown type '%s'.".formatted(invalidTypeId.getTypeId()),
                    null,
                    pathOf(invalidTypeId)
                ))
            );
        }

        if (cause instanceof JsonMappingException mappingException) {
            String path = pathOf(mappingException);
            return this.problems.responseWithoutMessage(
                request,
                reported,
                ProblemTypes.INVALID_JSON,
                path.isEmpty() ? List.of() : List.of(ProblemError.of(null, null, path))
            );
        }

        if (cause instanceof InputCoercionException coercion) {
            String path = pathOf(coercion);
            String range = outOfRangeDetail(coercion.getTargetType());
            String detail = path.isEmpty()
                ? "Invalid value: %s".formatted(range)
                : "Invalid value for '%s': %s".formatted(path, range);
            return this.problems.response(
                request,
                reported,
                ProblemTypes.INVALID_JSON,
                detail,
                List.of(ProblemError.of(detail, null, path.isEmpty() ? null : path))
            );
        }

        if (cause instanceof JacksonException jacksonException) {
            String path = pathOf(jacksonException);
            return this.problems.responseWithoutMessage(
                request,
                reported,
                ProblemTypes.INVALID_JSON,
                path.isEmpty() ? List.of() : List.of(ProblemError.of(null, null, path))
            );
        }

        return this.problems.responseWithoutMessage(request, reported);
    }

    /** A request that matched no route at all, and so carries no exception. */
    @Error(global = true, status = HttpStatus.NOT_FOUND)
    public HttpResponse<ProblemDetail> notFound(HttpRequest<?> request) {
        return this.problems.response(request, null, ProblemTypes.NOT_FOUND, List.of());
    }

    /**
     * The document path Jackson recorded, e.g. {@code tasks[0].type}. Uses the public reference chain rather
     * than the private field the previous implementation reflected into.
     */
    private static String pathOf(final JsonMappingException e) {
        return e.getPath()
            .stream()
            .map(reference -> reference.getFieldName() != null
                ? reference.getFieldName()
                : "[" + reference.getIndex() + "]")
            .collect(Collectors.joining("."))
            .replace(".[", "[");
    }

    private static String outOfRangeDetail(final Class<?> targetType) {
        if (Integer.TYPE == targetType || Integer.class == targetType) {
            return "the number must be between %d and %d.".formatted(Integer.MIN_VALUE, Integer.MAX_VALUE);
        }
        if (Long.TYPE == targetType || Long.class == targetType) {
            return "the number must be between %d and %d.".formatted(Long.MIN_VALUE, Long.MAX_VALUE);
        }
        return "the number is out of range.";
    }

    private static boolean isMethodValidation(final ConstraintViolationException e) {
        return !e.getConstraintViolations().isEmpty() && e.getConstraintViolations().stream().allMatch(violation -> {
            Iterator<Path.Node> nodes = violation.getPropertyPath().iterator();
            if (!nodes.hasNext()) {
                return false;
            }
            ElementKind kind = nodes.next().getKind();
            return ElementKind.METHOD == kind || ElementKind.CONSTRUCTOR == kind;
        });
    }

    /** Jackson 3 equivalent of {@link #pathOf(JsonMappingException)}, for exceptions Micronaut's body binder throws. */
    private static String pathOf(final JacksonException e) {
        return e.getPath()
            .stream()
            .map(reference -> reference.getPropertyName() != null
                ? reference.getPropertyName()
                : "[" + reference.getIndex() + "]")
            .collect(Collectors.joining("."))
            .replace(".[", "[");
    }
}
