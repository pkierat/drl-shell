package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@code D-4}: rendered {@code #N}, ordered by value, minted from 1. */
class SessionIdTest {

    @Test
    @DisplayName("renders as #N")
    void rendersAsHashN() {
        assertThat(new SessionId(3).toString()).isEqualTo("#3");
    }

    @Test
    @DisplayName("ordered by value")
    void orderedByValue() {
        assertThat(new SessionId(1).compareTo(new SessionId(2))).isNegative();
        assertThat(new SessionId(2).compareTo(new SessionId(1))).isPositive();
        assertThat(new SessionId(2).compareTo(new SessionId(2))).isZero();
    }

    @Test
    @DisplayName("equal by value, not by identity")
    void equalByValue() {
        assertThat(new SessionId(5)).isEqualTo(new SessionId(5));
    }

    @Test
    @DisplayName("refuses a value below 1 - ids are minted from 1")
    void refusesBelowOne() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SessionId(0));
    }
}
