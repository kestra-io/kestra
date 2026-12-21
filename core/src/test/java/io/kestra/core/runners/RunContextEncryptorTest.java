package io.kestra.core.runners;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.encryption.DefaultEncryptor;
import io.kestra.core.encryption.Encryptor;
import io.kestra.core.models.tasks.common.EncryptedString;
import io.micronaut.context.ApplicationContext;
import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest
class RunContextEncryptorTest {
    @Inject
    private ApplicationContext applicationContext;

    @Inject
    private TestRunContextFactory runContextFactory;

    @MockBean(DefaultEncryptor.class)
    Encryptor encryptor() {
        return new ReversingEncryptor();
    }

    @Test
    void shouldEncryptAndDecryptThroughEncryptorBeanWhenCreatedByFactory() throws Exception {
        RunContext runContext = runContextFactory.of(Map.of("inputs", Map.of("password", EncryptedString.from("terces"))));

        assertThat(runContext.encrypt("secret")).isEqualTo("terces");
        assertThat(runContext.decrypt("terces")).isEqualTo("secret");
        assertThat(runContext.getVariables().get("inputs")).isEqualTo(Map.of("password", "secret"));
    }

    @Test
    void shouldDecryptThroughEncryptorBeanWhenInitializedAfterDeserialization() {
        DefaultRunContext runContext = new DefaultRunContext.Builder()
            .withLogger(new RunContextLogger())
            .withVariables(Map.of("outputs", Map.of("token", Map.of("type", EncryptedString.TYPE, "value", "nekot"))))
            .build();

        runContext.init(applicationContext);

        assertThat(runContext.getVariables().get("outputs")).isEqualTo(Map.of("token", "token"));
    }

    private static class ReversingEncryptor implements Encryptor {
        @Override
        public boolean isConfigured() {
            return true;
        }

        @Override
        public String encrypt(String plaintext) {
            return new StringBuilder(plaintext).reverse().toString();
        }

        @Override
        public String decrypt(String encrypted) {
            return new StringBuilder(encrypted).reverse().toString();
        }
    }
}
