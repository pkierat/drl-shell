package dev.kierat.drlshell;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.function.UnaryOperator;

import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jspecify.annotations.Nullable;

/**
 * {@code US-34}: whether and where JLine's own bound {@link SessionHistory} persists across
 * sessions, resolved once at startup from two environment variables — {@link #ENV_FILE}
 * (location) and {@link #ENV_DISABLE} (presence, any value, disables persistence outright), the
 * same "one variable, one job" shape this project already uses for {@code NO_COLOR}
 * ({@code DrlShell.runInteractive}) rather than overloading a single variable's value to also
 * mean "off".
 *
 * <p>Deliberately does not read {@code System.getenv()}/{@code System.getProperty()} itself —
 * {@link #resolve(UnaryOperator, Path)} takes both as parameters, the one seam this class exists
 * for: unlike the single-line {@code NO_COLOR} check, this class's branching (default / override
 * / blank-override / disabled) is real logic worth a direct unit test.
 *
 * <p>Everything this class does beyond resolving the location is a thin wrapper around
 * {@link org.jline.reader.impl.history.DefaultHistory}'s own load/save — {@code
 * docs/tasks/M7/us-34.adoc}'s own measurement found {@code HISTORY_FILE}/{@code HISTORY_SIZE}/
 * {@code HISTORY_FILE_SIZE} already implement bounded, oldest-dropped-first, relocatable
 * persistence; this class only decides *whether* to set them and reports a write failure once,
 * at startup, since {@link SessionHistory#attach} itself swallows one silently.
 */
final class HistoryPersistence {

    static final String ENV_FILE = "DRLSHELL_HISTORY_FILE";
    static final String ENV_DISABLE = "DRLSHELL_NO_HISTORY";

    /**
     * Applies to both {@code LineReader.HISTORY_SIZE} (in-memory, exact) and {@code
     * .HISTORY_FILE_SIZE} (on disk, batched — see the measurement note in {@code us-34.adoc})
     * so the story's own "a documented number of entries" names one number, not two.
     */
    static final int MAX_ENTRIES = 1000;

    private static final String DEFAULT_FILE_NAME = ".drlshell-history";

    private final @Nullable Path file;
    private final int maxEntries;

    private HistoryPersistence(@Nullable Path file, int maxEntries) {
        this.file = file;
        this.maxEntries = maxEntries;
    }

    /**
     * @param env  an environment-variable lookup, {@code null} when unset — {@code System
     *             ::getenv} in production
     * @param home the user's home directory, under which the default file lives
     */
    static HistoryPersistence resolve(UnaryOperator<String> env, Path home) {
        if (env.apply(ENV_DISABLE) != null) {
            return new HistoryPersistence(null, MAX_ENTRIES);
        }
        String override = env.apply(ENV_FILE);
        Path path = (override != null && !override.isBlank())
                ? Path.of(override)
                : home.resolve(DEFAULT_FILE_NAME);
        return new HistoryPersistence(path, MAX_ENTRIES);
    }

    static HistoryPersistence resolve() {
        return resolve(System::getenv, Path.of(System.getProperty("user.home")));
    }

    /** Test seam: an explicit file and cap, bypassing environment resolution entirely. */
    static HistoryPersistence withCap(Path file, int maxEntries) {
        return new HistoryPersistence(file, maxEntries);
    }

    boolean isEnabled() {
        return file != null;
    }

    @Nullable Path file() {
        return file;
    }

    /** No-ops when disabled — the builder is left exactly as {@code SessionHistory} found it. */
    void configure(LineReaderBuilder builder) {
        if (file != null) {
            builder.variable(LineReader.HISTORY_FILE, file)
                    .variable(LineReader.HISTORY_SIZE, maxEntries)
                    .variable(LineReader.HISTORY_FILE_SIZE, maxEntries);
        }
    }

    /**
     * Loads existing entries (a read failure degrades silently, by {@code DefaultHistory
     * .attach}'s own design — not this scenario's concern) then proves the location is
     * genuinely writable by performing one real save with nothing new to write: {@code
     * DefaultHistory#save} still creates the parent directory and opens the file for append,
     * the exact operation a later failure would come from, so a permission problem surfaces
     * here, once, before the prompt ever appears, rather than silently at exit.
     *
     * <p>{@code HISTORY_INCREMENTAL} (a {@code LineReader.Option} on by default) makes every
     * later {@code record()} attempt its own save internally, not only this one — measured
     * (`docs/tasks/M7/us-34.adoc`): left alone, a failed location would log JLine's own "Failed
     * to save history" warning to the console on *every* subsequent command, not once. Clearing
     * the {@code HISTORY_FILE} variable on a failed probe makes {@code getPath()} return
     * {@code null} for the rest of the session, so every later internal save attempt is a
     * silent no-op — this class's own one warning is genuinely the only one.
     *
     * @return {@code true} if persistence is viable this session; {@code false} if disabled,
     *         or if the write probe failed (one warning is printed to {@code out} in that case)
     */
    boolean attachAndVerify(SessionHistory history, LineReader reader, PrintWriter out) {
        if (file == null) {
            return false;
        }
        history.attach(reader);
        try {
            history.save();
            return true;
        } catch (IOException e) {
            out.println("Warning: history file " + file + " is not writable (" + e.getMessage()
                    + ") -- running with in-memory history only.");
            out.flush();
            reader.setVariable(LineReader.HISTORY_FILE, null);
            return false;
        }
    }

    /** Called only when {@link #attachAndVerify} already proved the location writable. */
    void saveOnExit(SessionHistory history) {
        if (file == null) {
            return;
        }
        try {
            history.save();
        } catch (IOException e) {
            // Already warned once at startup; a late failure (disk full, permissions changed
            // mid-session) is not worth a second warning on the way out.
        }
    }
}
