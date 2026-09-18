package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.WaitValue;

/** {@code M24 T-3}'s {@code d-flag}: leading/trailing {@code --wait <value>}, mirroring {@link ForceFlagTest}. */
class WaitFlagTest {

    @Test
    void noFlagLeavesArgumentsUntouched() {
        WaitFlag.Stripped stripped = WaitFlag.strip("Person(name = \"Ann\")");

        assertThat(stripped.remaining()).isEqualTo("Person(name = \"Ann\")");
        assertThat(stripped.waitValue()).isNull();
        assertThat(stripped.error()).isNull();
    }

    @Test
    void leadingFlagIsStrippedWithItsValue() {
        WaitFlag.Stripped stripped = WaitFlag.strip("--wait 5m Person(name = \"Ann\")");

        assertThat(stripped.remaining()).isEqualTo("Person(name = \"Ann\")");
        assertThat(stripped.waitValue()).isEqualTo(new WaitValue.Bounded(Duration.ofMinutes(5)));
    }

    @Test
    void trailingFlagIsStrippedWithItsValue() {
        WaitFlag.Stripped stripped = WaitFlag.strip("Person(name = \"Ann\") --wait 5m");

        assertThat(stripped.remaining()).isEqualTo("Person(name = \"Ann\")");
        assertThat(stripped.waitValue()).isEqualTo(new WaitValue.Bounded(Duration.ofMinutes(5)));
    }

    @Test
    void bareLeadingFlagWithNoOtherArgumentsStripsToEmpty() {
        WaitFlag.Stripped stripped = WaitFlag.strip("--wait forever");

        assertThat(stripped.remaining()).isEmpty();
        assertThat(stripped.waitValue()).isEqualTo(new WaitValue.Forever());
    }

    @Test
    void missingValueIsAnError() {
        WaitFlag.Stripped stripped = WaitFlag.strip("--wait");

        assertThat(stripped.error()).contains("requires a value");
    }

    @Test
    void anUnparsableValueIsAnError() {
        WaitFlag.Stripped stripped = WaitFlag.strip("--wait nonsense Person()");

        assertThat(stripped.error()).contains("not a valid --wait value");
    }

    @Test
    void aValueMerelyContainingTheFlagTextIsNotMisread() {
        WaitFlag.Stripped stripped = WaitFlag.strip("Person(name = \"--wait 5m\")");

        assertThat(stripped.remaining()).isEqualTo("Person(name = \"--wait 5m\")");
        assertThat(stripped.waitValue()).isNull();
    }
}
