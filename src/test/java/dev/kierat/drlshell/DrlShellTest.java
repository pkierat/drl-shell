package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;

import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.render.TextRenderer;

class DrlShellTest {

    @Test
    @DisplayName("a dumb terminal (width 0) falls back to TextRenderer.DEFAULT_TABLE_WIDTH "
            + "(US-25 task T5) - verified against a real dumb terminal, not assumed (P-3)")
    void aDumbTerminalFallsBackToTheDefaultTableWidth() throws IOException {
        try (Terminal dumb = TerminalBuilder.builder().dumb(true).build()) {
            assertThat(dumb.getWidth()).as("this project's own real-terminal check").isZero();
            assertThat(DrlShell.resolveTableWidth(dumb)).isEqualTo(TextRenderer.DEFAULT_TABLE_WIDTH);
        }
    }

    @Test
    @DisplayName("the banner names the shell, the engine and the running Java release (US-01)")
    void bannerNamesShellEngineAndJava() {
        assertThat(DrlShell.banner())
                .contains("DRLShell")
                .contains("/help")
                .contains("/exit")
                // the running JVM, not the compilation target: the project needs 21 or newer
                // (maven.compiler.release plus the enforcer), so pinning a literal here would
                // fail on any newer JDK without anything actually being wrong
                .contains("Java " + Runtime.version().feature());
    }

    @Test
    @DisplayName("the engine version is resolvable from the packaged kie-api")
    void droolsVersionIsResolvable() {
        assertThat(DrlShell.droolsVersion()).isNotEqualTo("unknown").startsWith("10.");
    }

    @Test
    @DisplayName("US-05: the banner's own promise is kept - /help, the one command-registry "
            + "entry it names, actually resolves in the real Shell() registry. /exit is named "
            + "in the same banner line but is deliberately excluded: InteractiveDriver "
            + "intercepts it before Shell.execute ever runs, so it is not, and is not meant to "
            + "be, a CommandRegistry member")
    void everyRegistryCommandTheBannerNamesResolvesInTheRealRegistry() {
        try (Shell shell = new Shell()) {
            assertThat(shell.commandRegistry().find("help")).isPresent();
        }
    }
}
