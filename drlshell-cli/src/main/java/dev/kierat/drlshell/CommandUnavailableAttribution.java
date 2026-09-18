package dev.kierat.drlshell;

import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * {@code SessionRouter}'s own attribution step, extracted so it is testable without a real
 * {@link SessionRegistry} or a session whose engine can actually decline anything - neither
 * exists yet before {@code T-6}/{@code T-7}. {@code US-43}'s fifth scenario: once more than one
 * session is live, an {@link Outcome.SessionAttributable} outcome names which session it came
 * from; with exactly one session live, or for any other {@link Outcome}, {@code result} passes
 * through unchanged.
 */
final class CommandUnavailableAttribution {

    private CommandUnavailableAttribution() {
    }

    static Optional<Outcome> attribute(@Nullable Outcome result, int liveSessionCount, SessionId id,
            @Nullable String alias) {
        if (liveSessionCount <= 1 || result == null) {
            return Optional.ofNullable(result);
        }
        Outcome attributed = result instanceof Outcome.SessionAttributable attributable
                ? attributable.withSession(id, alias)
                : result;
        return Optional.of(attributed);
    }
}
