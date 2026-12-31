package io.kestra.core.runners.pebble.filters;

import java.util.Map;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.runners.VariableRenderer;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class TimestampNanoFilterTest {
    @Inject
    VariableRenderer variableRenderer;

    @ParameterizedTest
    @CsvSource(
        {
            "1969-12-31T23:59:59.999999999Z, -1",
            "2262-04-11T23:47:16.854775807Z, 9223372036854775807",
            "1677-09-21T00:12:43.145224192Z, -9223372036854775808"
        }
    )
    void shouldConvertGivenDateWithinLongRange(String date, String expected) throws IllegalVariableEvaluationException {
        String render = variableRenderer.render("{{ date | timestampNano }}", Map.of("date", date));

        assertThat(render).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "2262-04-11T23:47:16.854775808Z",
            "9999-12-31T00:00:00Z",
            "1677-09-21T00:12:43.145224191Z",
            "0001-01-01T00:00:00Z"
        }
    )
    void shouldThrowGivenDateOutsideLongRange(String date) {
        assertThatThrownBy(() -> variableRenderer.render("{{ date | timestampNano }}", Map.of("date", date)))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot be represented as a nanosecond timestamp");
    }
}
