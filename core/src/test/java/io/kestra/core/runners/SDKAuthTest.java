package io.kestra.core.runners;

import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

class SDKAuthTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("authentications")
    void shouldHaveCredentialsOnlyWithAnApiTokenOrAUsernameAndPassword(String description, SDK.Auth auth, boolean expected) {
        assertThat(auth.hasCredentials()).isEqualTo(expected);
    }

    static Stream<Arguments> authentications() {
        return Stream.of(
            Arguments.of("API token", auth(null, "token", null, null), true),
            Arguments.of("username and password", auth(null, null, "username", "password"), true),
            Arguments.of("URL only", auth("https://my-instance.io", null, null, null), false),
            Arguments.of("nothing", auth(null, null, null, null), false),
            Arguments.of("username only", auth(null, null, "username", null), false),
            Arguments.of("password only", auth(null, null, null, "password"), false),
            Arguments.of("blank API token", auth("https://my-instance.io", " ", null, null), false)
        );
    }

    private static SDK.Auth auth(String url, String apiToken, String username, String password) {
        return new SDK.Auth(Optional.ofNullable(url), Optional.ofNullable(apiToken), Optional.ofNullable(username), Optional.ofNullable(password));
    }
}
