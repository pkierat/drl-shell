package dev.kierat.drlshell.memory;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.engine.RuleBase;

/**
 * The bidirectional map between a shell id ({@code $1}, {@code $2}, …) and a Drools
 * {@link FactHandle}. Ids are monotonic and never reused - the same discipline
 * {@code SnippetId} already applies to definitions, applied here to facts: both are the same
 * kind of thing from a user's perspective, an identifier this session hands out once and never
 * takes back.
 *
 * <p>No persistence, no interaction with {@code SnippetStore}: a fact has no verbatim source,
 * no resource path, no redefinition bookkeeping. Keeping this class unaware of the
 * {@code definitions} layer is the point - {@code RuleBase} changes rule-base definitions,
 * never working memory.
 *
 * <p>{@link #resolve} takes the exact token a user types - {@code "$1"}, sigil included -
 * because that is what a command's raw argument text contains; centralizing the parsing here
 * gives {@code /update}, {@code /delete} and {@code /facts} exactly one implementation to
 * resolve a {@code $N} through, rather than each re-deriving it. {@link #release}/
 * {@link #releaseAll} are the same token resolution, additionally removing the mapping -
 * {@code /delete}'s own primitive, and this class's first removal path; every other command
 * only ever adds an entry. {@link #idOf} is the reverse direction, needed once pattern
 * addressing exists - {@code /update} and {@code /delete} both resolve a {@code $N} the user
 * typed forward, and a pattern match resolves an object to a handle to an id, backward.
 *
 * <p>{@link #reconcile} exists because a rule's own consequence can call {@code insert} or
 * {@code insertLogical} and get back a real, live {@code FactHandle} that never passes through
 * {@link #assign} - the engine hands it to the consequence, not to the shell. Left
 * unreconciled, such a fact is counted by {@code KieSession.getFactCount()} and returned by
 * {@code getObjects()}, yet invisible to every command built on this registry, {@code /facts}
 * included.
 *
 * <p><b>{@link #reconcile} adds and never removes, so an entry can outlive its fact.</b> A
 * rule's own consequence can call {@code delete($p)} just as it can call {@code insert}, and
 * that retraction never passes through {@link #release} either - leaving {@code $n} mapped to a
 * handle {@code KieSession.getObject} now answers {@code null} for. Removing such entries here
 * is deliberately <em>not</em> this class's job: liveness is a question about a session, and
 * this class is session-unaware by design (see above). What follows is that <b>every caller
 * that dereferences a resolved handle must treat {@code null} as "not live"</b>.
 *
 * <p>Not thread-safe, for the same reason {@code SnippetStore} is not: the shell is
 * single-threaded by design.
 */
public final class FactHandleRegistry {

    private final Map<Integer, FactHandle> byId = new LinkedHashMap<>();
    // T-10, M18 (d-stale): the generation current when each id was minted, kept separately from
    // byId because remapAfterEngineReplacement needs the two to diverge - it leaves an orphaned
    // (already-retracted-before-the-swap) id's entry in byId untouched while this map is what
    // lets a later lookup see that its generation no longer matches. Every *removal* path clears
    // both together (reset, release, releaseAll - the last two corrected by the post-M19 review,
    // Y6): an id that no longer resolves must not still report a generation. Never read directly by a caller outside generationOf/bumpGeneration -
    // every $N-minting call site asks this registry, never engine.engineGeneration() fresh,
    // which is the defect US-42's fourth scenario names ("an id is always paired with the
    // current generation and can never be stale").
    private final Map<Integer, Long> generationById = new LinkedHashMap<>();
    private long currentGeneration = 0;
    private int nextId = 1;

    /** Assigns the next id to {@code handle} and returns it. Monotonic, never reused. */
    public int assign(FactHandle handle) {
        int id = nextId++;
        byId.put(id, handle);
        generationById.put(id, currentGeneration);
        return id;
    }

    /**
     * The generation {@code id} (e.g. {@code "$3"}) was minted under - {@link Optional#empty()}
     * for malformed input or an id never assigned. A caller building a {@link
     * dev.kierat.drlshell.spi.FactRef} for an explicit {@code $N} always asks here
     * rather than reading {@code Engine#engineGeneration()} fresh - see the class Javadoc above
     * {@link #generationById}.
     */
    public OptionalLong generationOf(String id) {
        OptionalInt parsed = parseId(id);
        if (parsed.isEmpty()) {
            return OptionalLong.empty();
        }
        Long generation = generationById.get(parsed.getAsInt());
        return generation == null ? OptionalLong.empty() : OptionalLong.of(generation);
    }

    /**
     * Records the generation an id was <em>seen</em> under, for an id this registry never minted -
     * an attached session's {@code $N} belongs to the engine, not to this map's own {@code byId}.
     *
     * <p><b>Added by the post-M19 review ({@code Y10}, found by {@code Y9}'s own new acceptance
     * suite).</b> Without it, every {@code FactRef} the shell built for an attached session read
     * {@code Engine.engineGeneration()} fresh and therefore always looked current - so a service
     * that restarted answered "no such fact $1" instead of "$1 belongs to a session that no longer
     * exists", which is exactly the distinction {@code US-42}'s tenth scenario exists to make.
     * The generation travels back out on every {@link dev.kierat.drlshell.spi.FactSnapshot}
     * the engine returns; this is where it is kept, so {@link #generationOf} can answer with the
     * generation the author's id actually belongs to.
     *
     * <p>Never called for a local session: {@link #assign} already records the generation there,
     * and overwriting it from a later read would defeat {@code d-stale}'s own orphan detection.
     */
    public void rememberGeneration(int id, long generation) {
        generationById.put(id, generation);
    }

    /**
     * {@code RuleBase.installCarryingAgendaGroup}'s own real swap (C-19) - called once per
     * genuine generation change, never for the compensating rollback a rejected build's own
     * recovery remap performs (nothing changed there from the author's point of view). Called
     * <em>before</em> {@link #remapAfterEngineReplacement} for the same swap, so a remapped id is
     * tagged with the generation it now belongs to and an orphaned one keeps the generation it
     * had - which is what lets {@link #generationOf} tell the two apart afterward.
     */
    public void bumpGeneration() {
        currentGeneration++;
    }

    /** The generation newly minted ids are tagged with right now - {@code LocalEngine}'s own {@code engineGeneration}. */
    public long currentGeneration() {
        return currentGeneration;
    }

    /**
     * Every {@code (id, handle)} pair this registry holds, in the order ids were assigned -
     * the order {@link LinkedHashMap} already preserves internally.
     */
    public List<Entry> entries() {
        return byId.entrySet().stream().map(e -> new Entry(e.getKey(), e.getValue())).toList();
    }

    /** One {@code (id, handle)} pair, as returned by {@link #entries()}. */
    public record Entry(int id, FactHandle handle) {}

    /**
     * Assigns an id to every handle in {@code liveHandles} this registry does not already
     * hold - the same monotonic id space {@link #assign} hands out, so a handle reconciled
     * here today keeps that exact id on every later call, whether the caller reconciles again
     * or the handle later comes back through {@link #resolve}. A handle already known (because
     * {@link #assign} was called for it directly, by {@code /insert} or {@code /update}, or by
     * an earlier {@code reconcile} call) is left untouched - never reassigned, never
     * duplicated. Order among newly discovered handles follows {@code liveHandles}' own
     * iteration order, which is all a single reconciling caller needs: nothing here promises
     * an order stable across two different {@code KieSession} states.
     *
     * <p><b>Identity, not equality.</b> Two handles from two different sessions can be equal to
     * each other - measured: the first fact inserted into any two sessions compares identically.
     * A plain hash set would treat that as "already known" and silently swallow a genuinely new
     * handle from a replaced session, leaving a stale entry unnoticed.
     */
    public void reconcile(Iterable<FactHandle> liveHandles) {
        Set<FactHandle> known = Collections.newSetFromMap(new IdentityHashMap<>());
        known.addAll(byId.values());
        for (FactHandle handle : liveHandles) {
            if (known.add(handle)) {
                assign(handle);
            }
        }
    }

    /**
     * The handle behind {@code id} (e.g. {@code "$2"}), if any. Malformed input - no leading
     * {@code $}, or a non-numeric suffix - resolves to {@link Optional#empty()} rather than
     * throwing, the same discipline applied to user input elsewhere in this codebase.
     */
    public Optional<FactHandle> resolve(String id) {
        OptionalInt parsed = parseId(id);
        return parsed.isPresent() ? Optional.ofNullable(byId.get(parsed.getAsInt())) : Optional.empty();
    }

    /**
     * The id {@code handle} is currently known under, if any - the reverse of {@link
     * #resolve}. {@code /update} and {@code /delete} both resolve a {@code $N} the user typed
     * <em>forward</em> and never need this; pattern addressing is the consumer that does - a
     * match hands back a fact, {@code KieSession.getFactHandle(fact)} turns that into a
     * {@link FactHandle}, and only then does resolving <em>that</em> to a shell id need this
     * direction.
     *
     * <p>A linear scan of {@link #entries()}, not a second, indexed map: REPL-scale working
     * memory (hundreds of facts) makes an index unwarranted, and {@link #resolve}'s own forward
     * map stays the only indexed lookup this class needs.
     *
     * <p><b>Identity, not equality</b>, for the same measured reason every other lookup here
     * uses it: two handles from two different sessions can be equal to each other. This class's
     * contract - a handle already known is left untouched, never reassigned, never duplicated -
     * is stated in terms of identity.
     */
    public OptionalInt idOf(FactHandle handle) {
        for (Map.Entry<Integer, FactHandle> entry : byId.entrySet()) {
            if (entry.getValue() == handle) {
                return OptionalInt.of(entry.getKey());
            }
        }
        return OptionalInt.empty();
    }

    /**
     * Removes {@code id}'s mapping, if any, and returns the handle it held - {@link
     * Optional#empty()} for an id never assigned or already released, the same discipline
     * {@link #resolve} already applies to malformed input. {@link #nextId} is untouched: an
     * id, once handed out by {@link #assign}, is never handed out again, whether or not it is
     * later released - the class's own "monotonic, never reused" guarantee holds for removal
     * exactly as it already does for assignment.
     */
    public Optional<FactHandle> release(String id) {
        OptionalInt parsed = parseId(id);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        // Post-M19 review (Y6): the generation record goes with the handle. An id that no longer
        // resolves must not still answer generationOf - the two maps are separate because
        // remapAfterEngineReplacement needs them to diverge for an *orphaned* id, never because a
        // removal may leave one of them behind.
        generationById.remove(parsed.getAsInt());
        return Optional.ofNullable(byId.remove(parsed.getAsInt()));
    }

    /**
     * Clears every mapping this registry holds and returns what it held, in assignment order -
     * {@code /delete --all}'s own primitive: capture every live entry before a caller retracts
     * each handle from the session, in one pass. {@link #nextId} is untouched, the same
     * reasoning as {@link #release}.
     */
    public List<Entry> releaseAll() {
        List<Entry> released = entries();
        byId.clear();
        // Post-M19 review (Y6), for release()'s own reason: every id released here stops
        // resolving, so none of them may keep answering generationOf either.
        generationById.clear();
        return released;
    }

    /**
     * Clears every mapping this registry holds <em>and</em> restarts {@link #nextId} at 1 -
     * {@code /reset}'s own primitive, deliberately not a reuse of {@link #releaseAll}, whose
     * own contract leaves {@code nextId} untouched on purpose (an id, once handed out, is never
     * reused - {@code /delete --all}'s own id space stays monotonic). {@code /reset} wants the
     * opposite: fact handle ids restart at {@code $1}, which is why this method exists beside
     * {@link #releaseAll} rather than a flag bent onto it.
     *
     * <p><b>T-10, M18:</b> also clears {@link #generationById}. No {@link #bumpGeneration} call
     * belongs here: a {@code FactRef} is always built fresh from this registry's own current
     * state at the point it is used ({@link #generationOf}), never held across commands, so
     * there is no surviving reference a generation change on this path could ever be compared
     * against - unlike {@link #remapAfterEngineReplacement}, which deliberately preserves an
     * orphaned id's entry for exactly that comparison.
     */
    public void reset() {
        byId.clear();
        generationById.clear();
        nextId = 1;
    }

    /**
     * After {@code RuleBase} replaces the live session (installing a rule that carries
     * {@code agenda-group}/{@code ruleflow-group}), every {@code $N} must keep meaning what it
     * meant before the swap - this is what makes that true. Keyed by <em>identity</em>, never
     * {@link FactHandle#equals}: two {@code FactHandle}s from two different {@code KieSession}s
     * can be equal to each other (the same "first fact inserted" shape in both sessions), which
     * would make a plain {@code HashMap} lookup unsound here - an {@link IdentityHashMap} is
     * what actually correlates "this exact old object" to its replacement, the same object
     * identity {@code RuleBase} paired them by in the first place.
     *
     * <p>An id whose handle is not among {@code remapped} is left untouched - its fact was
     * already retracted before the swap (a rule's own consequence, {@link #reconcile}'s own
     * documented gap), so the handle it holds was already stale before this call, in exactly
     * the sense {@code /facts}/{@code /update}/{@code /delete} already treat as "not live":
     * dereferencing it against the new session answers {@code null}, never throws.
     */
    public void remapAfterEngineReplacement(List<RuleBase.HandleRemap> remapped) {
        Map<FactHandle, FactHandle> byOldIdentity = new IdentityHashMap<>();
        for (RuleBase.HandleRemap pair : remapped) {
            byOldIdentity.put(pair.oldHandle(), pair.newHandle());
        }
        for (Map.Entry<Integer, FactHandle> entry : byId.entrySet()) {
            FactHandle newHandle = byOldIdentity.get(entry.getValue());
            if (newHandle != null) {
                entry.setValue(newHandle);
                // T-10: this id survives into the new generation - tagged with it, so a FactRef
                // minted for it from here on matches. An id with no entry here (its fact was
                // already retracted before the swap) is left at whatever generation it already
                // had, which generationOf now reports as stale once the caller bumped it.
                generationById.put(entry.getKey(), currentGeneration);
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
