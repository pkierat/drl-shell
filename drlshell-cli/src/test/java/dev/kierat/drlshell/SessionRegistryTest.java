package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@code T-2}: the registry is exercised directly here, below {@code /session} itself
 * ({@code T-3}, {@code SessionRouter}) and {@code --session} ({@code T-4}, still to come). Every
 * scenario below is a unit of {@code US-55}'s own acceptance criteria, proved at the class that
 * implements it - {@code features/many-sessions.feature} proves the same behaviour again through
 * {@code SessionRouter}, the seam a real command line reaches.
 */
class SessionRegistryTest {

    private static SessionRegistry newRegistry() {
        return new SessionRegistry(() -> Set.of("new", "close", "rename", "list"));
    }

    private static SessionId created(SessionRegistry.CreateResult result) {
        return ((SessionRegistry.CreateResult.Created) result).id();
    }

    @Test
    @DisplayName("a fresh registry holds exactly one session, id #1, aliased \"local\", and current")
    void freshRegistryHoldsOneSession() {
        try (SessionRegistry registry = newRegistry()) {
            assertThat(registry.size()).isEqualTo(1);
            assertThat(registry.current()).isEqualTo(new SessionId(1));
            assertThat(registry.aliasOf(new SessionId(1))).contains(SessionRegistry.INITIAL_ALIAS);
        }
    }

    @Test
    @DisplayName("close() (AutoCloseable, /exit's own call) releases every live session's rule "
            + "base, not only the current one - C-21")
    void closeReleasesEveryLiveSession() {
        SessionRegistry registry = newRegistry();
        SessionId first = registry.current();
        SessionId second = created(registry.create(Optional.empty()));
        Shell firstShell = registry.shellOf(first).orElseThrow();
        Shell secondShell = registry.shellOf(second).orElseThrow();

        registry.close();

        assertThat(catchThrowable(() -> firstShell.ruleBase().session().insert("x")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(catchThrowable(() -> secondShell.ruleBase().session().insert("x")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Nested
    class Identity {

        @Test
        @DisplayName("ids are monotonic and never reused, even after the session they named is closed")
        void idsAreMonotonicAndNeverReused() {
            try (SessionRegistry registry = newRegistry()) {
                SessionId second = created(registry.create(Optional.empty()));
                SessionId third = created(registry.create(Optional.empty()));
                assertThat(second).isEqualTo(new SessionId(2));
                assertThat(third).isEqualTo(new SessionId(3));

                registry.close(second);
                SessionId fourth = created(registry.create(Optional.empty()));

                assertThat(fourth).isEqualTo(new SessionId(4));
                assertThat(registry.shellOf(second)).isEmpty();
            }
        }

        @Test
        @DisplayName("a new session is empty and independent - its own classpath, no facts of another's")
        void aNewSessionIsIndependent() {
            try (SessionRegistry registry = newRegistry()) {
                SessionId second = created(registry.create(Optional.empty()));

                Shell first = registry.currentShell();
                Shell other = registry.shellOf(second).orElseThrow();

                assertThat(first).isNotSameAs(other);
                assertThat(other.snippetStore().all()).isEmpty();
            }
        }
    }

    @Nested
    class AliasGrammar {

        @Test
        @DisplayName("a duplicate alias is refused before anything is created")
        void duplicateAliasIsRefused() {
            try (SessionRegistry registry = newRegistry()) {
                SessionRegistry.CreateResult result = registry.create(Optional.of(SessionRegistry.INITIAL_ALIAS));

                assertThat(result).isInstanceOf(SessionRegistry.CreateResult.Refused.class);
                assertThat(registry.size()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("an all-digit alias is refused - indistinguishable from a bare id")
        void allDigitAliasIsRefused() {
            try (SessionRegistry registry = newRegistry()) {
                SessionRegistry.CreateResult result = registry.create(Optional.of("42"));

                assertThat(result).isInstanceOf(SessionRegistry.CreateResult.Refused.class);
                assertThat(registry.size()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("an alias starting with a reserved character (#, $, -, /) is refused")
        void reservedStartCharacterIsRefused() {
            try (SessionRegistry registry = newRegistry()) {
                for (String alias : new String[] {"#api", "$api", "-api", "/api"}) {
                    SessionRegistry.CreateResult result = registry.create(Optional.of(alias));
                    assertThat(result).as(alias).isInstanceOf(SessionRegistry.CreateResult.Refused.class);
                }
                assertThat(registry.size()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("an alias naming a /session subcommand is refused")
        void reservedSubcommandNameIsRefused() {
            try (SessionRegistry registry = newRegistry()) {
                SessionRegistry.CreateResult result = registry.create(Optional.of("close"));

                assertThat(result).isInstanceOf(SessionRegistry.CreateResult.Refused.class);
                assertThat(registry.size()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("the reserved-word comparison is case-insensitive, since aliases are typed")
        void reservedWordComparisonIsCaseInsensitive() {
            try (SessionRegistry registry = newRegistry()) {
                SessionRegistry.CreateResult result = registry.create(Optional.of("CLOSE"));

                assertThat(result).isInstanceOf(SessionRegistry.CreateResult.Refused.class);
            }
        }

        @Test
        @DisplayName("a valid alias is accepted and shown on the session")
        void validAliasIsAccepted() {
            try (SessionRegistry registry = newRegistry()) {
                SessionId id = created(registry.create(Optional.of("api")));

                assertThat(registry.aliasOf(id)).contains("api");
            }
        }
    }

    @Nested
    class Lifecycle {

        @Test
        @DisplayName("the last session cannot be closed")
        void lastSessionCannotBeClosed() {
            try (SessionRegistry registry = newRegistry()) {
                SessionRegistry.CloseResult result = registry.close(registry.current());

                assertThat(result).isInstanceOf(SessionRegistry.CloseResult.Refused.class);
                assertThat(registry.size()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("closing a session that is not current leaves the current target unchanged")
        void closingANonCurrentSessionLeavesCurrentUnchanged() {
            try (SessionRegistry registry = newRegistry()) {
                SessionId first = registry.current();
                SessionId second = created(registry.create(Optional.empty()));

                SessionRegistry.CloseResult result = registry.close(second);

                assertThat(result).isInstanceOfSatisfying(SessionRegistry.CloseResult.Closed.class,
                        closed -> assertThat(closed.newCurrent()).isEmpty());
                assertThat(registry.current()).isEqualTo(first);
            }
        }

        @Test
        @DisplayName("closing the current target names the new one, falling back to any survivor "
                + "when none was ever switched to")
        void closingTheCurrentTargetNamesTheNewOne() {
            try (SessionRegistry registry = newRegistry()) {
                SessionId first = registry.current();
                SessionId second = created(registry.create(Optional.empty()));

                SessionRegistry.CloseResult result = registry.close(first);

                assertThat(result).isInstanceOfSatisfying(SessionRegistry.CloseResult.Closed.class,
                        closed -> assertThat(closed.newCurrent()).contains(second));
                assertThat(registry.current()).isEqualTo(second);
            }
        }

        @Test
        @DisplayName("closing the current target prefers the most recently switched-to survivor")
        void closingTheCurrentTargetPrefersTheMostRecentlySwitchedToSurvivor() {
            try (SessionRegistry registry = newRegistry()) {
                SessionId first = registry.current();
                SessionId second = created(registry.create(Optional.empty()));
                SessionId third = created(registry.create(Optional.empty()));

                registry.switchTo(third);
                registry.switchTo(second);
                registry.switchTo(first);

                SessionRegistry.CloseResult result = registry.close(first);

                assertThat(result).isInstanceOfSatisfying(SessionRegistry.CloseResult.Closed.class,
                        closed -> assertThat(closed.newCurrent()).contains(second));
            }
        }

        @Test
        @DisplayName("creating a session never changes the current target")
        void creatingASessionNeverChangesCurrent() {
            try (SessionRegistry registry = newRegistry()) {
                SessionId first = registry.current();
                registry.create(Optional.empty());

                assertThat(registry.current()).isEqualTo(first);
            }
        }

        @Test
        @DisplayName("switchTo moves the current target and reports success")
        void switchToMovesCurrent() {
            try (SessionRegistry registry = newRegistry()) {
                SessionId second = created(registry.create(Optional.empty()));

                assertThat(registry.switchTo(second)).isTrue();
                assertThat(registry.current()).isEqualTo(second);
            }
        }

        @Test
        @DisplayName("switchTo refuses an id that names no live session")
        void switchToRefusesAnUnknownId() {
            try (SessionRegistry registry = newRegistry()) {
                assertThat(registry.switchTo(new SessionId(99))).isFalse();
                assertThat(registry.current()).isEqualTo(new SessionId(1));
            }
        }
    }

    @Nested
    class Resolution {

        @Test
        @DisplayName("a numeric token, with or without '#', resolves to that id")
        void numericTokenResolvesToId() {
            try (SessionRegistry registry = newRegistry()) {
                assertThat(registry.resolve("1")).contains(new SessionId(1));
                assertThat(registry.resolve("#1")).contains(new SessionId(1));
            }
        }

        @Test
        @DisplayName("an alias token resolves case-insensitively")
        void aliasTokenResolvesCaseInsensitively() {
            try (SessionRegistry registry = newRegistry()) {
                assertThat(registry.resolve("LOCAL")).contains(new SessionId(1));
            }
        }

        @Test
        @DisplayName("a token naming no live session or alias resolves to empty")
        void unknownTokenResolvesToEmpty() {
            try (SessionRegistry registry = newRegistry()) {
                assertThat(registry.resolve("nope")).isEmpty();
                assertThat(registry.resolve("99")).isEmpty();
            }
        }
    }
}
