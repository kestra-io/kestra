package io.kestra.tests.architecture;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;

/**
 * Shared by the OSS and EE architecture tests so that both editions apply the same rule.
 *
 * <p>Only a 404 built in the controller class itself is seen, one built by a superclass, a service or a static helper is not.
 */
public final class NotFoundResponseRules {

    private static final String CONTROLLER = "io.micronaut.http.annotation.Controller";
    private static final String HTTP_RESPONSE = "io.micronaut.http.HttpResponse";
    private static final String HTTP_STATUS = "io.micronaut.http.HttpStatus";
    private static final Set<String> ROUTE_ANNOTATIONS = Set.of(
        "io.micronaut.http.annotation.Get",
        "io.micronaut.http.annotation.Post",
        "io.micronaut.http.annotation.Put",
        "io.micronaut.http.annotation.Patch",
        "io.micronaut.http.annotation.Delete",
        "io.micronaut.http.annotation.Head",
        "io.micronaut.http.annotation.Options",
        "io.micronaut.http.annotation.Trace"
    );
    private static final Set<String> BODY_ANNOTATIONS = Set.of(
        "io.micronaut.http.annotation.Body",
        "io.micronaut.http.annotation.Part"
    );
    private static final Set<String> BODY_TYPES = Set.of(
        "io.micronaut.http.multipart.FileUpload",
        "io.micronaut.http.multipart.CompletedFileUpload",
        "io.micronaut.http.multipart.CompletedPart",
        "io.micronaut.http.multipart.StreamingFileUpload"
    );

    private NotFoundResponseRules() {
    }

    /**
     * A route that reads a request body never returns a 404 response, it throws {@code NotFoundException} instead.
     *
     * <p>A returned 404 is routed through the global {@code @Error(status = NOT_FOUND)} route, which waits on the
     * body again and, when the body arrives after the headers, chains the pending flow onto itself until the heap is
     * full (kestra-ee#12895). A thrown exception takes the exception route, which never re-binds the arguments.
     */
    public static ArchRule bodyBoundRoutesDoNotReturnNotFound() {
        return methods()
            .that(DescribedPredicate.describe(
                "are routes of a controller that read the request body",
                (JavaMethod method) -> method.getOwner().isAnnotatedWith(CONTROLLER)
                    && ROUTE_ANNOTATIONS.stream().anyMatch(method::isAnnotatedWith)
                    && method.getParameters().stream().anyMatch(parameter ->
                        BODY_ANNOTATIONS.stream().anyMatch(parameter::isAnnotatedWith) || BODY_TYPES.contains(parameter.getRawType().getName()))
            ))
            .should(new ArchCondition<JavaMethod>("not return a 404 response") {
                @Override
                public void check(JavaMethod route, ConditionEvents events) {
                    reachableCodeUnits(route).stream()
                        .filter(NotFoundResponseRules::buildsNotFoundResponse)
                        .forEach(unit -> events.add(SimpleConditionEvent.violated(
                            route,
                            "%s#%s returns a raw 404 while reading the request body. Throw NotFoundException instead (%s)."
                                .formatted(route.getOwner().getSimpleName(), route.getName(), unit.getSourceCodeLocation())
                        )));
                }
            })
            .because("a returned 404 can loop forever when the body arrives after the headers, see kestra-ee#12895");
    }

    private static boolean buildsNotFoundResponse(JavaCodeUnit unit) {
        boolean callsNotFound = unit.getMethodCallsFromSelf().stream()
            .anyMatch(call -> isHttpResponseCall(call, "notFound"));
        boolean callsStatusWithNotFound = unit.getMethodCallsFromSelf().stream().anyMatch(call -> isHttpResponseCall(call, "status"))
            && unit.getFieldAccesses().stream()
            .anyMatch(access -> HTTP_STATUS.equals(access.getTargetOwner().getName()) && "NOT_FOUND".equals(access.getName()));
        return callsNotFound || callsStatusWithNotFound;
    }

    private static boolean isHttpResponseCall(JavaMethodCall call, String name) {
        return HTTP_RESPONSE.equals(call.getTargetOwner().getName()) && name.equals(call.getName());
    }

    /** The route and the methods of the same class it calls, transitively. */
    private static Set<JavaCodeUnit> reachableCodeUnits(JavaMethod route) {
        Set<JavaCodeUnit> visited = new HashSet<>();
        Deque<JavaMethod> toVisit = new ArrayDeque<>();
        toVisit.add(route);
        while (!toVisit.isEmpty()) {
            JavaMethod method = toVisit.poll();
            if (!visited.add(method)) {
                continue;
            }
            method.getMethodCallsFromSelf().stream()
                .flatMap(call -> call.getTarget().resolveMember().stream())
                .filter(target -> target.getOwner().equals(method.getOwner()))
                .forEach(toVisit::add);
        }
        return visited;
    }
}
