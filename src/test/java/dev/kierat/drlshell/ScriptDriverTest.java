package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code ScriptDriver} (US-35, `docs/tasks/M6/us-35.adoc` task T5) - driven against a real
 * {@link Shell}, streams captured through in-memory {@link StringWriter}s rather than the
 * real process streams `ShadedJarIT`'s own subprocess-level tests exercise; this class
 * proves the driver's own logic (stop/continue, stream routing, confirmation refusal),
 * `ShadedJarIT` proves it wired correctly into the packaged jar.
 */
class ScriptDriverTest {

    private final Shell shell = new Shell();
    private final StringWriter outBuffer = new StringWriter();
    private final StringWriter errBuffer = new StringWriter();
    private final PrintWriter out = new PrintWriter(outBuffer);
    private final PrintWriter err = new PrintWriter(errBuffer);

    @AfterEach
    void closeShell() {
        shell.close();
    }

    @Test
    @DisplayName("T5's own first failing test: a failing line's message reaches stderr, "
            + "nothing from a later line reaches either stream, and run() returns non-zero")
    void aFailureStopsExecutionAndReachesStderrOnly() {
        ScriptDriver driver = new ScriptDriver(shell, "scenario.dsh", List.of(
                "declare Person",
                "    age : int",
                "end",
                "declare Broken",
                "    age : notAType",
                "end",
                "/insert Person(age = 30)"), false, out, err, false);

        int exitCode = driver.run();

        assertThat(exitCode).isNotZero();
        assertThat(errBuffer.toString()).contains("scenario.dsh:4:");
        assertThat(outBuffer.toString()).as("the /insert on line 7 never ran").doesNotContain("$1");
        assertThat(errBuffer.toString()).doesNotContain("$1");
    }

    @Test
    @DisplayName("keepGoing = true runs every line, the failure still reaches stderr, exit "
            + "is still non-zero")
    void keepGoingRunsEveryLine() {
        ScriptDriver driver = new ScriptDriver(shell, "scenario.dsh", List.of(
                "declare Person",
                "    age : int",
                "end",
                "declare Broken",
                "    age : notAType",
                "end",
                "/insert Person(age = 30)"), true, out, err, false);

        int exitCode = driver.run();

        assertThat(exitCode).isNotZero();
        assertThat(errBuffer.toString()).contains("scenario.dsh:4:");
        assertThat(outBuffer.toString()).contains("$1");
    }

    @Test
    @DisplayName("US-35's own \"Interactive-only commands degrade cleanly\": a script using "
            + "/edit is skipped with a warning, not treated as a failure, and the rest of the "
            + "script keeps running with no --keep-going needed")
    void interactiveOnlyCommandDegradesCleanlyInAScript() {
        ScriptDriver driver = new ScriptDriver(shell, "scenario.dsh", List.of(
                "/edit",
                "declare Person",
                "    age : int",
                "end"), false, out, err, false);

        int exitCode = driver.run();

        assertThat(exitCode).as("skipped, not failed - the script ran to completion").isZero();
        assertThat(errBuffer.toString()).as("a warning, never an error").isEmpty();
        assertThat(outBuffer.toString()).contains("interactive");
        assertThat(shell.factType("Person")).as("the rest of the script still ran").isNotNull();
    }

    @Test
    @DisplayName("a clean script returns 0, with every confirmation on stdout and nothing "
            + "on stderr")
    void aCleanScriptReturnsZero() {
        ScriptDriver driver = new ScriptDriver(shell, "scenario.dsh", List.of(
                "declare Person",
                "    age : int",
                "end",
                "/insert Person(age = 30)"), false, out, err, false);

        int exitCode = driver.run();

        assertThat(exitCode).isZero();
        assertThat(errBuffer.toString()).isEmpty();
        assertThat(outBuffer.toString()).contains("Declared type Person").contains("$1");
    }

    @Test
    @DisplayName("R5: /set table.max-width takes effect immediately in script mode, not only "
            + "interactively - the very next rendered line honours it")
    void setTableMaxWidthTakesEffectImmediatelyInScriptMode() {
        String wideValue = "A".repeat(120);
        ScriptDriver driver = new ScriptDriver(shell, "scenario.dsh", List.of(
                "declare Wide",
                "    a : String",
                "end",
                "/insert Wide(a = \"" + wideValue + "\")",
                "/query Wide()",
                "/set table.max-width 200",
                "/query Wide()"), false, out, err, false);

        int exitCode = driver.run();

        assertThat(exitCode).isZero();
        String[] outputLines = outBuffer.toString().split("\n");
        assertThat(outputLines).as("the first /query, at the default width of 80, truncates the wide value")
                .anySatisfy(line -> assertThat(line).contains("..."));
        assertThat(outBuffer.toString().substring(outBuffer.toString().indexOf("table.max-width = 200")))
                .as("the second /query, after /set table.max-width 200, does not truncate it")
                .doesNotContain("...");
    }

    @Nested
    @DisplayName("disableConfirmations() is actually called")
    class Confirmations {

        @Test
        @DisplayName("a /save needing confirmation inside the script is refused, not left "
                + "pending, and the next line is not consumed as its answer")
        void aConfirmationIsRefusedNotLeftPending(@TempDir Path tempDir) throws IOException {
            Path target = tempDir.resolve("existing.drl");
            Files.writeString(target, "original content");

            ScriptDriver driver = new ScriptDriver(shell, "script.dsh", List.of(
                    "/save " + target,
                    "declare Person",
                    "    age : int",
                    "end"), true, out, err, false);

            int exitCode = driver.run();

            assertThat(exitCode).isNotZero();
            assertThat(errBuffer.toString()).contains("needs confirmation");
            assertThat(outBuffer.toString())
                    .as("the declare that follows still ran as its own line, not as a yes/no answer")
                    .contains("Declared type Person");
            assertThat(Files.readString(target)).isEqualTo("original content");
        }
    }
}
