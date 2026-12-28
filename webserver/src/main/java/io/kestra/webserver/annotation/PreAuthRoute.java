package io.kestra.webserver.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a route that {@link io.kestra.webserver.filter.AuthenticationFilter} may serve before the
 * caller is authenticated: the login page and first-run setup endpoints it depends on. Unlike
 * {@link AnonymousAccess}, access here is not gated by {@code kestra.server.basic-auth.open-urls};
 * the filter still applies its own path and state checks (such as requiring basic auth not yet
 * initialized) on top of this annotation.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.TYPE, ElementType.METHOD })
public @interface PreAuthRoute {
}
