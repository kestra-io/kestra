package io.kestra.core.events;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EventSourcesTest {

    @Test
    void shouldBuildShareSource() {
        assertThat(EventSources.share("finance", "share-1")).isEqualTo("/finance/shares/share-1");
    }
}
