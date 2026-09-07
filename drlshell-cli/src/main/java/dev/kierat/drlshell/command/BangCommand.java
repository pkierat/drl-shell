package dev.kierat.drlshell.command;

import java.util.List;
import java.util.function.Supplier;

import dev.kierat.drlshell.HistoryReplay;
import dev.kierat.drlshell.HistoryStore;
import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * {@code /! <n>}: the short spelling of {@code /history --rerun <n>}. Both reach one shared
 * replay so the two cannot drift apart.
 *
 * <p>Its own command rather than an alias inside {@link HistoryCommand}, because the dispatcher
 * already extracts {@code "!"} as the token after the leading slash exactly as it extracts
 * {@code "history"} - the registry's ordinary key space, not a special case.
 */
final class BangCommand implements ShellCommand {

    private final Shell shell;
    private final Supplier<List<HistoryStore.Entry>> historyEntries;

    BangCommand(Shell shell) {
        this.shell = shell;
        this.historyEntries = shell::historyEntries;
    }

    @Override
    public String name() {
        return "!";
    }

    @Override
    public String syntax() {
        return "/! <n>";
    }

    @Override
    public String help() {
        return "Replay history entry n, as if typed - the short spelling of /history --rerun.";
    }

    @Override
    public String topic() {
        return "Introspection and Persistence";
    }

    @Override
    public String example() {
        return "/! 12";
    }

    @Override
    public Outcome execute(String arguments) {
        return HistoryReplay.replay(arguments.strip(), historyEntries, shell.replayExecutor());
    }

    /** {@code Q-19}'s {@code D-3}: history is shell-wide, not per session. */
    @Override
    public Scope scope() {
        return Scope.SHELL;
    }
}
