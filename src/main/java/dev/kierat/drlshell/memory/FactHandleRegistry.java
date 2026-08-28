package dev.kierat.drlshell.memory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import org.kie.api.runtime.rule.FactHandle;

/**
 * The bidirectional map between a shell id ({@code $1}, {@code $2}, …) and a Drools
 * {@link FactHandle} (solution-design.adoc, "memory" layer). Ids are monotonic and never
 * reused — the same discipline {@code SnippetId} already applies to definitions, applied here
 * to facts (US-16 task T3): both are the same kind of thing from a user's perspective, an
 * identifier this session hands out once and never takes back.
 *
 * <p>No persistence, no interaction with {@code SnippetStore}: a fact has no verbatim source,
 * no resource path, no redefinition bookkeeping. Keeping this class unaware of the
 * {@code definitions} layer is the point — {@code RuleBase} changes rule-base definitions,
 * never working memory.
 *
 * <p>{@link #resolve} takes the exact token a user types — {@code "$1"}, sigil included —
 * because that is what a command's raw argument text contains; centralizing the parsing here
 * gives {@code /update}, {@code /delete} and {@code /facts} (US-17–US-20) exactly one
 * implementation to resolve a {@code $N} through, rather than each re-deriving it. Only what
 * {@code US-16} itself needs is built now: assigning an id on insert, and resolving one back
 * to its handle. Resolving an ambiguous pattern to one or more ids is {@code US-19}'s job
 * (D-10), and the reverse (handle-to-id) lookup is built when {@code /update}/{@code /delete}
 * need it — not before (P-4).
 *
 * <p>Not thread-safe, for the same reason {@code SnippetStore} is not: the shell is
 * single-threaded by design.
 */
public final class FactHandleRegistry {

    private final Map<Integer, FactHandle> byId = new LinkedHashMap<>();
    private int nextId = 1;

    /** Assigns the next id to {@code handle} and returns it. Monotonic, never reused. */
    public int assign(FactHandle handle) {
        int id = nextId++;
        byId.put(id, handle);
        return id;
    }

    /**
     * Every {@code (id, handle)} pair this registry holds, in the order ids were assigned —
     * the order {@link LinkedHashMap} already preserves internally (US-20 task T2). No
     * reverse (handle-to-id) lookup yet: nothing calls for one until {@code /update}/
     * {@code /delete} need it (US-17/US-18), per this class's own stated deferral.
     */
    public List<Entry> entries() {
        return byId.entrySet().stream().map(e -> new Entry(e.getKey(), e.getValue())).toList();
    }

    /** One {@code (id, handle)} pair, as returned by {@link #entries()}. */
    public record Entry(int id, FactHandle handle) {}

    /**
     * The handle behind {@code id} (e.g. {@code "$2"}), if any. Malformed input — no leading
     * {@code $}, or a non-numeric suffix — resolves to {@link Optional#empty()} rather than
     * throwing, the same discipline the rest of this project applies to user input.
     */
    public Optional<FactHandle> resolve(String id) {
        OptionalInt parsed = parseId(id);
        return parsed.isPresent() ? Optional.ofNullable(byId.get(parsed.getAsInt())) : Optional.empty();
    }

    private static OptionalInt parseId(String id) {
        if (id == null || !id.startsWith("$")) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(Integer.parseInt(id.substring(1)));
        } catch (NumberFormatException e) {
            return OptionalInt.empty();
        }
    }
}
