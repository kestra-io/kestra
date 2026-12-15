package io.kestra.core.models.triggers.multipleflows;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static io.kestra.core.models.triggers.multipleflows.MultipleConditionStorageInterface.durationWindowBoundaries;
import static org.assertj.core.api.Assertions.assertThat;

class MultipleConditionStorageInterfaceTest {
    private static final ZoneId UTC = ZoneId.of("UTC");

    private static ZonedDateTime utc(int day, int hour, int minute) {
        return ZonedDateTime.of(2025, 6, day, hour, minute, 0, 0, UTC);
    }

    @Test
    void shouldStartDailyWindowYesterdayWhenNowIsBeforeOffset() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 7, 0), Duration.ofDays(1), Duration.ofHours(9));

        assertThat(boundaries.getLeft()).isEqualTo(utc(14, 9, 0));
        assertThat(boundaries.getRight()).isEqualTo(utc(15, 9, 0).minus(Duration.ofMillis(1)));
    }

    @Test
    void shouldStartDailyWindowTodayWhenNowIsAfterOffset() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 10, 0), Duration.ofDays(1), Duration.ofHours(9));

        assertThat(boundaries.getLeft()).isEqualTo(utc(15, 9, 0));
        assertThat(boundaries.getRight()).isEqualTo(utc(16, 9, 0).minus(Duration.ofMillis(1)));
    }

    @Test
    void shouldStartDailyWindowAtMidnightWhenNoOffset() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 7, 0), Duration.ofDays(1), null);

        assertThat(boundaries.getLeft()).isEqualTo(utc(15, 0, 0));
        assertThat(boundaries.getRight()).isEqualTo(utc(16, 0, 0).minus(Duration.ofMillis(1)));
    }

    @Test
    void shouldKeepWindowStartingExactlyOnOffset() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 9, 0), Duration.ofDays(1), Duration.ofHours(9));

        assertThat(boundaries.getLeft()).isEqualTo(utc(15, 9, 0));
    }

    @Test
    void shouldAlignSixHoursWindowOnStartOfDay() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 7, 0), Duration.ofHours(6), null);

        assertThat(boundaries.getLeft()).isEqualTo(utc(15, 6, 0));
        assertThat(boundaries.getRight()).isEqualTo(utc(15, 12, 0).minus(Duration.ofMillis(1)));
    }

    @Test
    void shouldAlignSixHoursWindowOnMidnightJustAfterMidnight() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 0, 30), Duration.ofHours(6), null);

        assertThat(boundaries.getLeft()).isEqualTo(utc(15, 0, 0));
        assertThat(boundaries.getRight()).isEqualTo(utc(15, 6, 0).minus(Duration.ofMillis(1)));
    }

    @Test
    void shouldKeepSixHoursWindowStartingExactlyOnBoundary() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 12, 0), Duration.ofHours(6), null);

        assertThat(boundaries.getLeft()).isEqualTo(utc(15, 12, 0));
    }

    @Test
    void shouldStepBackSixHoursWindowWhenShiftedStartIsInTheFuture() {
        Pair<ZonedDateTime, ZonedDateTime> afterMidnight = durationWindowBoundaries(utc(15, 1, 0), Duration.ofHours(6), Duration.ofHours(3));
        Pair<ZonedDateTime, ZonedDateTime> beforeNine = durationWindowBoundaries(utc(15, 8, 0), Duration.ofHours(6), Duration.ofHours(3));

        assertThat(afterMidnight.getLeft()).isEqualTo(utc(14, 21, 0));
        assertThat(beforeNine.getLeft()).isEqualTo(utc(15, 3, 0));
    }

    @Test
    void shouldStepBackOverManyWindowsInOneStepWhenOffsetIsMuchLargerThanWindow() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 7, 0), Duration.ofSeconds(7), Duration.ofDays(365));

        assertThat(boundaries.getLeft()).isEqualTo(utc(15, 7, 0).minusSeconds(1));
    }

    @Test
    @Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void shouldReturnWhenAStoredWindowIsZeroAndHasAnOffset() {
        Pair<ZonedDateTime, ZonedDateTime> boundaries = durationWindowBoundaries(utc(15, 1, 0), Duration.ZERO, Duration.ofHours(3));

        assertThat(boundaries.getLeft()).isEqualTo(utc(15, 4, 0));
    }
}
