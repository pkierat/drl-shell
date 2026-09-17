package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * {@code M24 T-3}'s {@code d-forever}: "{@code --wait forever} is refused where nobody is present
 * to interrupt it" (Settings' own {@code DEFAULT_WAIT}'s Javadoc points here). Proved in script
 * mode - {@link Shell#disableConfirmations()}, exactly what {@code ScriptDriver} calls once
 * before the first line runs - rather than merely argued, per this plan's own instruction that
 * this scenario be "seen red first."
 */
class WaitForeverRefusalTest {

    @Test
    void setWaitForeverIsRefusedWhenNobodyCanInterruptIt() {
        try (Shell shell = new Shell()) {
            shell.disableConfirmations();

            Outcome result = shell.execute("/set wait forever").orElseThrow();

            assertThat(result).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("nobody is present"));
            assertThat(shell.waitSetting()).as("the setting must stay unset, not silently applied").isEmpty();
        }
    }

    @Test
    void setWaitForeverSucceedsInteractively() {
        try (Shell shell = new Shell()) {
            Outcome result = shell.execute("/set wait forever").orElseThrow();

            assertThat(result).isInstanceOf(Outcome.SettingChanged.class);
            assertThat(shell.waitSetting()).isEqualTo("forever");
        }
    }

    @Test
    void explicitWaitForeverOnACommandIsRefusedWhenNobodyCanInterruptIt() {
        try (Shell shell = new Shell()) {
            shell.disableConfirmations();

            Optional<Outcome> result = shell.execute("/agenda --wait forever");

            assertThat(result.orElseThrow()).isInstanceOfSatisfying(Outcome.NoOp.class,
                    noOp -> assertThat(noOp.explanation()).contains("nobody is present"));
        }
    }

    @Test
    void explicitWaitForeverOnACommandSucceedsInteractively() {
        try (Shell shell = new Shell()) {
            Optional<Outcome> result = shell.execute("/agenda --wait forever");

            assertThat(result.orElseThrow()).isInstanceOf(Outcome.AgendaListed.class);
        }
    }

    @Test
    void aBoundedWaitIsAcceptedEvenWhenNobodyCanInterruptIt() {
        try (Shell shell = new Shell()) {
            shell.disableConfirmations();

            Optional<Outcome> result = shell.execute("/agenda --wait 24h");

            assertThat(result.orElseThrow()).as("a bound nobody expects to be reached is still a bound")
                    .isInstanceOf(Outcome.AgendaListed.class);
        }
    }

    @Test
    void theImplicitScriptDefaultIsNeverRefused() {
        try (Shell shell = new Shell()) {
            shell.disableConfirmations();

            Optional<Outcome> result = shell.execute("/agenda");

            assertThat(result.orElseThrow()).as("a script's own default is bounded, never forever, so it never "
                    + "trips the refusal this test would otherwise catch").isInstanceOf(Outcome.AgendaListed.class);
        }
    }

    @Test
    void theImplicitInteractiveDefaultIsNeverRefusedEither() {
        try (Shell shell = new Shell()) {
            Optional<Outcome> result = shell.execute("/agenda");

            assertThat(result.orElseThrow()).as("an implicit 'forever' is not the same as typing it - only an "
                    + "explicit --wait forever or /set wait forever is ever refused")
                    .isInstanceOf(Outcome.AgendaListed.class);
        }
    }
}
