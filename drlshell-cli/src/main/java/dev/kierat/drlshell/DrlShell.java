package dev.kierat.drlshell;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import dev.kierat.drlshell.connector.ConnectorDiscovery;
import dev.kierat.drlshell.render.TextRenderer;
import dev.kierat.drlshell.spi.Connector;

/**
 * Entry point of DRLShell.
 *
 * <p>Establishes the terminal, the prompt and the exit paths, and - for an interactive session -
 * hands off to {@link InteractiveDriver}, the seam between this launcher and {@link
 * Shell#execute}. Script mode ({@code -f}/a pipe) hands off to {@link ScriptDriver} instead.
 *
 * <p>{@code --classpath} and {@code --drl} are applied once, in that order, to the session the
 * {@link SessionRegistry} starts with, before either driver runs - {@code --classpath} through
 * {@code /classpath add}, {@code --drl} through {@code /open}, both reused verbatim from the
 * interactive command surface rather than duplicated. {@code --drl} may be repeated; the files
 * are opened in the order given. The order is not arbitrary - a {@code --drl} file naming a type
 * from a {@code --classpath} entry compiles only in that order, and the reverse fails with a
 * misleading diagnostic naming the type as unresolvable. A failure in any step is reported and
 * the process exits without starting a driver, and a failing {@code --drl} file stops the files
 * after it from being opened - a broken {@code --drl}/{@code --classpath} does not silently
 * start a prompt over a half-loaded session.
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
            description = "Load definitions from a DRL file before the prompt appears. "
                    + "Repeatable: files load in the order given, and the first failure stops startup.")
    private List<Path> drlFiles = new ArrayList<>();

    @Option(names = "--classpath", paramLabel = "<path>",
            description = "Entries to add to the session classpath, separated as for java -classpath.")
    private List<String> classpathOptions = new ArrayList<>();

    @Option(names = "--connector-path", paramLabel = "<path>", split = ":",
            description = "Jars or directories to discover Connector implementations from (Q-12), "
                    + "colon-separated like --classpath - never SessionClassLoader, and nothing is "
                    + "attached by this option alone; use /connect.")
    private Path[] connectorPath = new Path[0];

    @Option(names = "--connect", paramLabel = "<address>",
            description = "Attach to <address> at startup (US-42's first scenario) - requires "
                    + "--connector-path and --mode.")
    private String connectAddress;

    @Option(names = "--mode", paramLabel = "<mode>",
            description = "read-only or read-write, required by --connect (Q-8).")
    private String connectMode;

    @Option(names = {"-f", "--file"}, paramLabel = "<script>",
            description = "Run a shell script non-interactively and exit.")
    private Path scriptFile;

    @Option(names = "--keep-going",
            description = "In script mode, continue after a failing line.")
    private boolean keepGoing;

    @Option(names = "--quiet",
            description = "Suppress per-command confirmations.")
    private boolean quiet;

    @Option(names = "--ask", paramLabel = "<policy>", arity = "0..1", fallbackValue = "all",
            description = "US-56: confirm a mutation on a none|local|remote|all session before it runs "
                    + "(defaults to remote; bare --ask means all).")
    private String askOption;

    @Option(names = "--format", paramLabel = "<format>", defaultValue = "text",
            description = "Output format: text (default) or json, for downstream tooling.")
    private String formatOption;

    // Parsed from formatOption once, in call(), before either driver or reportStartupOutcome
    // needs it - never re-parsed, and never null past that point.
    private OutputFormat format;

    public static void main(String[] args) {
        System.exit(new CommandLine(new DrlShell()).execute(args));
    }

    @Override
    public Integer call() throws Exception {
        // The cheapest possible startup validation, ahead of even -f's own file-read check -
        // neither needs a Shell, but this needs nothing at all, not even a file system call. A
        // plain stderr message and exit 2, the same shape -f's own missing-file check uses, not
        // picocli's "Usage:" banner: that banner is reserved for a genuinely unknown option,
        // and --format is a known option with an out-of-range value, a different claim.
        format = switch (formatOption) {
            case "text" -> OutputFormat.TEXT;
            case "json" -> OutputFormat.JSON;
            default -> null;
        };
        if (format == null) {
            System.err.println("--format must be 'text' or 'json', not '" + formatOption + "'");
            return 2;
        }

        // The identical "cheapest possible startup validation" discipline --format's own check
        // just above uses - Settings.ASK_VALUES is the one source of the four recognised names,
        // read here rather than duplicated, so this message and /set ask's own refusal can never
        // name a different set of values.
        //
        // Normalized exactly as Settings.set's own ENUM arm normalizes what /set ask is given
        // (post-M19 review, Y5): one setting reached two ways must not disagree about what is
        // valid, and it did - "--ask=ALL" exited 2 while "/set ask ALL" was accepted and stored
        // as "all". Stripped and lower-cased here, once, so the check below and the
        // changeSetting call further down both see the value Settings would have stored.
        String askValue = askOption == null ? null : askOption.strip().toLowerCase(Locale.ROOT);
        if (askValue != null && !Settings.ASK_VALUES.contains(askValue)) {
            System.err.println("--ask must be one of " + String.join(", ", Settings.ASK_VALUES)
                    + ", not '" + askOption + "'");
            return 2;
        }

        // -f never needs a Terminal at all - it reads a named file, not standard input - so
        // building one for it would risk hanging forever on a TerminalBuilder.system(false)
        // call with nothing attached. Read the file first, and fail cleanly before any Shell
        // exists if it cannot be read: nothing to dispose of, no partial run.
        List<String> scriptLines = null;
        if (scriptFile != null) {
            try {
                scriptLines = Files.readAllLines(scriptFile);
            } catch (IOException e) {
                System.err.println("cannot read " + scriptFile + ": " + e.getMessage());
                return 2;
            }
        }

        // T-6, M18: discovery only - registered below, once a registry exists to hold them
        // (ShellContext, T-7); nothing is attached by --connector-path alone (that is /connect's
        // own job). Checked before any Shell exists, the same "fail cleanly, nothing to dispose
        // of" discipline --classpath/--drl/-f's own missing-file checks already use.
        //
        // Every entry is one search path, not several independent discoveries (US-42, amended
        // 2026-09-14): a refusal names the entry at fault, but "nothing registered" is a claim
        // about the path as a whole, since an entry carrying only a connector's dependencies is
        // exactly what a well-formed path looks like.
        List<Connector> discoveredConnectors = List.of();
        if (connectorPath.length > 0) {
            List<Path> entries = List.of(connectorPath);
            String joined = entries.stream().map(Path::toString).collect(Collectors.joining(":"));
            ConnectorDiscovery.Result discovery = ConnectorDiscovery.discover(entries);
            switch (discovery) {
                case ConnectorDiscovery.Result.Refused(var reason) -> {
                    System.err.println("--connector-path: " + reason);
                    return 2;
                }
                case ConnectorDiscovery.Result.Discovered(var connectors, var skipped) -> {
                    if (connectors.isEmpty()) {
                        System.err.println("--connector-path " + joined + ": no Connector implementation found");
                        return 2;
                    }
                    for (String reason : skipped) {
                        System.err.println("--connector-path " + joined + ": skipped a provider - " + reason);
                    }
                    System.out.println("Discovered connector(s): " + connectors.stream()
                            .map(Connector::name).collect(Collectors.joining(", ")));
                    discoveredConnectors = connectors;
                }
            }
        }
        if (connectAddress != null && discoveredConnectors.isEmpty()) {
            System.err.println("--connect requires --connector-path to have discovered something to attach through");
            return 2;
        }

        // T-8: a session is a Shell (Q-19's D-1), so the top-level resource is the registry that
        // holds every one this run ever creates, local or (from US-42) attached - closing it,
        // once, is what makes /exit (or falling off the end of a script, or EOF) close every
        // live session, not only the one the process happened to start with (C-21).
        try (SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES)) {
            for (Connector connector : discoveredConnectors) {
                registry.context().registerConnector(connector);
            }
            SessionRouter router = new SessionRouter(registry);
            Shell shell = registry.currentShell();
            // Nobody is at a terminal yet, in either mode, while the classpath and DRL options
            // are composed - so confirmations are disabled here, before that runs, not only
            // inside script mode's own later call. Without this, a confirming command in a --drl
            // file left its question pending with nothing to answer it, the end-of-input check
            // then reported a fabricated "unexpected end of file", and startup failed outright
            // for a script with no unterminated definition in it at all. Shell-wide (T-1), so it
            // reaches every session a startup-composed script goes on to create too.
            shell.disableConfirmations();
            // Applied before any script line or startup option runs (US-56's own d-policy) -
            // already validated above, so this always succeeds; changeSetting is called directly
            // rather than routed through /set, since only one session exists yet and this is
            // shell-wide state (Settings) regardless of which session happens to be current.
            if (askValue != null) {
                shell.changeSetting(Settings.ASK, askValue);
            }
            Optional<Integer> startupFailure = applyStartupOptions(router);
            if (startupFailure.isPresent()) {
                return startupFailure.get();
            }

            if (scriptFile != null) {
                return runNonInteractive(router, scriptFile.toString(), scriptLines);
            }

            // No -f: build the terminal once and let JLine's own detection decide. A piped or
            // redirected stdin resolves to a "dumb" terminal - the same signal
            // resolveTableWidth/colorEnabled trust below, reused here rather than a second
            // detection mechanism.
            try (Terminal terminal = TerminalBuilder.builder().system(true).build()) {
                if (Terminal.TYPE_DUMB.equals(terminal.getType())) {
                    List<String> lines = new BufferedReader(terminal.reader()).lines().toList();
                    return runNonInteractive(router, "<stdin>", lines);
                }
                // The disablement above must not leak into the interactive session that
                // follows: a confirmation typed interactively resolves on the next line.
                shell.enableConfirmations();
                // Interactive mode goes through the same router script mode does (T-10), so
                // /session and --session are typed at the prompt exactly as they are written in
                // a script; a single-session run is byte-identical to 1.1.0 either way.
                return runInteractive(router, terminal);
            }
        }
    }

    /**
     * Every entry the {@code --classpath} options name, in the order given, each option split on
     * {@code separator} - the platform's own, as {@code java -classpath} splits, since a fixed
     * {@code ':'} cuts a Windows path at its drive letter.
     */
    static List<Path> classpathEntries(List<String> options, String separator) {
        return options.stream()
                .flatMap(option -> Arrays.stream(option.split(Pattern.quote(separator))))
                .map(Path::of)
                .toList();
    }

    /**
     * Applies {@code --classpath} entries, then {@code --drl}, to the current session through
     * the commands that already exist for them - {@code /classpath add} and {@code /open} - in
     * that order, before either driver runs. Routed through {@link SessionRouter} rather than
     * {@code Shell} directly ({@code T-8}) - only one session exists yet at this point, so the
     * two are equivalent, but this is what makes {@code --classpath}/{@code --drl} apply to
     * whichever session is current if a future startup option ever composes one before this
     * runs. Each step's own {@link Outcome} is rendered exactly as it would be typed at the
     * prompt; a failing step stops here, before any driver starts, and its exit code is returned
     * to the caller. The one exception to "the commands that already exist" is a {@code
     * --classpath} carrying several entries, which goes to the session as one batch.
     *
     * @return the process exit code if startup composition failed, empty to continue
     */
    private Optional<Integer> applyStartupOptions(SessionRouter router) {
        List<Path> classpath = classpathEntries(classpathOptions, File.pathSeparator);
        if (classpath.size() > 1) {
            // One batch, so the classpath is proved and reported once and a bad entry leaves
            // none of its neighbours behind. Straight to the current session rather than
            // through the router: a line of text cannot carry several paths, and the router
            // has nothing to add to an address nobody typed.
            Outcome batch = router.registry().currentShell().addClasspathEntries(classpath);
            Optional<Integer> failure = reportStartupOutcome(batch);
            if (failure.isPresent()) {
                return failure;
            }
        } else if (classpath.size() == 1) {
            Optional<Integer> failure = reportStartupOutcome(router.execute("/classpath add " + classpath.getFirst()).orElseThrow());
            if (failure.isPresent()) {
                return failure;
            }
        }
        for (Path drlFile : drlFiles) {
            Optional<Integer> failure = reportStartupOutcome(router.execute("/open " + drlFile).orElseThrow());
            if (failure.isPresent()) {
                return failure;
            }
        }
        if (connectAddress != null) {
            // --mode's own absence is reported through /connect's identical usage message a
            // typed "/connect <address>" with no --mode would get - one wording, not two.
            String suffix = connectMode == null ? "" : " --mode " + connectMode;
            return reportStartupOutcome(router.execute("/connect " + connectAddress + suffix).orElseThrow());
        }
        return Optional.empty();
    }

    private Optional<Integer> reportStartupOutcome(Outcome outcome) {
        // No /fire can occur during startup composition (only /classpath add, /open) - the flag
        // defaults false here rather than reading Shell.stackTraceOnRequest(), since no /set has
        // run yet and this call site never renders a FireFailed/AgendaGroupFireFailed outcome.
        String text = format.renderer(() -> new TextRenderer.Options(
                false, quiet, TextRenderer.DEFAULT_TABLE_WIDTH)).render(outcome).orElse(null);
        if (text != null) {
            (outcome.isFailure() ? System.err : System.out).println(text);
        }
        return outcome.isFailure() ? Optional.of(1) : Optional.empty();
    }

    private Integer runNonInteractive(SessionRouter router, String sourceName, List<String> lines) {
        PrintWriter out = new PrintWriter(System.out, true);
        PrintWriter err = new PrintWriter(System.err, true);
        // A script's own table width is never read from a live terminal - there isn't
        // one - DEFAULT_TABLE_WIDTH is what a dumb/absent terminal already falls back to.
        // Shell-wide (T-1) - primed once, on whichever session is current, reaches every one.
        router.registry().currentShell().primeTableMaxWidth(TextRenderer.DEFAULT_TABLE_WIDTH);
        return new ScriptDriver(router, sourceName, lines, keepGoing, out, err, quiet, format).run();
    }

    private Integer runInteractive(SessionRouter router, Terminal terminal) {
        // The session the shell starts in, held only for the two shell-wide primings below and
        // never past them - unlike InteractiveDriver, which may hold no Shell at all (T-10),
        // this local is done with before the read loop, and so before any /session switch or
        // close can move or release anything (C-21). Both settings it primes are shell-wide
        // (T-1), so priming through this one session reaches every session this run creates.
        Shell shell = router.registry().currentShell();
        PrintWriter out = terminal.writer();
        if (!quiet) {
            out.println(banner());
        }
        // SessionHistory swallows JLine's own automatic per-readLine recording:
        // LineReader.DISABLE_HISTORY does not merely suppress that one call, it silently blocks
        // every History.add call made after the first readLine, including a caller's own - so
        // the fix is a history whose add(Instant, String) override discards JLine's own call
        // outright, leaving Up/Down/Ctrl-R fully functional (they read entries, never add
        // them). InteractiveDriver is what calls SessionHistory.record, once per complete unit,
        // mirroring Shell's own recording rather than JLine's per-line default.
        SessionHistory jlineHistory = new SessionHistory();
        HistoryPersistence historyPersistence = HistoryPersistence.resolve();
        LineReader reader = buildLineReader(terminal, router.registry(), jlineHistory, historyPersistence);
        // A real write attempt with nothing new to write - the file's parent directory is
        // created and the file opened for append, so an unwritable location fails here, once,
        // before the prompt appears, rather than silently at exit. HISTORY_INCREMENTAL (a
        // LineReader.Option on by default) means every later SessionHistory.record already
        // saves on its own; this call is what proves that will actually work, or clears
        // HISTORY_FILE so it stops trying and stops warning.
        boolean historyPersistenceViable = historyPersistence.attachAndVerify(jlineHistory, reader, out);
        boolean colorEnabled = !Terminal.TYPE_DUMB.equals(terminal.getType())
                && System.getenv("NO_COLOR") == null;
        // Primed once, from the real terminal, bypassing /set's own Outcome plumbing -
        // Settings itself defaults to TextRenderer.DEFAULT_TABLE_WIDTH, which this overwrites
        // whenever the terminal reports a real width.
        shell.primeTableMaxWidth(resolveTableWidth(terminal));
        // The one place a real Terminal is handed to /edit's own gateway - a script or a
        // startup option never calls this, so Shell's own default (always "unavailable")
        // stands for both.
        shell.enableInteractiveEditing(new TerminalEditorInvoker(terminal));
        // M24 T-3: the same "primed once, from a real terminal" shape as the line above - a
        // script or startup composition never calls this, so an attached command's own wait
        // stays silent in both, exactly as /edit already degrades to "unavailable" in both.
        shell.enableWaitAnnouncements(new TerminalWaitAnnouncer(terminal));
        // Index the startup classpath while the author reads the banner (US-38); never awaited.
        Shell startup = router.registry().currentShell();
        if (startup.hasLocalContent()) {
            TypeNameIndex.shared().track(startup.classpathEntries());
        }
        int exitCode = new InteractiveDriver(router, reader, out, colorEnabled, quiet, format).run();
        if (historyPersistenceViable) {
            historyPersistence.saveOnExit(jlineHistory);
        }
        return exitCode;
    }

    /**
     * The one place JLine's three collaborators are wired together, and the order is
     * load-bearing: the builder is handed the {@link SessionHistory} and the {@link Completer}
     * in the same call, and {@link HistoryPersistence#configure} runs against the builder
     * <em>before</em> {@code build()}, because {@code LineReader.HISTORY_FILE} and its siblings
     * are read only at build time.
     *
     * <p>The completer is a {@link SessionAwareCompleter} over the whole {@link SessionRegistry}
     * ({@code T-10}), not a {@link ShellCompleter} over one {@link Shell}: it completes session
     * names for {@code /session}/{@code --session}, and delegates every other case to a
     * {@code ShellCompleter} built fresh around whichever session the line addresses. Reading
     * the registry rather than a captured {@code Shell} is also what keeps completion correct
     * across a {@code /session} switch or close ({@code C-21}).
     *
     * <p>Package-private, and taking every collaborator as a parameter, so a test can assert
     * which completer a real {@code LineReader} was built with - the one part of this wiring no
     * keypress-free test can otherwise reach.
     */
    static LineReader buildLineReader(Terminal terminal, SessionRegistry registry,
            SessionHistory jlineHistory, HistoryPersistence historyPersistence) {
        LineReaderBuilder readerBuilder = LineReaderBuilder.builder()
                .terminal(terminal)
                .history(jlineHistory)
                .completer(new SessionAwareCompleter(registry))
                .parser(ShellCompleter.parser());
        historyPersistence.configure(readerBuilder);
        return readerBuilder.build();
    }

    /**
     * A dumb terminal, or output piped to a file, reports width {@code 0}.
     * {@link TextRenderer#DEFAULT_TABLE_WIDTH} is the fallback; the pure renderer itself never
     * reads a {@link Terminal}.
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
