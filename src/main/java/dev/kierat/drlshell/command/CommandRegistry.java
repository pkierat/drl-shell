package dev.kierat.drlshell.command;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.kierat.drlshell.Shell;

/**
 * Maps a command name to the {@link ShellCommand} that handles it. Populated once, at
 * {@link Shell} construction, from the fixed list of commands this version ships; nothing
 * registers or unregisters a command afterwards.
 *
 * <p>The accepted trade-off of a plain map over a sealed hierarchy - no compile-time
 * exhaustiveness - is bought back by {@link #all()}: a caller can assert every registered
 * command carries non-blank {@link ShellCommand#name()}, {@link ShellCommand#syntax()} and
 * {@link ShellCommand#help()}.
 *
 * <p>Backed by a {@link LinkedHashMap} rather than an immutable-map collector: {@code
 * /help}'s "grouped by topic" groups by each command's first-encountered topic, in
 * {@link #CommandRegistry(Shell)}'s own registration order, so iteration order must be
 * registration order, not whatever a hash-based map happens to produce.
 */
public final class CommandRegistry {

    /**
     * Bounds how far a typo may be from a real command name and still be offered as a
     * suggestion. Distinct from {@link #MAX_SUGGESTIONS}, which bounds the count shown, not
     * the distance permitted - a separate, named threshold rather than a magic number buried
     * in {@link #suggest}.
     */
    private static final int MAX_SUGGESTION_DISTANCE = 3;
    private static final int MAX_SUGGESTIONS = 3;

    private final Map<String, ShellCommand> commandsByName;

    /**
     * Registration order is /help's own topic order (Session Lifecycle, then Defining the
     * Rule Base, then Working Memory, then Querying, then Introspection and Persistence) - this
     * registry groups by registration order (see the class Javadoc), so there is no second,
     * separately maintained ordering table to keep in sync.
     *
     * <p>/help, /classpath, /reset and /set open the list: the three after /help are the whole
     * of Session Lifecycle, so registering any of them elsewhere would split that topic's own
     * block in /help's output.
     *
     * <p>/eval and /edit come next, ahead of the working-memory commands: both belong to
     * "Defining the Rule Base", which precedes "Working Memory" in the topic order, so
     * registering either later would split that section in two.
     *
     * <p>/insert through /globals form the Working Memory block - /agenda sits right after
     * /fire, the command it reads the identical live pending-activation state for, and
     * /global/globals extend the block once a global's value became session state worth
     * inspecting, even though the bare `global` keyword belongs to the rule-definition topic
     * like a function or a query does.
     *
     * <p>/query opens Querying; /list, /rules, /types, /drop, /save, /open, /history and /!
     * open Introspection and Persistence, registered last so that topic's own /help section
     * follows Querying's. Every other /command is reported as unknown until its own case is
     * added here.
     *
     * <p>Every command's constructor takes exactly one argument - {@code shell} itself - and
     * derives whatever it needs from it via {@code Shell}'s public accessors, rather than being
     * handed a bag of pre-bound collaborators.
     */
    public CommandRegistry(Shell shell) {
        this(List.of(
                new HelpCommand(shell),
                new ClasspathCommand(shell),
                new ResetCommand(shell),
                new SetCommand(shell),
                new EvalCommand(shell),
                new EditCommand(shell),
                new InsertCommand(shell),
                new FactsCommand(shell),
                new FireCommand(shell),
                new AgendaCommand(shell),
                new GlobalCommand(shell),
                new GlobalsCommand(shell),
                new QueryCommand(shell),
                new DeleteCommand(shell),
                new UpdateCommand(shell),
                new ListCommand(shell),
                new RulesCommand(shell),
                new TypesCommand(shell),
                new DropCommand(shell),
                new SaveCommand(shell),
                new OpenCommand(shell),
                new HistoryCommand(shell),
                new BangCommand(shell)));
    }

    /** Test seam: a registry built from an explicit list, bypassing {@link Shell}'s own wiring. */
    public CommandRegistry(List<ShellCommand> commands) {
        Map<String, ShellCommand> ordered = new LinkedHashMap<>();
        for (ShellCommand command : commands) {
            ordered.put(command.name(), command);
        }
        this.commandsByName = Collections.unmodifiableMap(ordered);
    }

    /** The command registered under {@code name} (no leading {@code /}), if any. */
    public Optional<ShellCommand> find(String name) {
        return Optional.ofNullable(commandsByName.get(name));
    }

    /**
     * Every registered command, in registration order, for a caller that needs to enumerate
     * them (e.g. a registry test, {@code /help}).
     */
    public Collection<ShellCommand> all() {
        return commandsByName.values();
    }

    /**
     * Up to {@value #MAX_SUGGESTIONS} registered names within {@value #MAX_SUGGESTION_DISTANCE}
     * edits of {@code attempted}, nearest first, ties broken alphabetically. Never throws for
     * an empty registry or a name that matches nothing.
     */
    public List<String> suggest(String attempted) {
        return commandsByName.keySet().stream()
                .map(name -> Map.entry(name, levenshtein(attempted, name)))
                .filter(entry -> entry.getValue() <= MAX_SUGGESTION_DISTANCE)
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue)
                        .thenComparing(Map.Entry::getKey))
                .limit(MAX_SUGGESTIONS)
                .map(Map.Entry::getKey)
                .toList();
    }

    /** Classic dynamic-programming edit distance - no dependency pulled in for this. */
    private static int levenshtein(String a, String b) {
        int[] previous = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int[] current = new int[b.length() + 1];
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            previous = current;
        }
        return previous[b.length()];
    }
}
