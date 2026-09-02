package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;

/**
 * Pins {@code C-23}: <b>a query resource added to a {@code KieBase} while the live session
 * holds un-propagated inserts can never be removed again.</b> Removing it throws a raw
 * {@code NullPointerException} out of {@code drools-core} -
 * {@code EagerPhreakBuilder$Remove.removeExistingPaths}, on
 * {@code SegmentMemory$SegmentPrototype.getNodesInSegment()} returning {@code null} - past every
 * guard this shell has.
 *
 * <p>Asserts Drools' behaviour, not this project's - {@link ImportContractTest}'s and
 * {@link GlobalContractTest}'s own discipline. The shell closes this by flushing propagation
 * before every resource install ({@code RuleBase.flushPropagation}); that closure is proven
 * separately, at the {@code Shell} level, by {@code ShellTest}'s own {@code PropagationFlush}
 * class. This file exists only to pin what the engine does when nothing stops it, so that a
 * Drools upgrade which fixes it is noticed rather than silently relied on.
 *
 * <p><b>Three things here are the whole finding, and each is a separate test below.</b> The
 * damage is done at <em>add</em> time, not removal time: the identical bound-0 flush that
 * prevents it entirely when run before the add repairs nothing at all when run before the
 * remove. And a <em>rule</em> resource in the byte-for-byte identical position removes cleanly -
 * this is specific to a query, which is why five milestones of installing and removing rules
 * never met it.
 */
class QueryResourceRemovalContractTest {

    private static final String DECLARE_PERSON = "package shell;\ndeclare Person\n  age : int\nend\n";
    // A sibling rule, present from the start. Without at least one rule in the KieBase the
    // removal below is clean - the crash needs a rule network to have segments at all.
    private static final String SIBLING_RULE = "package shell;\nrule \"keep\" when $p : Person(age > 0) then end\n";
    private static final String QUERY = "package shell;\nquery \"q\"()\n  $x : Person(age < 100)\nend\n";
    private static final String LATER_RULE = "package shell;\nrule \"later\" when $p : Person(age > 1) then end\n";

    @Nested
    @DisplayName("a query resource added while inserts are un-propagated")
    class AddedUnpropagated {

        @Test
        @DisplayName("cannot be removed again - a raw NullPointerException out of drools-core")
        void cannotBeRemovedAgain() {
            try (SessionFixture fixture = primedWithAnUnpropagatedFact()) {
                fixture.write("q", QUERY);
                fixture.rebuildAndPromote();

                fixture.delete("q");

                assertThatThrownBy(fixture::rebuildAndPromote)
                        .isInstanceOf(NullPointerException.class)
                        .hasMessageContaining("getNodesInSegment()");
            }
        }

        @Test
        @DisplayName("is not repaired by a bound-0 fire before the removal - the damage is done at add time")
        void isNotRepairedByAFlushBeforeTheRemoval() {
            try (SessionFixture fixture = primedWithAnUnpropagatedFact()) {
                fixture.write("q", QUERY);
                fixture.rebuildAndPromote();

                // The identical call that prevents this entirely one test below, made one step
                // too late. It genuinely forces propagation - it is simply not what the removal
                // path reads.
                fixture.session().fireAllRules(0);
                fixture.delete("q");

                assertThatThrownBy(fixture::rebuildAndPromote)
                        .isInstanceOf(NullPointerException.class)
                        .hasMessageContaining("getNodesInSegment()");
            }
        }
    }

    @Test
    @DisplayName("a bound-0 fire before the add makes the later removal clean")
    void aFlushBeforeTheAddMakesTheRemovalClean() {
        try (SessionFixture fixture = primedWithAnUnpropagatedFact()) {
            fixture.session().fireAllRules(0);

            fixture.write("q", QUERY);
            fixture.rebuildAndPromote();
            fixture.delete("q");

            assertThatCode(fixture::rebuildAndPromote).doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("a rule resource in the identical position removes cleanly with no flush at all")
    void aRuleInTheIdenticalPositionRemovesCleanly() {
        try (SessionFixture fixture = primedWithAnUnpropagatedFact()) {
            fixture.write("later", LATER_RULE);
            fixture.rebuildAndPromote();
            fixture.delete("later");

            assertThatCode(fixture::rebuildAndPromote)
                    .as("the crash is specific to a query resource, not to removing a resource "
                            + "that was added while inserts were un-propagated")
                    .doesNotThrowAnyException();
        }
    }

    /**
     * A live session holding one {@code Person} that has never had Phreak's own lazy
     * propagation forced - no fire of any kind, bounded or not - with one sibling rule already
     * installed.
     */
    private static SessionFixture primedWithAnUnpropagatedFact() {
        SessionFixture fixture = new SessionFixture();
        fixture.write("t", DECLARE_PERSON).write("keep", SIBLING_RULE);
        SessionFixture.capturingConsole(fixture::buildAll);
        fixture.newSession();
        try {
            FactType person = fixture.factType("Person");
            Object fact = person.newInstance();
            person.set(fact, "age", 30);
            fixture.session().insert(fact);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("could not build a Person fact", e);
        }
        return fixture;
    }
}
