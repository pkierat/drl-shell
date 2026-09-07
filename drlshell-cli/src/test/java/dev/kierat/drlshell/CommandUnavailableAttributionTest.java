package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * {@code T-3} of {@code docs/tasks/M18/us-42-us-43.adoc}, {@code US-43}'s fifth scenario: once
 * more than one session is live, a {@link Outcome.SessionAttributable} outcome names which
 * session it came from. Tested against the extracted pure function directly - no real {@code
 * Engine} can decline anything yet (before {@code T-6}), so no genuine {@link
 * Outcome.CommandUnavailable} can be produced end to end; the attribution logic itself needs
 * none of that machinery.
 */
class CommandUnavailableAttributionTest {

    private static final SessionId SESSION = new SessionId(7);

    @Test
    void withExactlyOneLiveSessionTheOutcomeIsUnchanged() {
        Outcome unattributed = new Outcome.CommandUnavailable("gated", "reason", List.of());

        Optional<Outcome> result = CommandUnavailableAttribution.attribute(
                Optional.of(unattributed), 1, SESSION, Optional.of("api"));

        assertThat(result).contains(unattributed);
    }

    @Test
    void withMoreThanOneLiveSessionTheOutcomeNamesItsSession() {
        Outcome unattributed = new Outcome.CommandUnavailable("gated", "reason", List.of());

        Optional<Outcome> result = CommandUnavailableAttribution.attribute(
                Optional.of(unattributed), 2, SESSION, Optional.of("api"));

        assertThat(result).contains(new Outcome.CommandUnavailable(
                "gated", "reason", List.of(), Optional.of(SESSION), Optional.of("api")));
    }

    @Test
    void anOutcomeThatIsNotSessionAttributablePassesThroughUnchangedEvenWithSeveralSessionsLive() {
        Outcome plain = new Outcome.NoOp("just a no-op");

        Optional<Outcome> result = CommandUnavailableAttribution.attribute(
                Optional.of(plain), 2, SESSION, Optional.empty());

        assertThat(result).contains(plain);
    }

    @Test
    void anEmptyResultPassesThroughUnchanged() {
        Optional<Outcome> result = CommandUnavailableAttribution.attribute(
                Optional.empty(), 2, SESSION, Optional.empty());

        assertThat(result).isEmpty();
    }
}
