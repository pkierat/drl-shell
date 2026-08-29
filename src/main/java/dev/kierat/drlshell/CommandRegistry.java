package dev.kierat.drlshell;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Maps a command name to the {@link ShellCommand} that handles it (solution-design.adoc D-8).
 * Populated once, at {@link Shell} construction, from the fixed list of commands this version
 * ships; nothing registers or unregisters a command afterwards.
 *
 * <p>D-8's accepted trade-off — no compile-time exhaustiveness, unlike a sealed hierarchy — is
 * bought back by {@link #all()}: a caller can assert every registered command carries
 * non-blank {@link ShellCommand#name()}, {@link ShellCommand#syntax()} and
 * {@link ShellCommand#help()}, the same invariant D-8 itself names.
 *
 * <p>Backed by a {@link LinkedHashMap} rather than the immutable-map collector this class
 * used before US-05: {@code /help}'s "grouped by topic" groups by each command's
 * first-encountered topic, in {@link Shell}'s own constructor order, so iteration order must
 * be registration order, not whatever a hash-based map happens to produce.
 */
public final class CommandRegistry {

    /**
     * Bounds how far a typo may be from a real command name and still be offered as a
     * suggestion (US-05: "up to three similarly-spelled" bounds the count shown, not the
     * distance permitted — this is that separate, named threshold, not a magic number buried
     * in {@link #suggest}).
     */
    private static final int MAX_SUGGESTION_DISTANCE = 3;
    private static final int MAX_SUGGESTIONS = 3;

    private final Map<String, ShellCommand> commandsByName;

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

    /** Every registered command, in registration order, for a caller that needs to enumerate them (e.g. a registry test, {@code /help}). */
    public Collection<ShellCommand> all() {
        return commandsByName.values();
    }

    /**
     * Up to {@value #MAX_SUGGESTIONS} registered names within {@value #MAX_SUGGESTION_DISTANCE}
     * edits of {@code attempted} (US-05's "similarly-spelled"), nearest first, ties broken
     * alphabetically. Never throws for an empty registry or a name that matches nothing.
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

    /** Classic dynamic-programming edit distance — no dependency pulled in for this (P-5). */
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
