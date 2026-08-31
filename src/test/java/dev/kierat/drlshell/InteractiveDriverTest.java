package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code InteractiveDriver} (US-01, US-02), driven against a real {@link Shell} through an
 * in-memory {@link Terminal} rather than a real one — {@code ShadedJarIT} cannot exercise this
 * class at all, since every subprocess launch there runs non-interactively (US-35's own
 * finding: {@code ProcessBuilder}'s stdin is always a pipe).
 */
class InteractiveDriverTest {

    @TempDir
    Path tempDir;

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
    @DisplayName("US-33 task T6: the prompt gains a pending-work marker after a fact changes, "
            + "and loses it again once /fire consumes everything - InteractiveDriverTest is "
            + "this scenario's acceptance proof instead of a Cucumber feature, since the "
            + "prompt string is InteractiveDriver's own and Shell.execute never returns it "
            + "(D-7), the same substitution US-34's own persistence scenarios already made")
    void promptGainsAndLosesThePendingWorkMarker() throws Exception {
        // Asserts directly against InteractiveDriver.promptFor(shell) rather than a captured
        // terminal stream: measured while writing this test that a dumb Terminal does not echo
        // the literal prompt text this class passes to readLine(prompt) at all - it substitutes
        // its own fixed "=>...." placeholder, the identical class of rendering limitation this
        // suite's own indentation/history tests never needed to hit, since neither asserts on
        // prompt *text*. promptFor is exactly the function InteractiveDriver.run()'s own loop
        // calls to compute what it passes to readLine, so this is the real decision, not a
        // simulation of it.
        try (Shell shell = new Shell()) {
            assertThat(InteractiveDriver.promptFor(shell)).isEqualTo(DrlShell.PROMPT);

            shell.execute("declare Person\n    age : int\nend");
            shell.execute("rule \"r1\" when $p : Person(age >= 0) then end");
            shell.execute("rule \"r2\" when $p : Person(age >= 0) then end");
            shell.execute("/insert Person(age = 30)");
            assertThat(InteractiveDriver.promptFor(shell)).isEqualTo("*" + DrlShell.PROMPT);

            shell.execute("/fire 1");
            assertThat(InteractiveDriver.promptFor(shell))
                    .as("one of the two matching activations is still unfired")
                    .isEqualTo("*" + DrlShell.PROMPT);

            shell.execute("/fire");
            assertThat(InteractiveDriver.promptFor(shell)).isEqualTo(DrlShell.PROMPT);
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

    @Test
    @DisplayName("US-34: two independent sessions sharing a persisted history file — "
            + "the second session's Up-arrow-reachable history holds the first session's own "
            + "input, verbatim, while the second session's own Shell starts with nothing: no "
            + "definitions, no facts, only the text of what was typed survives (docs/tasks/M7/"
            + "us-34.adoc), the acceptance proof this story has instead of a Cucumber feature "
            + "(nothing about a persisted file surfaces through Shell.execute, D-7)")
    void aSecondSessionRecallsTheFirstSessionsInputButNotItsState() throws Exception {
        Path historyFile = tempDir.resolve("history");
        HistoryPersistence persistence = HistoryPersistence.withCap(historyFile, 1000);

        String firstScript = String.join("\n",
                "declare Person",
                "    name : String",
                "end",
                "/insert Person(name = \"Ann\")",
                "/exit") + "\n";
        try (Shell firstShell = new Shell()) {
            runOneSession(firstShell, firstScript, persistence);
        }

        String secondScript = "/exit\n";
        try (Shell secondShell = new Shell()) {
            SessionHistory secondHistory = runOneSession(secondShell, secondScript, persistence);

            assertThat(secondHistory.size())
                    .as("both of the first session's own recorded units, reloaded")
                    .isEqualTo(2);
            assertThat(secondHistory.get(secondHistory.first()))
                    .isEqualTo("declare Person\n    name : String\nend");
            assertThat(secondHistory.get(secondHistory.first() + 1))
                    .isEqualTo("/insert Person(name = \"Ann\")");

            assertThat(secondShell.execute("/list").orElseThrow())
                    .as("no definition carried over — only the text of what was typed did")
                    .isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                            listed -> assertThat(listed.snippets()).isEmpty());
            assertThat(secondShell.execute("/facts").orElseThrow())
                    .as("no fact carried over either")
                    .isInstanceOfSatisfying(Outcome.FactsListed.class,
                            shown -> assertThat(shown.rows()).isEmpty());
        }
    }

    @Test
    @DisplayName("US-13 end to end: /edit through a real InteractiveDriver, a real (dumb) "
            + "Terminal and a real subprocess wired in as $EDITOR — no mock of any of the "
            + "three, only the editor command itself is a stand-in for a real one")
    void editThroughTheRealDriverAndARealSubprocessDefinesTheType() throws Exception {
        Path savedContent = tempDir.resolve("saved.drl");
        Files.writeString(savedContent, "declare Widget\n    code : String\nend");

        String script = String.join("\n", "/edit", "/exit") + "\n";

        try (Shell shell = new Shell()) {
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            int exitCode;
            try (Terminal terminal = TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                    .system(false)
                    .dumb(true)
                    .build()) {
                shell.enableInteractiveEditing(new TerminalEditorInvoker(terminal,
                        name -> "EDITOR".equals(name) ? "cp " + savedContent : null, List.of("true")));
                LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
                PrintWriter out = terminal.writer();
                exitCode = new InteractiveDriver(shell, reader, out, false, true).run();
            }

            assertThat(exitCode).isZero();
            assertThat(shell.factType("Widget"))
                    .as("the subprocess-edited, saved text was submitted for compilation")
                    .isNotNull();
        }
    }

    private SessionHistory runOneSession(Shell shell, String script, HistoryPersistence persistence)
            throws Exception {
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        SessionHistory jlineHistory = new SessionHistory();
        try (Terminal terminal = TerminalBuilder.builder()
                .streams(new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)), captured)
                .system(false)
                .dumb(true)
                .build()) {
            LineReaderBuilder builder = LineReaderBuilder.builder().terminal(terminal).history(jlineHistory);
            persistence.configure(builder);
            LineReader reader = builder.build();
            PrintWriter out = terminal.writer();
            persistence.attachAndVerify(jlineHistory, reader, out);
            new InteractiveDriver(shell, reader, out, false, true).run();
            persistence.saveOnExit(jlineHistory);
        }
        return jlineHistory;
    }
}
