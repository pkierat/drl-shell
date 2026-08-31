package dev.kierat.drlshell;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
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
        if (keepGoing) {
            unimplemented.add("--keep-going");
        }
        if (!unimplemented.isEmpty()) {
            // An accepted-but-ignored option is a false statement about the command surface
            // (P-7, P-11) — refusing beats silently doing nothing.
            System.err.println(String.join(", ", unimplemented) + ": not implemented in this version");
            return 2;
        }

        try (Terminal terminal = TerminalBuilder.builder().system(scriptFile == null).build();
                Shell shell = new Shell()) {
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
