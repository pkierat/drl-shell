package dev.kierat.drlshell;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Callable;

import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import dev.kierat.drlshell.render.JsonRenderer;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Entry point of DRLShell.
 *
 * <p>Establishes the terminal, the prompt and the exit paths described by US-01 and US-02,
 * and — for an interactive session — hands off to {@link InteractiveDriver}, the seam between
 * this launcher and {@link Shell#execute} (task T9). Script mode ({@code -f}/a pipe, US-35)
 * hands off to {@link ScriptDriver} instead.
 *
 * <p>{@code --classpath} and {@code --drl} (US-32) are applied once, in that order, to the one
 * {@link Shell} this method builds, before either driver runs — {@code --classpath} through
 * {@code /classpath add} (US-04), {@code --drl} through {@code /open} (US-30), both already
 * built for the interactive command surface and reused verbatim here rather than duplicated:
 * "one primitive wearing three surfaces", the milestone's own description of `/open`, {@code
 * -f}/a pipe and this launch flag. The order is not arbitrary — a {@code --drl} file naming a
 * type from a {@code --classpath} entry compiles only in that order, and the reverse fails with
 * {@code C-17}'s own misleading diagnostic. A failure in either step is reported and the
 * process exits without starting a driver — a broken {@code --drl}/{@code --classpath} does not
 * silently start a prompt over a half-loaded session.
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

    @Option(names = "--format", paramLabel = "<format>", defaultValue = "text",
            description = "Output format: text (default) or json, for downstream tooling (US-35a).")
    private String formatOption;

    // Parsed from formatOption once, in call(), before either driver or reportStartupOutcome
    // needs it — never re-parsed, and never null past that point.
    private OutputFormat format;

    public static void main(String[] args) {
        System.exit(new CommandLine(new DrlShell()).execute(args));
    }

    @Override
    public Integer call() throws Exception {
        // US-35a: the cheapest possible startup validation, ahead of even -f's own file-read
        // check — neither needs a Shell, but this needs nothing at all, not even a file system
        // call. A plain stderr message and exit 2, the same shape -f's own missing-file check
        // already uses, not picocli's "Usage:" banner: that banner is reserved for a genuinely
        // unknown option (ShadedJarIT's own pinned scenario), and --format is a known option
        // with an out-of-range value, a different claim.
        format = switch (formatOption) {
            case "text" -> OutputFormat.TEXT;
            case "json" -> OutputFormat.JSON;
            default -> null;
        };
        if (format == null) {
            System.err.println("--format must be 'text' or 'json', not '" + formatOption + "'");
            return 2;
        }

        // US-35: -f never needs a Terminal at all — it reads a named file, not standard
        // input — so building one for it is exactly the defect that used to hang forever
        // (TerminalBuilder.system(false) with nothing attached, milestone plan's own
        // <<measurements>>). Read the file first, fail cleanly before any Shell exists if it
        // cannot be read (P-6: nothing to dispose of, no partial run) — unchanged by US-32,
        // which composes only after this check, never before it.
        List<String> scriptLines = null;
        if (scriptFile != null) {
            try {
                scriptLines = Files.readAllLines(scriptFile);
            } catch (IOException e) {
                System.err.println("cannot read " + scriptFile + ": " + e.getMessage());
                return 2;
            }
        }

        try (Shell shell = new Shell()) {
            Optional<Integer> startupFailure = applyStartupOptions(shell);
            if (startupFailure.isPresent()) {
                return startupFailure.get();
            }

            if (scriptFile != null) {
                return runNonInteractive(shell, scriptFile.toString(), scriptLines);
            }

            // No -f: build the terminal once and let JLine's own detection decide. A piped or
            // redirected stdin resolves to a "dumb" terminal (verified directly against
            // jline-terminal/jline-native before this was written, docs/tasks/M6/us-35.adoc's
            // own measurement) — the same signal resolveTableWidth/colorEnabled already trust
            // below, reused here rather than a second detection mechanism.
            try (Terminal terminal = TerminalBuilder.builder().system(true).build()) {
                if (Terminal.TYPE_DUMB.equals(terminal.getType())) {
                    List<String> lines = new BufferedReader(terminal.reader()).lines().toList();
                    return runNonInteractive(shell, "<stdin>", lines);
                }
                return runInteractive(shell, terminal);
            }
        }
    }

    /**
     * US-32: {@code --classpath} entries, then {@code --drl}, applied to {@code shell} through
     * the commands that already exist for them — {@code /classpath add} (US-04) and
     * {@code /open} (US-30) — in that order, before either driver runs. Each step's own
     * {@link Outcome} is rendered exactly as it would be typed at the prompt; a failing step
     * stops here, before any driver starts, and its exit code is returned to the caller.
     *
     * @return the process exit code if startup composition failed, empty to continue
     */
    private Optional<Integer> applyStartupOptions(Shell shell) {
        for (Path entry : classpath) {
            Optional<Integer> failure = reportStartupOutcome(shell.execute("/classpath add " + entry).orElseThrow());
            if (failure.isPresent()) {
                return failure;
            }
        }
        if (drlFile != null) {
            return reportStartupOutcome(shell.execute("/open " + drlFile).orElseThrow());
        }
        return Optional.empty();
    }

    private Optional<Integer> reportStartupOutcome(Outcome outcome) {
        // US-21: no /fire can occur during startup composition (only /classpath add, /open) —
        // the flag defaults false here rather than reading Shell.stackTraceOnRequest(), since
        // no /set has run yet and this call site never renders a FireFailed/
        // AgendaGroupFireFailed outcome.
        String text = format == OutputFormat.JSON
                ? JsonRenderer.render(outcome)
                : TextRenderer.render(outcome,
                        new TextRenderer.Options(false, quiet, TextRenderer.DEFAULT_TABLE_WIDTH)).orElse(null);
        if (text != null) {
            (outcome.isFailure() ? System.err : System.out).println(text);
        }
        return outcome.isFailure() ? Optional.of(1) : Optional.empty();
    }

    private Integer runNonInteractive(Shell shell, String sourceName, List<String> lines) {
        PrintWriter out = new PrintWriter(System.out, true);
        PrintWriter err = new PrintWriter(System.err, true);
        // A script's own table width is never read from a live terminal — there isn't
        // one — DEFAULT_TABLE_WIDTH is what a dumb/absent terminal already falls back to.
        shell.primeTableMaxWidth(TextRenderer.DEFAULT_TABLE_WIDTH);
        return new ScriptDriver(shell, sourceName, lines, keepGoing, out, err, quiet, format).run();
    }

    private Integer runInteractive(Shell shell, Terminal terminal) {
        PrintWriter out = terminal.writer();
        if (!quiet) {
            out.println(banner());
        }
        // US-31: SessionHistory swallows JLine's own automatic per-readLine recording —
        // measured (docs/tasks/M7/us-31.adoc's own probe) that LineReader.DISABLE_HISTORY
        // does not merely suppress that one call, it silently blocks every History.add call
        // made after the first readLine, including this project's own — so the fix is a
        // history whose add(Instant, String) override discards JLine's own call outright,
        // leaving Up/Down/Ctrl-R fully functional (they read entries, never add them).
        // InteractiveDriver is what calls SessionHistory.record, once per complete unit,
        // mirroring Shell's own recording (task T3) rather than JLine's per-line default.
        SessionHistory jlineHistory = new SessionHistory();
        HistoryPersistence historyPersistence = HistoryPersistence.resolve();
        LineReaderBuilder readerBuilder = LineReaderBuilder.builder()
                .terminal(terminal)
                .history(jlineHistory)
                // US-33: one Completer, attached at this one call site alongside the history
                // it shares no state with.
                .completer(new ShellCompleter(shell));
        historyPersistence.configure(readerBuilder);
        LineReader reader = readerBuilder.build();
        // US-34: a real write attempt with nothing new to write — the file's parent directory
        // is created and the file opened for append, so an unwritable location fails here,
        // once, before the prompt appears, rather than silently at exit (docs/tasks/M7/
        // us-34.adoc). HISTORY_INCREMENTAL (a LineReader.Option on by default) means every
        // later SessionHistory.record already saves on its own; this call is what proves that
        // will actually work, or clears HISTORY_FILE so it stops trying and stops warning.
        boolean historyPersistenceViable = historyPersistence.attachAndVerify(jlineHistory, reader, out);
        boolean colorEnabled = !Terminal.TYPE_DUMB.equals(terminal.getType())
                && System.getenv("NO_COLOR") == null;
        // Primed once, from the real terminal, bypassing /set's own Outcome plumbing
        // (US-11a) — Settings itself defaults to TextRenderer.DEFAULT_TABLE_WIDTH, which
        // this overwrites whenever the terminal reports a real width.
        shell.primeTableMaxWidth(resolveTableWidth(terminal));
        // US-13: the one place a real Terminal is handed to /edit's own gateway — a script or
        // a startup option never calls this, so Shell's own default (always "unavailable")
        // stands for both, exactly as intended (P-9).
        shell.enableInteractiveEditing(new TerminalEditorInvoker(terminal));
        int exitCode = new InteractiveDriver(shell, reader, out, colorEnabled, quiet, format).run();
        if (historyPersistenceViable) {
            historyPersistence.saveOnExit(jlineHistory);
        }
        return exitCode;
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
