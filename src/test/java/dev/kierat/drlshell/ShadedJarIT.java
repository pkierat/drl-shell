package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards the distributable artifact (US-32).
 *
 * <p>Unit tests run against the plain Maven classpath and so cannot see shading mistakes.
 * Two such mistakes are easy to make and silent: losing the merge of
 * {@code META-INF/services/org.drools.wiring.api.ComponentsSupplier}, which breaks the
 * engine's component wiring at runtime, and reading the engine version from a package
 * manifest, which in a shaded jar reports the shell's own version instead.
 */
class ShadedJarIT {

    private static final Path JAR = Path.of("target", "drlshell.jar");
    private static final String JAVA = Path.of(System.getProperty("java.home"), "bin", "java").toString();

    @TempDir
    Path tempDir;

    @BeforeAll
    static void jarWasBuilt() {
        assertThat(JAR).as("run `mvn package` before the integration tests").isRegularFile();
    }

    @Test
    @DisplayName("--version reports the engine version, not the shell's own")
    void versionReportsTheEngineVersion() throws Exception {
        Result result = launch("", "--version");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
                .contains("drlshell")
                .containsPattern("drools 10\\.\\d+\\.\\d+");
    }

    @Test
    @DisplayName("empty piped input exits cleanly, 0, with nothing to run — US-35: "
            + "ProcessBuilder's own stdin is always a pipe, never a real tty, so every launch "
            + "in this class runs non-interactively since that story shipped; testing the "
            + "banner/prompt that only a genuine interactive terminal prints is therefore out "
            + "of this class's reach (P-9: tests must not depend on a real TTY) — DrlShell"
            + "Test.bannerNamesShellEngineAndJava() still pins the banner's own text")
    void emptyPipedInputExitsCleanly() throws Exception {
        Result result = launch("");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).doesNotContain("DRLShell").doesNotContain(DrlShell.PROMPT.strip());
    }

    @Test
    @DisplayName("T9's first failing test, re-pointed at US-35's own non-interactive path: "
            + "declaring a type through the packaged jar prints the US-07 confirmation and "
            + "exits 0 — no prompt, since piped input never reaches InteractiveDriver anymore")
    void declaringATypePrintsTheUs07ConfirmationThroughTheJar() throws Exception {
        Result result = launch("declare Person\n    name : String\n    age  : int\nend\n");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
                .doesNotContain(DrlShell.CONTINUATION_PROMPT.strip())
                .contains("Declared type Person(name: String, age: int)");
    }

    @Test
    @DisplayName("a rejected snippet reports the error and the session is still usable "
            + "afterwards — P-6, exercised against the jar, not only the classpath. "
            + "--keep-going, since US-35's own default now stops at the first failure and "
            + "this test's point is what happens on the far side of one, not whether it stops")
    void aRejectedSnippetReportsTheErrorAndTheJarKeepsRunning() throws Exception {
        Result result = launch("""
                declare Dog extends Mammal
                    breed : String
                end
                declare Person
                    name : String
                end
                """, "--keep-going");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output())
                .contains("Error:")
                .contains("Declared type Person(name: String)");
    }

    @Test
    @DisplayName("--drl is accepted but not implemented, and fails rather than being "
            + "silently ignored (P-7, P-11)")
    void unimplementedOptionsFailRatherThanBeingIgnored() throws Exception {
        Result result = launch("", "--drl", "irrelevant.drl");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("--drl").contains("not implemented");
    }

    @Test
    @DisplayName("US-35: -f runs a script file to completion, no hang, exit 0 — the "
            + "milestone plan's own reproduced defect, run with a real timeout so a "
            + "regression cannot pass by hanging silently")
    void scriptFileRunsToCompletionWithoutHanging() throws Exception {
        Path script = tempDir.resolve("scenario.dsh");
        Files.writeString(script, """
                declare Person name : String; age : int; end
                rule "adult" when $p : Person(age >= 18) then System.out.println($p.getName()); end
                /insert Person(name = "Ann", age = 30)
                /fire
                /query Person($n : name)
                """);

        SplitResult result = launchSplit("", "-f", script.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("Ann").contains("1 row(s)");
        assertThat(result.stdout()).doesNotContain(DrlShell.PROMPT.strip());
        assertThat(result.stdout()).doesNotContain("DRLShell");
    }

    @Test
    @DisplayName("US-35: a piped stdin with no -f runs in the same non-interactive mode — "
            + "no banner, no prompt")
    void pipedStdinRunsNonInteractively() throws Exception {
        SplitResult result = launchSplit("""
                declare Person name : String; age : int; end
                /insert Person(name = "Ann", age = 30)
                """);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("$1  Person(name=\"Ann\", age=30)");
        assertThat(result.stdout()).doesNotContain(DrlShell.PROMPT.strip());
        assertThat(result.stdout()).doesNotContain("DRLShell");
    }

    @Test
    @DisplayName("US-35: a failing line's error reaches standard error, naming the file and "
            + "line, execution stops at the first failure, and the process exits non-zero")
    void failureIsSignalledOnStderrAndStopsExecution() throws Exception {
        Path script = tempDir.resolve("fail.dsh");
        Files.writeString(script, """
                declare Person age : int; end
                declare Broken age : notAType; end
                /insert Person(age = 30)
                """);

        SplitResult result = launchSplit("", "-f", script.toString());

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("fail.dsh:2:");
        assertThat(result.stdout())
                .as("execution must stop at the first failure — the /insert on line 3 never runs")
                .doesNotContain("$1");
        assertThat(result.stdout()).doesNotContain("Error:");
        assertThat(result.stderr()).doesNotContain("$1");
    }

    @Test
    @DisplayName("US-35: --keep-going continues past a failure; the process still exits "
            + "non-zero")
    void keepGoingContinuesPastAFailure() throws Exception {
        Path script = tempDir.resolve("fail.dsh");
        Files.writeString(script, """
                declare Person age : int; end
                declare Broken age : notAType; end
                /insert Person(age = 30)
                """);

        SplitResult result = launchSplit("", "-f", script.toString(), "--keep-going");

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("fail.dsh:2:");
        assertThat(result.stdout()).contains("$1");
    }

    @Test
    @DisplayName("US-35: comments and blank lines are ignored in a script")
    void commentsAndBlankLinesAreIgnored() throws Exception {
        Path script = tempDir.resolve("comments.dsh");
        Files.writeString(script, """
                // a leading comment
                # a hash comment

                declare Person
                    // a field-block comment
                    age : int
                end
                """);

        SplitResult result = launchSplit("", "-f", script.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("Declared type Person(age: int)");
    }

    @Test
    @DisplayName("US-35: a missing -f file fails cleanly with no hang, before any Shell "
            + "is even constructed")
    void aMissingScriptFileFailsCleanly() throws Exception {
        SplitResult result = launchSplit("", "-f", tempDir.resolve("no-such.dsh").toString());

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.stderr()).contains("no-such.dsh");
    }

    @Test
    @DisplayName("the ComponentsSupplier service files of every wiring module are merged")
    void componentsSupplierServicesAreMerged() throws Exception {
        List<String> providers = readEntry("META-INF/services/org.drools.wiring.api.ComponentsSupplier")
                .lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();

        assertThat(providers)
                .as("a lost merge here leaves the engine unable to wire itself up")
                .hasSizeGreaterThan(1)
                .allSatisfy(provider -> assertThat(provider).startsWith("org.drools.wiring."));
    }

    @Test
    @DisplayName("the engine's own configuration files survive shading")
    void engineConfigurationFilesSurvive() throws Exception {
        try (JarFile jar = new JarFile(JAR.toFile())) {
            List<String> confs = jar.stream()
                    .map(JarEntry::getName)
                    .filter(name -> name.startsWith("META-INF/kie") && name.endsWith(".conf"))
                    .toList();

            assertThat(confs)
                    .as("Drools 10 ships one distinctly named conf per module; an upgrade that "
                            + "reverted to a shared name would need an AppendingTransformer")
                    .contains("META-INF/kie.default.properties.conf",
                            "META-INF/kie.default.mvel.properties.conf");
        }
    }

    @Test
    @DisplayName("the engine version resource is readable from inside the shaded jar")
    void versionResourceSurvives() throws Exception {
        assertThat(readEntry("drools.versions.properties")).contains("drools.version=10.");
    }

    private static String readEntry(String name) throws IOException {
        try (JarFile jar = new JarFile(JAR.toFile())) {
            JarEntry entry = jar.getJarEntry(name);
            assertThat(entry).as("jar entry %s", name).isNotNull();
            try (InputStream in = jar.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    /** Runs the shaded jar with the given arguments, feeding {@code stdin} and capturing all output. */
    private static Result launch(String stdin, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(JAVA, "-jar", JAR.toString()));
        command.addAll(List.of(args));

        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try (var toShell = process.getOutputStream()) {
            toShell.write(stdin.getBytes(StandardCharsets.UTF_8));
        }

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        process.getInputStream().transferTo(captured);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the shell must not hang").isTrue();

        return new Result(process.exitValue(), captured.toString(StandardCharsets.UTF_8));
    }

    private record Result(int exitCode, String output) {
    }

    /**
     * {@link #launch}'s sibling for US-35's own stdout-versus-stderr scenarios, which need
     * the two streams told apart — {@link #launch} deliberately merges them, correct for
     * every story before this one, wrong for this one. Both streams are drained on their own
     * thread concurrently with writing stdin, the standard {@code ProcessBuilder} precaution
     * against a full pipe buffer deadlocking the child process.
     */
    private static SplitResult launchSplit(String stdin, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(JAVA, "-jar", JAR.toString()));
        command.addAll(List.of(args));

        Process process = new ProcessBuilder(command).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Thread outPump = new Thread(() -> drain(process.getInputStream(), out));
        Thread errPump = new Thread(() -> drain(process.getErrorStream(), err));
        outPump.start();
        errPump.start();
        try (var toShell = process.getOutputStream()) {
            toShell.write(stdin.getBytes(StandardCharsets.UTF_8));
        }

        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the shell must not hang").isTrue();
        outPump.join();
        errPump.join();

        return new SplitResult(process.exitValue(),
                out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static void drain(InputStream in, ByteArrayOutputStream sink) {
        try {
            in.transferTo(sink);
        } catch (IOException ignored) {
            // The process ended; whatever it had already written is what matters.
        }
    }

    private record SplitResult(int exitCode, String stdout, String stderr) {
    }
}
