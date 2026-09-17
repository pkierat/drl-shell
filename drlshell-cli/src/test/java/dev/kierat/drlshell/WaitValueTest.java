package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/** {@code M24 T-3}: the one {@code <duration|forever>} parser {@code WaitFlag} and {@code Settings} share. */
class WaitValueTest {

    @Test
    void parsesEachUnit() {
        assertThat(WaitValue.parse("500ms")).contains(new WaitValue.Bounded(Duration.ofMillis(500)));
        assertThat(WaitValue.parse("30s")).contains(new WaitValue.Bounded(Duration.ofSeconds(30)));
        assertThat(WaitValue.parse("5m")).contains(new WaitValue.Bounded(Duration.ofMinutes(5)));
        assertThat(WaitValue.parse("24h")).contains(new WaitValue.Bounded(Duration.ofHours(24)));
    }

    @Test
    void parsesForeverCaseInsensitively() {
        assertThat(WaitValue.parse("forever")).contains(new WaitValue.Forever());
        assertThat(WaitValue.parse("FOREVER")).contains(new WaitValue.Forever());
        assertThat(WaitValue.parse(" Forever ")).contains(new WaitValue.Forever());
    }

    @Test
    void refusesZeroNegativeAndGarbage() {
        assertThat(WaitValue.parse("0s")).isEmpty();
        assertThat(WaitValue.parse("-5s")).isEmpty();
        assertThat(WaitValue.parse("five minutes")).isEmpty();
        assertThat(WaitValue.parse("30")).isEmpty();
        assertThat(WaitValue.parse("")).isEmpty();
    }
}
