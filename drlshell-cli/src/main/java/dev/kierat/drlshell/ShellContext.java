package dev.kierat.drlshell;

import java.util.Optional;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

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
 */
public final class ShellContext {

    private final HistoryStore historyStore = new HistoryStore();
    private final Settings settings = new Settings();
    private @Nullable EditorInvoker editorInvoker = null;
    private boolean confirmationsDisabled = false;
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
}
