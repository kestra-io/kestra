package io.kestra.repository.h2;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import io.kestra.core.repositories.AbstractLogDataStoreTest;
import io.kestra.core.repositories.LogDataStoreInterface.KeyedLog;
import io.kestra.core.utils.IdUtils;

import static org.assertj.core.api.Assertions.assertThat;

public class H2LogDataStoreTest extends AbstractLogDataStoreTest {
    @Test
    void shouldReturnEveryLogOnceWhenKeysetPagesSplitAMillisecond() {
        // H2 keeps the timestamp column to the millisecond, while the worker timestamps logs a microsecond apart
        String tenant = IdUtils.create();
        Instant at = Instant.parse("2024-06-01T10:00:00.123Z");
        logDataStore.saveBatch(
            Stream.iterate(0, i -> i + 1).limit(7)
                .map(i -> log(Level.INFO, "exec-micro").tenantId(tenant).timestamp(at.plusNanos(i * 1_000L)).message("m" + i).build())
                .toList()
        );

        List<KeyedLog> all = new ArrayList<>();
        Instant afterTs = at.minusMillis(1);
        String afterKey = null;
        while (true) {
            List<KeyedLog> page = logDataStore.findAfterWithoutAcl(tenant, List.of(), afterTs, afterKey, 2);
            all.addAll(page);
            if (page.size() < 2) {
                break;
            }
            afterTs = page.getLast().log().getTimestamp();
            afterKey = page.getLast().key();
        }

        assertThat(all).extracting(keyed -> keyed.log().getMessage()).containsExactlyInAnyOrder("m0", "m1", "m2", "m3", "m4", "m5", "m6");
    }
}
