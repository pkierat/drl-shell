package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code US-56}'s {@code T-3}: the whole matrix - four policy values x local/attached x
 * force/no-force, plus "the caller has its own reason to ask" - each asserting which branch was
 * taken, not merely that nothing threw.
 */
class ConfirmationGateTest {

    @Test
    void parsesEveryRecognisedValue() {
        assertThat(ConfirmationGate.parse("none")).isEqualTo(ConfirmationGate.Policy.NONE);
        assertThat(ConfirmationGate.parse("local")).isEqualTo(ConfirmationGate.Policy.LOCAL);
        assertThat(ConfirmationGate.parse("remote")).isEqualTo(ConfirmationGate.Policy.REMOTE);
        assertThat(ConfirmationGate.parse("all")).isEqualTo(ConfirmationGate.Policy.ALL);
    }

    @Test
    void refusesAnUnrecognisedValue() {
        assertThatThrownBy(() -> ConfirmationGate.parse("bogus"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void forceAlwaysSkipsRegardlessOfPolicyOrOwnReason() {
        for (ConfirmationGate.Policy policy : ConfirmationGate.Policy.values()) {
            for (boolean local : new boolean[] {true, false}) {
                for (boolean ownReason : new boolean[] {true, false}) {
                    assertThat(ConfirmationGate.shouldAsk(policy, local, true, ownReason))
                            .as("policy=%s local=%s ownReason=%s", policy, local, ownReason)
                            .isFalse();
                }
            }
        }
    }

    @Test
    void noneNeverAsksEvenWithTheCallersOwnReason() {
        assertThat(ConfirmationGate.shouldAsk(ConfirmationGate.Policy.NONE, true, false, true)).isFalse();
        assertThat(ConfirmationGate.shouldAsk(ConfirmationGate.Policy.NONE, false, false, true)).isFalse();
    }

    @Test
    void ownReasonAsksUnderEveryPolicyButNone() {
        for (ConfirmationGate.Policy policy : ConfirmationGate.Policy.values()) {
            if (policy == ConfirmationGate.Policy.NONE) {
                continue;
            }
            assertThat(ConfirmationGate.shouldAsk(policy, true, false, true)).isTrue();
            assertThat(ConfirmationGate.shouldAsk(policy, false, false, true)).isTrue();
        }
    }

    /** {@code US-56}'s own Scenario Outline, transcribed: policy, kind (local=true/false), asked. */
    @ParameterizedTest
    @CsvSource({
        "NONE,   true,  false",
        "NONE,   false, false",
        "LOCAL,  true,  true",
        "LOCAL,  false, false",
        "REMOTE, true,  false",
        "REMOTE, false, true",
        "ALL,    true,  true",
        "ALL,    false, true",
    })
    void thePolicyOutline(ConfirmationGate.Policy policy, boolean hasLocalContent, boolean asked) {
        assertThat(ConfirmationGate.shouldAsk(policy, hasLocalContent, false, false)).isEqualTo(asked);
    }
}
