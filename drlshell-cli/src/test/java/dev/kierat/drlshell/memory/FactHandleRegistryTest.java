package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.engine.RuleBase;

/**
 * {@link FactHandleRegistry} in isolation - the bidirectional map between a shell
 * id ({@code $1}, {@code $2}, …) and a Drools {@link FactHandle}. Real {@link FactHandle}
 * instances are sourced from a live {@link Shell}'s session (no mocking library is on this
 * project's classpath, and a hand-rolled fake would not be a genuine {@code FactHandle}
 * anyway); the registry itself has no dependency on {@code Shell} or {@code RuleBase}.
 */
class FactHandleRegistryTest {

    private final Shell shell = new Shell();

    @AfterEach
    void closeShell() {
        shell.close();
    }

    @Test
    @DisplayName("three assign calls hand out 1, 2, 3 in order; "
            + "resolve(\"$2\") returns the second handle; resolve(\"$99\") is empty")
    void assignHandsOutMonotonicIdsAndResolveFindsThem() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        FactHandle second = shell.ruleBase().session().insert("second");
        FactHandle third = shell.ruleBase().session().insert("third");

        assertThat(registry.assign(first)).isEqualTo(1);
        assertThat(registry.assign(second)).isEqualTo(2);
        assertThat(registry.assign(third)).isEqualTo(3);

        assertThat(registry.resolve("$2")).contains(second);
        assertThat(registry.resolve("$99")).isEmpty();
    }

    @Test
    @DisplayName("ids are monotonic across the registry's whole lifetime (same shape as "
            + "SnippetStoreTest's idsAreMonotonicAndNeverReused)")
    void idsAreMonotonicAndNeverReused() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle ann = shell.ruleBase().session().insert("ann");
        FactHandle bob = shell.ruleBase().session().insert("bob");

        int annId = registry.assign(ann);
        int bobId = registry.assign(bob);

        assertThat(annId).isEqualTo(1);
        assertThat(bobId).isEqualTo(2);
        assertThat(registry.resolve("$" + annId)).contains(ann);
        assertThat(registry.resolve("$" + bobId)).contains(bob);
    }

    @Test
    @DisplayName("an id with no leading '$', or that is not a number, resolves to nothing "
            + "rather than throwing")
    void aMalformedTokenResolvesToNothing() {
        FactHandleRegistry registry = new FactHandleRegistry();

        assertThat(registry.resolve("2")).isEmpty();
        assertThat(registry.resolve("$abc")).isEmpty();
        assertThat(registry.resolve("")).isEmpty();
    }

    @Test
    @DisplayName("entries() returns three (id, handle) pairs "
            + "in assignment order, each pairing the id assign() returned with the exact "
            + "handle passed to it")
    void entriesReflectsAssignmentOrder() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        FactHandle second = shell.ruleBase().session().insert("second");
        FactHandle third = shell.ruleBase().session().insert("third");

        int firstId = registry.assign(first);
        int secondId = registry.assign(second);
        int thirdId = registry.assign(third);

        assertThat(registry.entries())
                .extracting(FactHandleRegistry.Entry::id, FactHandleRegistry.Entry::handle)
                .containsExactly(
                        tuple(firstId, first),
                        tuple(secondId, second),
                        tuple(thirdId, third));
    }

    @Test
    @DisplayName("an id, once assigned, keeps its position in entries() - the same "
            + "monotonic discipline idsAreMonotonicAndNeverReused already proves for assign")
    void entriesKeepsIdsInTheOrderTheyWereAssigned() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle ann = shell.ruleBase().session().insert("ann");
        FactHandle bob = shell.ruleBase().session().insert("bob");

        registry.assign(ann);
        registry.assign(bob);

        assertThat(registry.entries()).extracting(FactHandleRegistry.Entry::id)
                .containsExactly(1, 2);
    }

    @Test
    @DisplayName("entries() on a fresh registry is empty, not null")
    void entriesOnAFreshRegistryIsEmpty() {
        assertThat(new FactHandleRegistry().entries()).isEmpty();
    }

    @Test
    @DisplayName("reconcile() assigns an id to a handle the registry never "
            + "saw through assign() - the shape a rule's own consequence leaves behind, "
            + "insertLogical included, since the engine hands that handle to the consequence "
            + "rather than to the shell")
    void reconcileAssignsIdsToHandlesNeverPassedToAssign() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle insertedByShell = shell.ruleBase().session().insert("ann");
        registry.assign(insertedByShell);
        FactHandle insertedByEngine = shell.ruleBase().session().insert("bob");

        registry.reconcile(shell.ruleBase().session().getFactHandles());

        assertThat(registry.entries())
                .extracting(FactHandleRegistry.Entry::handle)
                .containsExactlyInAnyOrder(insertedByShell, insertedByEngine);
    }

    @Test
    @DisplayName("reconcile() never reassigns a handle's existing id, and never hands the "
            + "same id to two handles")
    void reconcileKeepsExistingIdsStableAndUnique() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle insertedByShell = shell.ruleBase().session().insert("ann");
        int shellAssignedId = registry.assign(insertedByShell);
        FactHandle insertedByEngine = shell.ruleBase().session().insert("bob");

        registry.reconcile(shell.ruleBase().session().getFactHandles());
        registry.reconcile(shell.ruleBase().session().getFactHandles());

        assertThat(registry.resolve("$" + shellAssignedId)).contains(insertedByShell);
        assertThat(registry.entries()).extracting(FactHandleRegistry.Entry::id).doesNotHaveDuplicates();
        assertThat(registry.entries()).hasSize(2);
        assertThat(registry.entries())
                .filteredOn(entry -> entry.handle().equals(insertedByEngine))
                .hasSize(1);
    }

    @Test
    @DisplayName("release($2) removes only that "
            + "mapping and returns the handle that was there")
    void releaseRemovesOnlyTheNamedMappingAndReturnsItsHandle() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        FactHandle second = shell.ruleBase().session().insert("second");
        FactHandle third = shell.ruleBase().session().insert("third");
        registry.assign(first);
        registry.assign(second);
        registry.assign(third);

        Optional<FactHandle> released = registry.release("$2");

        assertThat(released).contains(second);
        assertThat(registry.resolve("$2")).isEmpty();
        assertThat(registry.resolve("$1")).contains(first);
        assertThat(registry.resolve("$3")).contains(third);
    }

    @Test
    @DisplayName("release() on an id never assigned returns empty and changes nothing")
    void releaseOnAnUnassignedIdReturnsEmpty() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        registry.assign(first);

        assertThat(registry.release("$99")).isEmpty();
        assertThat(registry.entries()).hasSize(1);
    }

    @Test
    @DisplayName("release() on an id already released returns empty the second time")
    void releaseOnAnAlreadyReleasedIdReturnsEmptyTheSecondTime() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        registry.assign(first);

        assertThat(registry.release("$1")).contains(first);
        assertThat(registry.release("$1")).isEmpty();
    }

    @Test
    @DisplayName("a release() never frees a slot for reuse: the next assign() still hands "
            + "out an id strictly greater than any ever assigned")
    void releaseNeverFreesAnIdForReuse() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        FactHandle second = shell.ruleBase().session().insert("second");
        registry.assign(first);
        registry.assign(second);
        registry.release("$1");
        registry.release("$2");

        FactHandle third = shell.ruleBase().session().insert("third");
        assertThat(registry.assign(third)).isEqualTo(3);
    }

    @Test
    @DisplayName("releaseAll() on an empty registry returns an empty list, and is idempotent")
    void releaseAllOnAnEmptyRegistryReturnsEmpty() {
        FactHandleRegistry registry = new FactHandleRegistry();

        assertThat(registry.releaseAll()).isEmpty();
        assertThat(registry.releaseAll()).isEmpty();
    }

    @Test
    @DisplayName("releaseAll() clears every mapping and returns every (id, handle) pair it "
            + "held, in assignment order")
    void releaseAllClearsEveryMappingAndReturnsThemInAssignmentOrder() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        FactHandle second = shell.ruleBase().session().insert("second");
        registry.assign(first);
        registry.assign(second);

        List<FactHandleRegistry.Entry> released = registry.releaseAll();

        assertThat(released).extracting(FactHandleRegistry.Entry::id, FactHandleRegistry.Entry::handle)
                .containsExactly(tuple(1, first), tuple(2, second));
        assertThat(registry.entries()).isEmpty();
        assertThat(registry.resolve("$1")).isEmpty();
    }

    @Test
    @DisplayName("releaseAll() followed by assign() continues the same monotonic sequence, "
            + "not restarting at $1")
    void releaseAllThenAssignContinuesTheMonotonicSequence() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        FactHandle second = shell.ruleBase().session().insert("second");
        registry.assign(first);
        registry.assign(second);
        registry.releaseAll();

        FactHandle third = shell.ruleBase().session().insert("third");
        assertThat(registry.assign(third)).isEqualTo(3);
    }

    @Test
    @DisplayName("reset() clears every mapping and restarts nextId at 1, unlike "
            + "releaseAll() which leaves it monotonic")
    void resetClearsEveryMappingAndRestartsIdsAtOne() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        FactHandle second = shell.ruleBase().session().insert("second");
        registry.assign(first);
        registry.assign(second);

        registry.reset();

        assertThat(registry.entries()).isEmpty();
        assertThat(registry.resolve("$1")).isEmpty();
        assertThat(registry.resolve("$2")).isEmpty();

        FactHandle third = shell.ruleBase().session().insert("third");
        assertThat(registry.assign(third)).isEqualTo(1);
    }

    @Test
    @DisplayName("reset() on an empty registry is a no-op, and idempotent")
    void resetOnAnEmptyRegistryIsANoOp() {
        FactHandleRegistry registry = new FactHandleRegistry();

        registry.reset();
        registry.reset();

        assertThat(registry.entries()).isEmpty();
        FactHandle first = shell.ruleBase().session().insert("first");
        assertThat(registry.assign(first)).isEqualTo(1);
    }

    @Test
    @DisplayName("idOf(handle) returns the id it was "
            + "assigned under")
    void idOfReturnsTheAssignedId() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.ruleBase().session().insert("first");
        FactHandle second = shell.ruleBase().session().insert("second");
        registry.assign(first);
        int secondId = registry.assign(second);

        assertThat(registry.idOf(second)).hasValue(secondId);
    }

    @Test
    @DisplayName("idOf() on a handle never assigned, or already released, is empty")
    void idOfOnAnUnknownOrReleasedHandleIsEmpty() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle assigned = shell.ruleBase().session().insert("ann");
        FactHandle neverAssigned = shell.ruleBase().session().insert("bob");
        int id = registry.assign(assigned);

        assertThat(registry.idOf(neverAssigned)).isEmpty();

        registry.release("$" + id);
        assertThat(registry.idOf(assigned)).isEmpty();
    }

    @Test
    @DisplayName("idOf() is a live lookup, not cached: a handle released then a different "
            + "handle reconciled in produces a different id")
    void idOfReflectsCurrentStateNotACachedOne() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle ann = shell.ruleBase().session().insert("ann");
        int annId = registry.assign(ann);
        shell.ruleBase().session().delete(ann);
        registry.release("$" + annId);

        FactHandle bob = shell.ruleBase().session().insert("bob");
        registry.reconcile(shell.ruleBase().session().getFactHandles());

        assertThat(registry.idOf(bob)).hasValue(2);
    }

    @Test
    @DisplayName("idOf() compares by identity, not equality - two "
            + "genuinely different sessions' own first FactHandle can be equal to each other "
            + "(the same measurement remapAfterEngineReplacement's own test above already "
            + "relies on), and this method must not confuse the two")
    void idOfComparesByIdentityNotEquality() {
        try (Shell otherShell = new Shell()) {
            FactHandleRegistry registry = new FactHandleRegistry();
            FactHandle ownHandle = shell.ruleBase().session().insert("ann");
            int ownId = registry.assign(ownHandle);
            FactHandle foreignHandle = otherShell.ruleBase().session().insert("ann");

            assertThat(ownHandle)
                    .as("the two handles must actually be equal() for this test to prove "
                            + "anything about identity-vs-equality")
                    .isEqualTo(foreignHandle);
            assertThat(registry.idOf(foreignHandle))
                    .as("a handle from a session this registry never assigned must not "
                            + "resolve to another session's handle merely because the two "
                            + "compare equal")
                    .isEmpty();
            assertThat(registry.idOf(ownHandle)).hasValue(ownId);
        }
    }

    @Test
    @DisplayName("remapAfterEngineReplacement points $N at the new handle, using two genuinely different sessions' own "
            + "real FactHandles - never a handle from the same session twice, which would not exercise the "
            + "identity-keyed lookup this method depends on - two handles from different sessions can be equal to each "
            + "other, measured")
    void remapAfterEngineReplacementPointsIdsAtTheNewHandle() {
        try (Shell otherShell = new Shell()) {
            FactHandleRegistry registry = new FactHandleRegistry();
            FactHandle oldHandle = shell.ruleBase().session().insert("ann");
            int id = registry.assign(oldHandle);
            FactHandle newHandle = otherShell.ruleBase().session().insert("ann");

            registry.remapAfterEngineReplacement(List.of(new RuleBase.HandleRemap(oldHandle, newHandle)));

            assertThat(registry.resolve("$" + id)).hasValue(newHandle);
        }
    }

    @Test
    @DisplayName("an id whose handle is not among the remapped pairs is left untouched - its "
            + "fact was already retracted before the swap, and the stale handle it holds is "
            + "already the \"not live\" signal every caller treats it as (measured directly: "
            + "a new session answers null for a handle from a disposed one, never throws)")
    void anUnmappedIdIsLeftUntouched() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle ghostHandle = shell.ruleBase().session().insert("already-retracted");
        int ghostId = registry.assign(ghostHandle);

        registry.remapAfterEngineReplacement(List.of());

        assertThat(registry.resolve("$" + ghostId)).hasValue(ghostHandle);
    }

    @Test
    @DisplayName("T-10 (M18): a remapped id is tagged with the generation it survives into - "
            + "C-19's own live swap, with bumpGeneration called first the way LocalEngine.install "
            + "always calls it, before remapAfterEngineReplacement")
    void aRemappedIdIsTaggedWithTheNewGeneration() {
        try (Shell otherShell = new Shell()) {
            FactHandleRegistry registry = new FactHandleRegistry();
            FactHandle oldHandle = shell.ruleBase().session().insert("ann");
            int id = registry.assign(oldHandle);
            FactHandle newHandle = otherShell.ruleBase().session().insert("ann");

            registry.bumpGeneration();
            registry.remapAfterEngineReplacement(List.of(new RuleBase.HandleRemap(oldHandle, newHandle)));

            assertThat(registry.generationOf("$" + id)).hasValue(registry.currentGeneration());
        }
    }

    @Test
    @DisplayName("T-10 (M18), C-21's own discarded-session case: an orphaned id - already "
            + "retracted before a live swap - keeps its old generation, which is what lets a "
            + "later lookup see it no longer matches and report it stale rather than as an "
            + "ordinary retracted fact")
    void anOrphanedIdKeepsItsOldGenerationAfterASwap() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle ghostHandle = shell.ruleBase().session().insert("already-retracted");
        int ghostId = registry.assign(ghostHandle);
        long generationBeforeSwap = registry.generationOf("$" + ghostId).orElseThrow();

        registry.bumpGeneration();
        registry.remapAfterEngineReplacement(List.of());

        assertThat(registry.generationOf("$" + ghostId)).hasValue(generationBeforeSwap);
        assertThat(registry.generationOf("$" + ghostId).orElseThrow())
                .as("stale relative to what the registry now considers current")
                .isLessThan(registry.currentGeneration());
    }

    @Test
    @DisplayName("post-M19 review (Y6): release() drops the released id's generation with its "
            + "handle - the two maps move together on every removal path, not only on reset()")
    void releaseClearsTheRecordedGeneration() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle handle = shell.ruleBase().session().insert("ann");
        int id = registry.assign(handle);
        assertThat(registry.generationOf("$" + id)).isPresent();

        registry.release("$" + id);

        assertThat(registry.resolve("$" + id)).isEmpty();
        assertThat(registry.generationOf("$" + id)).isEmpty();
    }

    @Test
    @DisplayName("post-M19 review (Y6): releaseAll() drops every released id's generation too - "
            + "/delete --all leaves no half-entry behind")
    void releaseAllClearsEveryRecordedGeneration() {
        FactHandleRegistry registry = new FactHandleRegistry();
        int first = registry.assign(shell.ruleBase().session().insert("ann"));
        int second = registry.assign(shell.ruleBase().session().insert("bo"));

        registry.releaseAll();

        assertThat(registry.generationOf("$" + first)).isEmpty();
        assertThat(registry.generationOf("$" + second)).isEmpty();
    }

    @Test
    @DisplayName("T-10 (M18): reset() clears the generation record along with the id map, so a "
            + "reissued id starts fresh rather than carrying a stale tag forward")
    void resetClearsRecordedGenerations() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle handle = shell.ruleBase().session().insert("ann");
        int id = registry.assign(handle);
        assertThat(registry.generationOf("$" + id)).isPresent();

        registry.reset();

        assertThat(registry.generationOf("$" + id)).isEmpty();
    }
}
