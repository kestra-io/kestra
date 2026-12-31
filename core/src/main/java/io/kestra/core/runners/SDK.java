package io.kestra.core.runners;

import java.util.List;
import java.util.Optional;

import io.kestra.core.exceptions.MissingSdkCredentialsException;

import io.micronaut.context.annotation.ConfigurationProperties;

/**
 * Provides convenient methods to interact with the Kestra API via the SDK.
 */
public interface SDK {
    /**
     * @return the default authentication to the API for SDK interactions, including the API URL to use if configured.
     *         On OSS: it returns an authentication configured inside the application configuration une the 'kestra.tasks.sdk.authentication' config properties.
     *         On EE: it tries first to locate a default authentication configured at the namespace level, then at the tenant level, then defaults to the application configuration provided one
     *         if any.
     */
    Optional<Auth> defaultAuthentication();

    /**
     * Returns the {@link #defaultAuthentication()} for a task that has no credentials of its own.
     *
     * @return the default authentication, which always {@linkplain Auth#hasCredentials() has credentials}
     * @throws MissingSdkCredentialsException when no default authentication with credentials resolves, with {@link #missingCredentialsMessage()} as message
     */
    default Auth requireDefaultAuthentication() {
        return defaultAuthentication()
            .filter(Auth::hasCredentials)
            .orElseThrow(() -> new MissingSdkCredentialsException(missingCredentialsMessage()));
    }

    /**
     * @return the message of the {@link MissingSdkCredentialsException} thrown by {@link #requireDefaultAuthentication()},
     *         naming where this edition reads default SDK credentials from.
     *         Edition extension point: plugins call {@link #requireDefaultAuthentication()} instead.
     */
    default String missingCredentialsMessage() {
        return "No Kestra API credentials found for this task. Set the `auth` property of the task, or set default SDK credentials "
            + String.join(", or ", defaultCredentialsSources()) + ". To call a Kestra API that requires no authentication, set `auth.auto` to false and set `kestraUrl` to that API. "
            + "See https://kestra.io/docs/configuration/sdk-credentials";
    }

    /**
     * @return the places this edition reads default SDK credentials from, phrased to complete "set default SDK credentials ...".
     *         Edition extension point: an edition that reads more places prepends them to the ones of its delegate.
     */
    default List<String> defaultCredentialsSources() {
        return List.of("with the `kestra.tasks.sdk.authentication` configuration properties");
    }

    @ConfigurationProperties("kestra.tasks.sdk.authentication")
    record Auth(
        Optional<String> url,
        Optional<String> apiToken,
        Optional<String> username,
        Optional<String> password) {

        /**
         * @return {@code true} when this authentication holds a non-blank API token, or both a non-blank username and password
         */
        public boolean hasCredentials() {
            return isSet(apiToken) || (isSet(username) && isSet(password));
        }

        private static boolean isSet(Optional<String> value) {
            return value.filter(it -> !it.isBlank()).isPresent();
        }
    }
}
