package io.kestra.core.endpoints;

import java.util.Map;

import org.reactivestreams.Publisher;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import io.micronaut.http.filter.ServerFilterPhase;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.management.endpoint.EndpointSensitivityProcessor;
import io.micronaut.web.router.MethodBasedRouteMatch;
import io.micronaut.web.router.RouteMatchUtils;

/**
 * Rejects anonymous calls to sensitive management endpoints: Micronaut's {@code EndpointsFilter} is skipped once micronaut-security
 * is on the classpath, and its replacement rule is only evaluated by the security filter, which the OSS edition disables.
 */
@Filter("/**")
@Requires(missingProperty = "endpoints.all.basic-auth")
@Requires(property = "micronaut.security.filter.enabled", notEquals = "true")
public class SensitiveEndpointsFilter implements HttpServerFilter {
    private final Map<ExecutableMethod, Boolean> endpointMethods;

    public SensitiveEndpointsFilter(EndpointSensitivityProcessor processor) {
        this.endpointMethods = processor.getEndpointMethods();
    }

    @SuppressWarnings("rawtypes")
    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        boolean isSensitive = RouteMatchUtils.findRouteMatch(request)
            .filter(MethodBasedRouteMatch.class::isInstance)
            .map(match -> ((MethodBasedRouteMatch<?, ?>) match).getExecutableMethod())
            .map(method -> endpointMethods.getOrDefault(method, false))
            .orElse(false);

        if (isSensitive) {
            return Publishers.just(HttpResponse.status(HttpStatus.UNAUTHORIZED));
        }

        return chain.proceed(request);
    }

    @Override
    public int getOrder() {
        return ServerFilterPhase.SECURITY.order();
    }
}
