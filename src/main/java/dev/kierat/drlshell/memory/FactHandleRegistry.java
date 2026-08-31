package dev.kierat.drlshell.memory;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.engine.RuleBase;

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
 * implementation to resolve a {@code $N} through, rather than each re-deriving it. {@link
 * #release}/{@link #releaseAll} (US-18 task T2) are the same token resolution, additionally
 * removing the mapping — {@code /delete}'s own primitive, and this class's first removal path;
 * every other command only ever adds an entry. {@link #idOf} (US-19 task T2) is the reverse
 * direction, deferred until pattern addressing needed it — {@code /update} and {@code
 * /delete} both resolve a {@code $N} the user typed forward, and a pattern match resolves an
 * object to a handle to an id, backward.
 *
 * <p>{@link #reconcile} is this class's one addition past what {@code US-16} originally
 * needed (US-20 amendment, found running the shell rather than reading the spec): a rule's
 * own consequence can call {@code insert} or {@code insertLogical} and get back a real,
 * live {@code FactHandle} that never passes through {@link #assign} — the engine hands it to
 * the consequence, not to the shell. Left unreconciled, such a fact is counted by {@code
 * KieSession.getFactCount()} and returned by {@code getObjects()}, yet invisible to every
 * command built on this registry, {@code /facts} included — exactly the gap this class exists
 * to prevent for shell-driven inserts, just not yet closed for engine-driven ones.
 *
 * <p><b>{@link #reconcile} adds and never removes, so an entry can outlive its fact.</b> A
 * rule's own consequence can call {@code delete($p)} just as it can call {@code insert}, and
 * that retraction never passes through {@link #release} either — leaving {@code $n} mapped to a
 * handle {@code KieSession.getObject} now answers {@code null} for. Removing such entries here
 * is deliberately <em>not</em> this class's job: liveness is a question about a session, and
 * this class is session-unaware by design (see above). What follows is that <b>every caller
 * that dereferences a resolved handle must treat {@code null} as "not live"</b> — {@code
 * /facts} always did; {@code /update} and {@code /delete} did not, and threw a raw {@code
 * NullPointerException} that terminated the shell until US-17's and US-18's own "unknown or has
 * been retracted" scenarios were finally exercised against this state.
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
     * the order {@link LinkedHashMap} already preserves internally (US-20 task T2).
     */
    public List<Entry> entries() {
        return byId.entrySet().stream().map(e -> new Entry(e.getKey(), e.getValue())).toList();
    }

    /** One {@code (id, handle)} pair, as returned by {@link #entries()}. */
    public record Entry(int id, FactHandle handle) {}

    /**
     * Assigns an id to every handle in {@code liveHandles} this registry does not already
     * hold — the same monotonic id space {@link #assign} hands out, so a handle reconciled
     * here today keeps that exact id on every later call, whether the caller reconciles again
     * or the handle later comes back through {@link #resolve}. A handle already known (because
     * {@link #assign} was called for it directly, by {@code /insert} or {@code /update}, or by
     * an earlier {@code reconcile} call) is left untouched — never reassigned, never
     * duplicated. Order among newly discovered handles follows {@code liveHandles}' own
     * iteration order, which is all a single reconciling caller needs: nothing here promises
     * an order stable across two different {@code KieSession} states.
     */
    public void reconcile(Iterable<FactHandle> liveHandles) {
        Set<FactHandle> known = new HashSet<>(byId.values());
        for (FactHandle handle : liveHandles) {
            if (known.add(handle)) {
                assign(handle);
            }
        }
    }

    /**
     * The handle behind {@code id} (e.g. {@code "$2"}), if any. Malformed input — no leading
     * {@code $}, or a non-numeric suffix — resolves to {@link Optional#empty()} rather than
     * throwing, the same discipline the rest of this project applies to user input.
     */
    public Optional<FactHandle> resolve(String id) {
        OptionalInt parsed = parseId(id);
        return parsed.isPresent() ? Optional.ofNullable(byId.get(parsed.getAsInt())) : Optional.empty();
    }

    /**
     * The id {@code handle} is currently known under, if any — the reverse of {@link
     * #resolve}. Deferred since {@code US-16}'s own class Javadoc: {@code /update} and
     * {@code /delete} both resolve a {@code $N} the user typed <em>forward</em> and never
     * needed this. Pattern addressing (US-19) is the first real consumer — a match hands back
     * a fact, {@code KieSession.getFactHandle(fact)} turns that into a {@link FactHandle}, and
     * only then does resolving <em>that</em> to a shell id need this direction.
     *
     * <p>A linear scan of {@link #entries()}, not a second, indexed map: REPL-scale working
     * memory (hundreds of facts, the same basis solution-design.adoc's own measurements use)
     * makes an index unwarranted, and {@link #resolve}'s own forward map stays the only
     * indexed lookup this class needs (P-4).
     */
    public OptionalInt idOf(FactHandle handle) {
        for (Map.Entry<Integer, FactHandle> entry : byId.entrySet()) {
            if (entry.getValue().equals(handle)) {
                return OptionalInt.of(entry.getKey());
            }
        }
        return OptionalInt.empty();
    }

    /**
     * Removes {@code id}'s mapping, if any, and returns the handle it held — {@link
     * Optional#empty()} for an id never assigned or already released, the same discipline
     * {@link #resolve} already applies to malformed input (US-18 task T2). {@link #nextId} is
     * untouched: an id, once handed out by {@link #assign}, is never handed out again, whether
     * or not it is later released — the class's own "monotonic, never reused" guarantee holds
     * for removal exactly as it already does for assignment.
     */
    public Optional<FactHandle> release(String id) {
        OptionalInt parsed = parseId(id);
        return parsed.isPresent() ? Optional.ofNullable(byId.remove(parsed.getAsInt())) : Optional.empty();
    }

    /**
     * Clears every mapping this registry holds and returns what it held, in assignment order
     * (US-18 task T2) — {@code /delete --all}'s own primitive: capture every live entry before
     * a caller retracts each handle from the session, in one pass. {@link #nextId} is
     * untouched, the same reasoning as {@link #release}.
     */
    public List<Entry> releaseAll() {
        List<Entry> released = entries();
        byId.clear();
        return released;
    }

    /**
     * Clears every mapping this registry holds <em>and</em> restarts {@link #nextId} at 1 —
     * {@code /reset}'s own primitive (US-03), deliberately not a reuse of {@link #releaseAll},
     * whose own contract leaves {@code nextId} untouched on purpose (an id, once handed out, is
     * never reused — {@code /delete --all}'s own id space stays monotonic). {@code /reset} wants
     * the opposite: the story's own "fact handle ids restart at $1" is the whole reason this
     * method exists beside {@link #releaseAll} rather than a flag bent onto it.
     */
    public void reset() {
        byId.clear();
        nextId = 1;
    }

    /**
     * US-22: after {@code RuleBase} replaces the live session (installing a rule that carries
     * {@code agenda-group}/{@code ruleflow-group}, C-11), every {@code $N} must keep meaning
     * what it meant before the swap — this is what makes that true. Keyed by <em>identity</em>,
     * never {@link FactHandle#equals}: measured directly that two {@code FactHandle}s from two
     * different {@code KieSession}s can be equal to each other (the same "first fact inserted"
     * shape in both sessions), which would make a plain {@code HashMap} lookup unsound here —
     * an {@link IdentityHashMap} is what actually correlates "this exact old object" to its
     * replacement, the same object identity {@code RuleBase} paired them by in the first place.
     *
     * <p>An id whose handle is not among {@code remapped} is left untouched — its fact was
     * already retracted before the swap (a rule's own consequence, {@link #reconcile}'s own
     * documented gap), so the handle it holds was already stale before this call, in exactly
     * the sense {@code /facts}/{@code /update}/{@code /delete} already treat as "not live":
     * dereferencing it against the new session answers {@code null}, never throws (measured
     * directly against a real {@code KieSession} before trusting this).
     */
    public void remapAfterSessionReplacement(List<RuleBase.HandleRemap> remapped) {
        Map<FactHandle, FactHandle> byOldIdentity = new IdentityHashMap<>();
        for (RuleBase.HandleRemap pair : remapped) {
            byOldIdentity.put(pair.oldHandle(), pair.newHandle());
        }
        for (Map.Entry<Integer, FactHandle> entry : byId.entrySet()) {
            FactHandle newHandle = byOldIdentity.get(entry.getValue());
            if (newHandle != null) {
                entry.setValue(newHandle);
            }
        }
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
