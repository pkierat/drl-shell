package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * {@code /! <n>} (US-31): the short spelling of {@code /history --rerun <n>} — both reach the
 * identical {@link HistoryReplay#replay} so the two can never drift apart. Its own command,
 * not an alias inside {@link HistoryCommand}: {@code Shell.commandName} already extracts
 * {@code "!"} as the token right after the leading {@code /} for {@code "/! 12"}, the same way
 * it extracts {@code "history"} for {@code "/history ..."} — {@code CommandRegistry}'s own key
 * space, not a special case.
 */
final class BangCommand implements ShellCommand {

    private final Supplier<List<HistoryStore.Entry>> historyEntries;
    private final Function<String, Optional<Outcome>> executor;

    BangCommand(Supplier<List<HistoryStore.Entry>> historyEntries, Function<String, Optional<Outcome>> executor) {
        this.historyEntries = historyEntries;
        this.executor = executor;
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
        return "Replay history entry n, as if typed — the short spelling of /history --rerun.";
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
        return HistoryReplay.replay(arguments.strip(), historyEntries, executor);
    }
}
