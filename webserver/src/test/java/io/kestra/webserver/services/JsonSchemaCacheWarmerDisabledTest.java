package io.kestra.webserver.services;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
@Property(name = "kestra.webserver.schema-warmup.enabled", value = "false")
class JsonSchemaCacheWarmerDisabledTest {

    @Inject
    private ApplicationContext applicationContext;

    @Test
    void shouldNotCreateTheWarmerWhenDisabled() {
        assertThat(applicationContext.containsBean(JsonSchemaCacheWarmer.class)).isFalse();
    }
}
