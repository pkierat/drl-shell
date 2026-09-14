package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.impl.DefaultParser;
import org.jline.reader.impl.LineReaderImpl;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import picocli.CommandLine;

import dev.kierat.drlshell.fixtures.CompiledClasses;
import dev.kierat.drlshell.render.TextRenderer;

class DrlShellTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("a dumb terminal (width 0) falls back to TextRenderer.DEFAULT_TABLE_WIDTH - verified against a real dumb "
            + "terminal, not assumed")
    void aDumbTerminalFallsBackToTheDefaultTableWidth() throws IOException {
        try (Terminal dumb = TerminalBuilder.builder().dumb(true).build()) {
            assertThat(dumb.getWidth()).as("this project's own real-terminal check").isZero();
            assertThat(DrlShell.resolveTableWidth(dumb)).isEqualTo(TextRenderer.DEFAULT_TABLE_WIDTH);
        }
    }


    @Test
    @DisplayName("T-10: the interactive LineReader is built with a SessionAwareCompleter over the whole registry - "
            + "Tab reaches session names, which a ShellCompleter over one Shell cannot see at all")
    void theInteractiveReaderCompletesOverSessionNames() throws IOException {
        try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES);
                Terminal terminal = TerminalBuilder.builder().dumb(true).build()) {
            registry.create(Optional.of("api"));
            LineReader reader = DrlShell.buildLineReader(terminal, registry, new SessionHistory(),
                    HistoryPersistence.withCap(tempDir.resolve("history"), 100));

            Completer completer = ((LineReaderImpl) reader).getCompleter();
            assertThat(completer).isInstanceOf(SessionAwareCompleter.class);

            // Driven the way tab-completion.feature's own scenarios are - the completer called
            // directly, since this project's fake terminal cannot deliver a Tab keypress.
            List<Candidate> candidates = new ArrayList<>();
            String line = "/session ";
            completer.complete(reader, new DefaultParser().parse(line, line.length()), candidates);

            assertThat(candidates.stream().map(Candidate::value))
                    .contains("api", "local", "new", "close");
        }
    }

    @Test
    @DisplayName("the banner names the shell, the engine and the running Java release")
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
    @DisplayName("US-56 T-2: bare --ask falls back to 'all'")
    void bareAskFallsBackToAll() throws Exception {
        assertThat(askOptionField("--ask")).isEqualTo("all");
    }

    @Test
    @DisplayName("US-56 T-2: --ask=local sets 'local'")
    void askEqualsLocalSetsLocal() throws Exception {
        assertThat(askOptionField("--ask=local")).isEqualTo("local");
    }

    @Test
    @DisplayName("US-56 T-2: --ask=rubbish exits non-zero naming the four recognised values, "
            + "from the same source as /set ask's own refusal")
    void askEqualsRubbishExitsNonZeroNamingTheFour() throws IOException {
        Path script = tempDir.resolve("empty.txt");
        Files.writeString(script, "");

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream originalErr = System.err;
        int exitCode;
        try {
            System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
            exitCode = new CommandLine(new DrlShell())
                    .execute("-f", script.toString(), "--ask=rubbish");
        } finally {
            System.setErr(originalErr);
        }

        assertThat(exitCode).isNotZero();
        String message = captured.toString(StandardCharsets.UTF_8);
        assertThat(message).contains("none").contains("local").contains("remote").contains("all");
    }

    @Test
    @DisplayName("post-M19 review (Y5): --ask is case-insensitive, exactly as /set ask already "
            + "is - one setting, two entry points, one answer about what is valid")
    void askOptionIsCaseInsensitiveLikeSetAsk() throws IOException {
        Path script = tempDir.resolve("show-settings.txt");
        Files.writeString(script, "/set\n");

        ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
        ByteArrayOutputStream capturedErr = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        int exitCode;
        try {
            System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(capturedErr, true, StandardCharsets.UTF_8));
            exitCode = new CommandLine(new DrlShell()).execute("-f", script.toString(), "--ask=ALL");
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }

        assertThat(exitCode).isZero();
        assertThat(capturedErr.toString(StandardCharsets.UTF_8)).doesNotContain("--ask must be one of");
        assertThat(capturedOut.toString(StandardCharsets.UTF_8)).containsPattern("ask\\s+all");
    }

    @Test
    @DisplayName("--connector-path splits on ':' exactly as --classpath does, so a connector jar "
            + "can be named beside the jars it needs")
    void connectorPathSplitsOnColon() throws Exception {
        DrlShell shell = new DrlShell();
        new CommandLine(shell).parseArgs("--connector-path", "/one/first.jar:/two/second.jar");

        Field field = DrlShell.class.getDeclaredField("connectorPath");
        field.setAccessible(true);
        assertThat((Path[]) field.get(shell))
                .containsExactly(Path.of("/one/first.jar"), Path.of("/two/second.jar"));
    }

    @Test
    @DisplayName("every entry on --connector-path is searched, and every connector any of them "
            + "registers is reported before any driver runs")
    void connectorsFromEveryEntryOnThePathAreDiscovered() throws Exception {
        Path alpha = fixtureConnector("AlphaConnector", "alpha");
        Path beta = fixtureConnector("BetaConnector", "beta");
        Path script = tempDir.resolve("empty.txt");
        Files.writeString(script, "");

        Launch launch = launch("-f", script.toString(),
                "--connector-path", alpha + ":" + beta, "--quiet");

        assertThat(launch.exitCode()).isZero();
        assertThat(launch.out()).contains("Discovered connector(s): alpha, beta");
    }

    @Test
    @DisplayName("an entry that is not there is reported by name and exits 2, before any "
            + "connector on the rest of the path is loaded")
    void aMissingEntryOnTheConnectorPathIsReportedByName() throws Exception {
        Path alpha = fixtureConnector("AlphaConnector", "alpha");
        Path missing = tempDir.resolve("no-such-path");
        Path script = tempDir.resolve("empty.txt");
        Files.writeString(script, "");

        Launch launch = launch("-f", script.toString(),
                "--connector-path", alpha + ":" + missing, "--quiet");

        assertThat(launch.exitCode()).isEqualTo(2);
        assertThat(launch.err()).contains("--connector-path").contains("no such path")
                .contains(missing.toString());
        assertThat(launch.out()).doesNotContain("Discovered connector(s)");
    }

    /** A connector compiled into its own directory under {@link #tempDir}, with its service file. */
    private Path fixtureConnector(String simpleName, String connectorName) throws IOException {
        Path classes = CompiledClasses.intoDirectory(tempDir, "connector-" + simpleName, List.of(
                new CompiledClasses.Unit("com.example." + simpleName, """
                        package com.example;
                        import java.util.Set;
                        import dev.kierat.drlshell.spi.Connector;
                        public final class %s implements Connector {
                            @Override public String name() { return "%s"; }
                            @Override public Set<Mode> supportedModes() { return Set.of(Mode.READ_ONLY); }
                            @Override public AttachResult attach(String address, Mode mode) {
                                return new AttachResult.Refused("fixture never attaches for real");
                            }
                        }
                        """.formatted(simpleName, connectorName))));
        Path serviceFile = classes.resolve("META-INF/services/dev.kierat.drlshell.spi.Connector");
        Files.createDirectories(serviceFile.getParent());
        Files.writeString(serviceFile, "com.example." + simpleName + "\n");
        return classes;
    }

    /** What one in-process {@code CommandLine.execute} answered, with both streams captured. */
    private record Launch(int exitCode, String out, String err) {
    }

    private static Launch launch(String... args) {
        ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
        ByteArrayOutputStream capturedErr = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        int exitCode;
        try {
            System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(capturedErr, true, StandardCharsets.UTF_8));
            exitCode = new CommandLine(new DrlShell()).execute(args);
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        return new Launch(exitCode, capturedOut.toString(StandardCharsets.UTF_8),
                capturedErr.toString(StandardCharsets.UTF_8));
    }

    /** Parses {@code args} and reads the private {@code askOption} field - no terminal needed. */
    private static String askOptionField(String... args) throws Exception {
        DrlShell shell = new DrlShell();
        new CommandLine(shell).parseArgs(args);
        Field field = DrlShell.class.getDeclaredField("askOption");
        field.setAccessible(true);
        return (String) field.get(shell);
    }

    @Test
    @DisplayName("the banner's own promise is kept - /help, the one command-registry "
            + "entry it names, actually resolves in the real Shell() registry. /exit is named "
            + "in the same banner line but is deliberately excluded: InteractiveDriver "
            + "intercepts it before Shell.execute ever runs, so it is not, and is not meant to "
            + "be, a CommandRegistry member")
    void everyRegistryCommandTheBannerNamesResolvesInTheRealRegistry() {
        try (Shell shell = new Shell()) {
            assertThat(shell.commandRegistry().find("help")).isPresent();
        }
    }

    @Test
    @DisplayName("US-32: --classpath splits on the platform's separator, so a Windows drive letter stays in its entry")
    void windowsClasspathKeepsDriveLetters() {
        assertThat(DrlShell.classpathEntries(List.of("C:\\work\\classes;C:\\m2\\x.jar"), ";"))
                .map(Path::toString)
                .containsExactly("C:\\work\\classes", "C:\\m2\\x.jar");
    }

    @Test
    @DisplayName("US-32: on Linux and macOS --classpath still splits on ':', and repeated options keep their order")
    void unixClasspathSplitsOnColonAcrossRepeatedOptions() {
        assertThat(DrlShell.classpathEntries(List.of("a:b.jar", "c"), ":"))
                .map(Path::toString)
                .containsExactly("a", "b.jar", "c");
    }
}
