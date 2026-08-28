package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.Shell;

/**
 * T3 (US-16): {@link FactHandleRegistry} in isolation — the bidirectional map between a shell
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
    @DisplayName("T3's own first failing test: three assign calls hand out 1, 2, 3 in order; "
            + "resolve(\"$2\") returns the second handle; resolve(\"$99\") is empty")
    void assignHandsOutMonotonicIdsAndResolveFindsThem() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.session().insert("first");
        FactHandle second = shell.session().insert("second");
        FactHandle third = shell.session().insert("third");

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
        FactHandle ann = shell.session().insert("ann");
        FactHandle bob = shell.session().insert("bob");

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
    @DisplayName("T2's own first failing test: entries() returns three (id, handle) pairs "
            + "in assignment order, each pairing the id assign() returned with the exact "
            + "handle passed to it")
    void entriesReflectsAssignmentOrder() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle first = shell.session().insert("first");
        FactHandle second = shell.session().insert("second");
        FactHandle third = shell.session().insert("third");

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
    @DisplayName("an id, once assigned, keeps its position in entries() — the same "
            + "monotonic discipline idsAreMonotonicAndNeverReused already proves for assign")
    void entriesKeepsIdsInTheOrderTheyWereAssigned() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle ann = shell.session().insert("ann");
        FactHandle bob = shell.session().insert("bob");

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
    @DisplayName("US-20 amendment: reconcile() assigns an id to a handle the registry never "
            + "saw through assign() — the shape a rule's own consequence leaves behind, "
            + "insertLogical included, since the engine hands that handle to the consequence "
            + "rather than to the shell")
    void reconcileAssignsIdsToHandlesNeverPassedToAssign() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle insertedByShell = shell.session().insert("ann");
        registry.assign(insertedByShell);
        FactHandle insertedByEngine = shell.session().insert("bob");

        registry.reconcile(shell.session().getFactHandles());

        assertThat(registry.entries())
                .extracting(FactHandleRegistry.Entry::handle)
                .containsExactlyInAnyOrder(insertedByShell, insertedByEngine);
    }

    @Test
    @DisplayName("reconcile() never reassigns a handle's existing id, and never hands the "
            + "same id to two handles")
    void reconcileKeepsExistingIdsStableAndUnique() {
        FactHandleRegistry registry = new FactHandleRegistry();
        FactHandle insertedByShell = shell.session().insert("ann");
        int shellAssignedId = registry.assign(insertedByShell);
        FactHandle insertedByEngine = shell.session().insert("bob");

        registry.reconcile(shell.session().getFactHandles());
        registry.reconcile(shell.session().getFactHandles());

        assertThat(registry.resolve("$" + shellAssignedId)).contains(insertedByShell);
        assertThat(registry.entries()).extracting(FactHandleRegistry.Entry::id).doesNotHaveDuplicates();
        assertThat(registry.entries()).hasSize(2);
        assertThat(registry.entries())
                .filteredOn(entry -> entry.handle().equals(insertedByEngine))
                .hasSize(1);
    }
}
