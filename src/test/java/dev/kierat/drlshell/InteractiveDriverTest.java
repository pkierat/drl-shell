package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code InteractiveDriver} (US-01, US-02), driven against a real {@link Shell} through an
 * in-memory {@link Terminal} rather than a real one — {@code ShadedJarIT} cannot exercise this
 * class at all, since every subprocess launch there runs non-interactively (US-35's own
 * finding: {@code ProcessBuilder}'s stdin is always a pipe).
 */
class InteractiveDriverTest {

    @Test
    @DisplayName("M6 milestone review: a line's own leading indentation reaches Shell.execute "
            + "unchanged, and so survives into the stored snippet — seen failing first against "
            + "the pre-fix InteractiveDriver, which called String.strip() before ever calling "
            + "Shell.execute, the milestone plan's own <<m-content>> finding "
            + "(\"Is /list <id>'s 'verbatim' source verbatim? No.\")")
    void indentationSurvivesIntoTheStoredSnippet() throws Exception {
        String script = String.join("\n",
                "declare Person",
                "    name : String",
                "end",
                "/exit") + "\n";

        try (Shell shell = new Shell()) {
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            int exitCode;
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                    .system(false)
                    .dumb(true)
                    .build()) {
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                PrintWriter out = terminal.writer();
                exitCode = new InteractiveDriver(shell, reader, out, false, true).run();
            }

            assertThat(exitCode).isZero();
            Outcome outcome = shell.execute("/list 1").orElseThrow();
            assertThat(outcome).isInstanceOf(Outcome.SnippetShown.class);
            assertThat(((Outcome.SnippetShown) outcome).source()).contains("\n    name : String\n");
        }
    }

    @Test
    @DisplayName("US-31 task T5's own first failing test: a multi-line snippet fed one line at "
            + "a time — the driver's own actual call pattern — mirrors into the bound JLine "
            + "History as exactly one entry, not one per physical line")
    void multiLineSnippetMirrorsAsOneJLineHistoryEntry() throws Exception {
        String script = String.join("\n",
                "declare Person",
                "    name : String",
                "end",
                "/insert Person(name = \"Ann\")",
                "/exit") + "\n";

        try (Shell shell = new Shell()) {
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            SessionHistory jlineHistory = new SessionHistory();
            int exitCode;
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                    .system(false)
                    .dumb(true)
                    .build()) {
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).history(jlineHistory).build();
                PrintWriter out = terminal.writer();
                exitCode = new InteractiveDriver(shell, reader, out, false, true).run();
            }

            assertThat(exitCode).isZero();
            assertThat(jlineHistory.size())
                    .as("one entry for the 3-line declare block, one for the /insert — not five")
                    .isEqualTo(2);
            assertThat(jlineHistory.get(0)).isEqualTo("declare Person\n    name : String\nend");
            assertThat(jlineHistory.get(1)).isEqualTo("/insert Person(name = \"Ann\")");
        }
    }
}
