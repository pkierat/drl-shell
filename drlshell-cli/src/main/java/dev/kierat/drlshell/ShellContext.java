package dev.kierat.drlshell;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.spi.Connector;

/**
 * State that belongs to the shell, not to any one session: command history, {@code /set}'s own
 * settings, the editor invoker {@code DrlShell.runInteractive} wires up once a real terminal
 * exists, and whether confirmations are disabled. {@code Q-19}'s own measurement is what put
 * these four fields here and no others - {@code table.max-width} and {@code fire.stack-trace}
 * are rendering concerns, {@code package} is read by exactly one consumer, history is "the
 * shell's own memory of what was typed", and an editor invoker is a terminal the whole process
 * shares, not a per-session resource. None of it is rule-base state: a {@link Shell} never
 * touches it from {@code replaceRuleBase}/{@code resetSession}, which is what already let a
 * setting survive {@code /reset} before this class existed - moving the fields here changes
 * where they live, not that discipline.
 *
 * <p>{@code new Shell()} builds its own {@code ShellContext}, so a single-session shell is
 * unaffected. A caller that hands several {@link Shell}s the same instance - {@code
 * SessionRegistry}, {@code US-55} - is what makes the state shell-wide rather than per session:
 * one history, one set of settings, one editor invoker, one confirmations flag, no matter how
 * many sessions are live.
 *
 * <p>A fifth field, {@code connectors} (T-7, M18), joins the four {@code Q-19} measured: a
 * connector is discovered once, at startup ({@code --connector-path}, {@code Q-12}), and every
 * session {@code /connect} ever attaches is attached through one of these same instances - it is
 * exactly as shell-wide as the history or the settings, never touched by {@code
 * replaceRuleBase}/{@code resetSession}, and reachable by every session regardless of which one
 * happens to be current when {@code /connect} runs.
 *
 * <p>A sixth, {@code waitAnnouncer} ({@code M24 T-3}), is {@link #editorInvoker}'s own argument
 * repeated verbatim: a terminal the whole process shares, not a per-session resource, started
 * absent and wired in exactly once by {@code DrlShell.runInteractive}.
 */
public final class ShellContext {

    private final HistoryStore historyStore = new HistoryStore();
    private final Settings settings = new Settings();
    private @Nullable EditorInvoker editorInvoker = null;
    private @Nullable WaitAnnouncer waitAnnouncer = null;
    private boolean confirmationsDisabled = false;
    private final Map<String, Connector> connectors = new LinkedHashMap<>();
    // Null until a SessionRouter exists to wire itself in - a bare Shell with no registry above
    // it (every pre-M17 test, and any caller that never builds a SessionRegistry) has none, and
    // HistoryCommand/BangCommand fall back to the owning Shell's own execute in that case, the
    // identical behavior this project shipped before US-55.
    private @Nullable Function<String, Optional<Outcome>> replayExecutor = null;

    public HistoryStore historyStore() {
        return historyStore;
    }

    public Settings settings() {
        return settings;
    }

    public Optional<EditorInvoker> editorInvoker() {
        return Optional.ofNullable(editorInvoker);
    }

    void enableInteractiveEditing(EditorInvoker invoker) {
        this.editorInvoker = invoker;
    }

    Optional<WaitAnnouncer> waitAnnouncer() {
        return Optional.ofNullable(waitAnnouncer);
    }

    void enableWaitAnnouncements(WaitAnnouncer announcer) {
        this.waitAnnouncer = announcer;
    }

    boolean confirmationsDisabled() {
        return confirmationsDisabled;
    }

    void disableConfirmations() {
        confirmationsDisabled = true;
    }

    void enableConfirmations() {
        confirmationsDisabled = false;
    }

    /**
     * {@code SessionRouter}'s own {@code execute} - set once, when a router is built over the
     * registry this context belongs to ({@code Q-19}'s own "the router strips the address"
     * deviation, {@code CLAUDE.md}). Read fresh by {@code Shell.replayExecutor()} on every replay
     * rather than captured at {@code HistoryCommand}/{@code BangCommand} construction time, since
     * a session's commands are built before any router wraps its registry.
     */
    void setReplayExecutor(Function<String, Optional<Outcome>> replayExecutor) {
        this.replayExecutor = replayExecutor;
    }

    /** {@code fallback} (ordinarily the asking {@code Shell}'s own {@code execute}) when no router was ever wired in. */
    Function<String, Optional<Outcome>> replayExecutor(Function<String, Optional<Outcome>> fallback) {
        return replayExecutor != null ? replayExecutor : fallback;
    }

    /**
     * Registers a connector discovered at startup ({@code --connector-path}), addressable by
     * {@code connector.name()} from then on. Last registration wins for a repeated name - two
     * connectors answering the same {@code name()} leave the earlier one unaddressable by
     * {@code /connect --connector <name>}, a residual recorded in {@code US-42}'s own
     * 2026-09-14 amendment: it was always reachable from one jar declaring both, and silently
     * keeping the first would be a stranger surprise than replacing it.
     */
    void registerConnector(Connector connector) {
        connectors.put(connector.name(), connector);
    }

    /** Every connector discovered so far, in registration order - {@code /connect}'s own default when exactly one exists. */
    List<Connector> connectors() {
        return List.copyOf(connectors.values());
    }

    /** The connector registered under {@code name}, if any - case-sensitive, since {@code Connector.name()} is not typed by a user. */
    Optional<Connector> connector(String name) {
        return Optional.ofNullable(connectors.get(name));
    }
}
