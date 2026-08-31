package dev.kierat.drlshell;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Callable;

import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import dev.kierat.drlshell.render.TextRenderer;

/**
 * Entry point of DRLShell.
 *
 * <p>Establishes the terminal, the prompt and the exit paths described by US-01 and US-02,
 * and — for an interactive session — hands off to {@link InteractiveDriver}, the seam between
 * this launcher and {@link Shell#execute} (task T9). Script mode ({@code -f}, US-35) and
 * working-memory commands are not implemented yet.
 *
 * @see <a href="../../../../../../../docs/user-stories.adoc">docs/user-stories.adoc</a>
 */
@Command(
        name = "drlshell",
        mixinStandardHelpOptions = true,
        versionProvider = DrlShell.VersionProvider.class,
        description = "An interactive, stateful REPL for the Drools rule engine.")
public final class DrlShell implements Callable<Integer> {

    static final String PROMPT = "drl> ";
    static final String CONTINUATION_PROMPT = "...> ";

    @Option(names = "--drl", paramLabel = "<file>",
            description = "Load definitions from a DRL file before the prompt appears (US-01).")
    private Path drlFile;

    @Option(names = "--classpath", paramLabel = "<path>", split = ":",
            description = "Entries to add to the session classpath (US-04).")
    private Path[] classpath = new Path[0];

    @Option(names = {"-f", "--file"}, paramLabel = "<script>",
            description = "Run a shell script non-interactively and exit (US-35).")
    private Path scriptFile;

    @Option(names = "--keep-going",
            description = "In script mode, continue after a failing line (US-35).")
    private boolean keepGoing;

    @Option(names = "--quiet",
            description = "Suppress per-command confirmations (US-36).")
    private boolean quiet;

    public static void main(String[] args) {
        System.exit(new CommandLine(new DrlShell()).execute(args));
    }

    @Override
    public Integer call() throws Exception {
        List<String> unimplemented = new ArrayList<>();
        if (drlFile != null) {
            unimplemented.add("--drl");
        }
        if (classpath.length > 0) {
            unimplemented.add("--classpath");
        }
        if (!unimplemented.isEmpty()) {
            // An accepted-but-ignored option is a false statement about the command surface
            // (P-7, P-11) — refusing beats silently doing nothing. --keep-going is US-35's
            // own, implemented below; --drl/--classpath stay refused until US-32.
            System.err.println(String.join(", ", unimplemented) + ": not implemented in this version");
            return 2;
        }

        // US-35: -f never needs a Terminal at all — it reads a named file, not standard
        // input — so building one for it is exactly the defect that used to hang forever
        // (TerminalBuilder.system(false) with nothing attached, milestone plan's own
        // <<measurements>>). Read the file first, fail cleanly before any Shell exists if it
        // cannot be read (P-6: nothing to dispose of, no partial run).
        if (scriptFile != null) {
            List<String> lines;
            try {
                lines = Files.readAllLines(scriptFile);
            } catch (IOException e) {
                System.err.println("cannot read " + scriptFile + ": " + e.getMessage());
                return 2;
            }
            return runNonInteractive(scriptFile.toString(), lines);
        }

        // No -f: build the terminal once and let JLine's own detection decide. A piped or
        // redirected stdin resolves to a "dumb" terminal (verified directly against
        // jline-terminal/jline-native before this was written, docs/tasks/M6/us-35.adoc's
        // own measurement) — the same signal resolveTableWidth/colorEnabled already trust
        // below, reused here rather than a second detection mechanism.
        try (Terminal terminal = TerminalBuilder.builder().system(true).build()) {
            if (Terminal.TYPE_DUMB.equals(terminal.getType())) {
                List<String> lines = new BufferedReader(terminal.reader()).lines().toList();
                return runNonInteractive("<stdin>", lines);
            }
            return runInteractive(terminal);
        }
    }

    private Integer runNonInteractive(String sourceName, List<String> lines) {
        try (Shell shell = new Shell()) {
            PrintWriter out = new PrintWriter(System.out, true);
            PrintWriter err = new PrintWriter(System.err, true);
            // A script's own table width is never read from a live terminal — there isn't
            // one — DEFAULT_TABLE_WIDTH is what a dumb/absent terminal already falls back to.
            shell.primeTableMaxWidth(TextRenderer.DEFAULT_TABLE_WIDTH);
            return new ScriptDriver(shell, sourceName, lines, keepGoing, out, err, quiet).run();
        }
    }

    private Integer runInteractive(Terminal terminal) {
        try (Shell shell = new Shell()) {
            PrintWriter out = terminal.writer();
            if (!quiet) {
                out.println(banner());
            }
            LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
            boolean colorEnabled = !Terminal.TYPE_DUMB.equals(terminal.getType())
                    && System.getenv("NO_COLOR") == null;
            // Primed once, from the real terminal, bypassing /set's own Outcome plumbing
            // (US-11a) — Settings itself defaults to TextRenderer.DEFAULT_TABLE_WIDTH, which
            // this overwrites whenever the terminal reports a real width.
            shell.primeTableMaxWidth(resolveTableWidth(terminal));
            return new InteractiveDriver(shell, reader, out, colorEnabled, quiet).run();
        }
    }

    /**
     * A dumb terminal, or output piped to a file, reports width {@code 0} — confirmed against
     * a real dumb terminal (US-25 task T5, P-3), not assumed from JLine's own documentation.
     * {@link TextRenderer#DEFAULT_TABLE_WIDTH} is the documented fallback; the pure renderer
     * itself never reads a {@link Terminal} (D-7).
     */
    static int resolveTableWidth(Terminal terminal) {
        return terminal.getWidth() > 0 ? terminal.getWidth() : TextRenderer.DEFAULT_TABLE_WIDTH;
    }

    public static String banner() {
        return "DRLShell %s  |  Drools %s  |  Java %s%nType /help for a list of commands, /exit to quit."
                .formatted(shellVersion(), droolsVersion(), Runtime.version().feature());
    }

    public static String shellVersion() {
        String version = DrlShell.class.getPackage().getImplementationVersion();
        return version == null ? "dev" : version;
    }

    /**
     * Reads the engine version from {@code drools.versions.properties}, which drools-core
     * ships on the classpath. Deliberately not taken from the {@code kie-api} package's
     * implementation version: in the shaded jar every package resolves against the single
     * merged manifest, which reports the shell's own version instead of the engine's.
     */
    public static String droolsVersion() {
        Properties properties = new Properties();
        try (InputStream in = DrlShell.class.getResourceAsStream("/drools.versions.properties")) {
            if (in == null) {
                return "unknown";
            }
            properties.load(in);
        } catch (IOException e) {
            return "unknown";
        }
        return properties.getProperty("drools.version", "unknown");
    }

    static final class VersionProvider implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            return new String[] {"drlshell " + shellVersion(), "drools " + droolsVersion()};
        }
    }
}
