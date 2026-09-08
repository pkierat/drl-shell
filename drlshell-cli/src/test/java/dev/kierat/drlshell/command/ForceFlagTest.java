package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * {@code US-56}'s {@code T-4}: one implementation, both positions - leading and trailing - and
 * {@code --force} appearing inside a pattern's own text is left untouched.
 */
class ForceFlagTest {

    @Test
    void bareForceStripsToEmpty() {
        ForceFlag.Stripped result = ForceFlag.strip("--force");

        assertThat(result.forced()).isTrue();
        assertThat(result.remaining()).isEmpty();
    }

    @Test
    void leadingForceIsStripped() {
        ForceFlag.Stripped result = ForceFlag.strip("--force $1 $2");

        assertThat(result.forced()).isTrue();
        assertThat(result.remaining()).isEqualTo("$1 $2");
    }

    @Test
    void trailingForceIsStripped() {
        ForceFlag.Stripped result = ForceFlag.strip("$1 $2 --force");

        assertThat(result.forced()).isTrue();
        assertThat(result.remaining()).isEqualTo("$1 $2");
    }

    @Test
    void noForceLeavesTheArgumentUntouched() {
        ForceFlag.Stripped result = ForceFlag.strip("$1 $2");

        assertThat(result.forced()).isFalse();
        assertThat(result.remaining()).isEqualTo("$1 $2");
    }

    @Test
    void forceInsideAPatternsOwnTextIsLeftAlone() {
        ForceFlag.Stripped result = ForceFlag.strip("Person(name = \"--force\")");

        assertThat(result.forced()).isFalse();
        assertThat(result.remaining()).isEqualTo("Person(name = \"--force\")");
    }

    @Test
    void bothPositionsAtOnceOnlyStripOne() {
        // Not a documented combination - only asserts this does not corrupt the remainder when
        // --force happens to also be the very last token after the leading one is removed.
        ForceFlag.Stripped result = ForceFlag.strip("--force --force");

        assertThat(result.forced()).isTrue();
        assertThat(result.remaining()).isEqualTo("--force");
    }
}
