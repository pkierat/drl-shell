package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;
import org.kie.api.runtime.rule.QueryResultsRow;

/**
 * Pins the incremental rule-base strategy the whole design rests on (D-1, D-2), and the
 * engine constraints that shaped it (C-2, C-3, C-6).
 *
 * <p>These are characterization tests of Drools, not of this project's code. They exist
 * because the strategy leans on {@code kie-internal}, which carries no compatibility
 * promise: when a Drools upgrade changes any of this, the failure should land here rather
 * than in a user's session.
 */
class IncrementalRuleBaseTest {

    private static final String PREAMBLE = """
            package shell;
            global java.util.List fired;
            """;
    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;
    private static final String RULE_ADULT_18 = PREAMBLE + """
            rule "adult"
            when $p : Person(age >= 18)
            then fired.add("adult:" + $p.getName());
            end
            """;
    private static final String RULE_ADULT_21 = RULE_ADULT_18.replace("age >= 18", "age >= 21");
    private static final String RULE_SENIOR = PREAMBLE + """
            rule "senior"
            when $p : Person(age >= 65)
            then fired.add("senior:" + $p.getName());
            end
            """;

    /** A session holding Ann (30) and Eve (70), with rule "adult" in force and already fired. */
    private static Populated populated() {
        SessionFixture fixture = new SessionFixture();
        fixture.write("declare-person", DECLARE_PERSON).write("rule-adult", RULE_ADULT_18);
        assertThat(fixture.buildAll()).as("initial build must be clean").isEmpty();

        KieSession session = fixture.newSession();
        List<String> fired = new ArrayList<>();
        session.setGlobal("fired", fired);

        FactType type = fixture.factType("Person");
        Object ann = person(type, "Ann", 30);
        Object eve = person(type, "Eve", 70);
        FactHandle annHandle = session.insert(ann);
        session.insert(eve);
        session.fireAllRules();
        assertThat(fired).containsExactly("adult:Ann", "adult:Eve");
        fired.clear();
        return new Populated(fixture, fired, ann, annHandle, type.getFactClass());
    }

    private record Populated(SessionFixture fixture, List<String> fired, Object ann,
                             FactHandle annHandle, Class<?> personClass) {}

    private static Object person(FactType type, String name, int age) {
        try {
            Object fact = type.newInstance();
            type.set(fact, "name", name);
            type.set(fact, "age", age);
            return fact;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Nested
    @DisplayName("working memory survives a change to the rule base")
    class WorkingMemorySurvives {

        @Test
        @DisplayName("adding a rule in a new resource, which then fires on existing facts")
        void addingARule() {
            Populated state = populated();
            try (SessionFixture fixture = state.fixture()) {
                fixture.write("rule-senior", RULE_SENIOR);
                assertThat(fixture.incrementalBuild("rule-senior").getAddedMessages()).isEmpty();
                fixture.promote();

                assertThat(fixture.session().getFactCount()).isEqualTo(2);
                assertThat(fixture.hasRule("senior")).isTrue();
                assertThat(fixture.session().getFactHandle(state.ann())).isEqualTo(state.annHandle());

                fixture.session().fireAllRules();
                assertThat(state.fired())
                        .as("only the new rule has an unfired activation")
                        .containsExactly("senior:Eve");
            }
        }

        @Test
        @DisplayName("C-10: a fact inserted but never fired over is matched twice by the "
                + "first rule that can match it, once that rule is added incrementally")
        void factNeverFiredOverIsMatchedTwiceByTheFirstRuleAddedForIt() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON);
            assertThat(fixture.buildAll()).as("initial build must be clean").isEmpty();

            KieSession session = fixture.newSession();
            List<String> fired = new ArrayList<>();

            FactType type = fixture.factType("Person");
            Object ann = person(type, "Ann", 30);
            session.insert(ann);
            // Deliberately no fireAllRules() here yet — this is the one step addingARule()
            // above never takes on its own, because populated() already fired once (with
            // "adult" already installed) before this method's own facts ever existed.

            // RULE_ADULT_18 carries PREAMBLE's "global java.util.List fired;" — the global
            // does not exist in the KieBase until this incremental build lands, so it can
            // only be set on the session afterward.
            fixture.write("rule-adult", RULE_ADULT_18);
            assertThat(fixture.incrementalBuild("rule-adult").getAddedMessages()).isEmpty();
            fixture.promote();
            session.setGlobal("fired", fired);

            session.fireAllRules();

            assertThat(fired)
                    .as("not a single match — the same tuple is matched twice. Found "
                            + "empirically: calling fireAllRules() at least once between an "
                            + "insert and the next incremental rule addition — even as a "
                            + "no-op, before any rule exists to match the fact — avoids this")
                    .containsExactly("adult:Ann", "adult:Ann");

            fixture.close();
        }

        @Test
        @DisplayName("redefining a rule keeps fact and handle identity, and the declared type's class")
        void redefiningARule() {
            Populated state = populated();
            try (SessionFixture fixture = state.fixture()) {
                fixture.write("rule-adult", RULE_ADULT_21);
                assertThat(fixture.incrementalBuild("rule-adult").getAddedMessages()).isEmpty();
                fixture.promote();

                KieSession session = fixture.session();
                assertThat(session.getFactCount()).isEqualTo(2);
                assertThat(session.getObjects().contains(state.ann()))
                        .as("the very same instance is still in working memory")
                        .isTrue();
                assertThat(session.getFactHandle(state.ann())).isEqualTo(state.annHandle());
                assertThat(fixture.factType("Person").getFactClass())
                        .as("C-2: one definition per resource, so a rule change must not "
                                + "regenerate the declared type")
                        .isSameAs(state.personClass());

                session.fireAllRules();
                assertThat(state.fired())
                        .as("the redefined rule re-fires against both surviving facts. Order is "
                                + "deliberately unconstrained: after a rule base update the "
                                + "engine recreates activations in an order unrelated to "
                                + "insertion, which /fire's per-rule report must not assume")
                        .containsExactlyInAnyOrder("adult:Ann", "adult:Eve");
            }
        }

        @Test
        @DisplayName("removing a rule")
        void removingARule() {
            Populated state = populated();
            try (SessionFixture fixture = state.fixture()) {
                fixture.write("rule-senior", RULE_SENIOR);
                fixture.incrementalBuild("rule-senior");
                fixture.promote();
                assertThat(fixture.hasRule("senior")).isTrue();

                fixture.delete("rule-senior");
                assertThat(fixture.incrementalBuild("rule-senior").getAddedMessages()).isEmpty();
                fixture.promote();

                assertThat(fixture.hasRule("senior")).isFalse();
                assertThat(fixture.session().getFactCount()).isEqualTo(2);
            }
        }

        @Test
        @DisplayName("a transient query is added, run and removed without residue (D-10)")
        void transientQueryRoundTrip() {
            Populated state = populated();
            try (SessionFixture fixture = state.fixture()) {
                fixture.write("adhoc", """
                        package shell;
                        query "$adhoc$1"()
                            $p : Person($n : name, age > 25)
                        end
                        """);
                assertThat(fixture.incrementalBuild("adhoc").getAddedMessages()).isEmpty();
                fixture.promote();

                List<String> names = new ArrayList<>();
                for (QueryResultsRow row : fixture.session().getQueryResults("$adhoc$1")) {
                    names.add((String) row.get("$n"));
                }
                assertThat(names).containsExactlyInAnyOrder("Ann", "Eve");

                fixture.delete("adhoc");
                fixture.incrementalBuild("adhoc");
                fixture.promote();

                assertThat(fixture.hasQuery("$adhoc$1")).isFalse();
                assertThat(fixture.session().getFactCount()).isEqualTo(2);
            }
        }
    }

    /**
     * Found spiking `US-21` task T2 while looking for a side-effect-free way to check whether
     * anything is currently eligible to fire, as a precondition for safely closing C-10
     * without ever firing something the user has not asked for. An {@code AgendaFilter} that
     * rejects every {@code Match} looked like exactly that: a call structurally incapable of
     * executing a consequence must surely be a harmless probe. It is not — see below.
     */
    @Nested
    @DisplayName("an AgendaFilter that rejects every match discards it, rather than "
            + "deferring it for a later, unfiltered fire")
    class RejectingAgendaFilterIsDestructive {

        @Test
        @DisplayName("a genuine, already-pending match is gone after a reject-all "
                + "fireAllRules(AgendaFilter) call — a later real fireAllRules() no longer "
                + "finds it, even though nothing was ever executed for it")
        void rejectedMatchDoesNotSurviveForALaterRealFire() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON).write("rule-adult", RULE_ADULT_18);
            assertThat(fixture.buildAll()).as("initial build must be clean").isEmpty();

            KieSession session = fixture.newSession();
            List<String> fired = new ArrayList<>();
            session.setGlobal("fired", fired);

            session.insert(person(fixture.factType("Person"), "Ann", 30));
            // "adult" already exists and already matches Ann — a genuine pending activation,
            // not C-10's own "first rule added after the fact" shape.

            int rejectedCount = session.fireAllRules(match -> false);
            assertThat(rejectedCount)
                    .as("the filter accepted nothing, so nothing was executed by this call itself")
                    .isZero();
            assertThat(fired).as("no consequence ran during the filtered call").isEmpty();

            session.fireAllRules();

            assertThat(fired)
                    .as("the match Ann's insert created was not merely skipped by the "
                            + "filtered call, it was discarded outright: a genuinely "
                            + "unfiltered fire immediately afterward still finds nothing to "
                            + "fire for it")
                    .isEmpty();

            fixture.close();
        }

        @Test
        @DisplayName("contrast: without the reject-all call, the same match fires normally — "
                + "proving the discard above, not mere coincidence")
        void withoutTheRejectAllCallTheSameMatchFiresNormally() {
            SessionFixture fixture = new SessionFixture();
            fixture.write("declare-person", DECLARE_PERSON).write("rule-adult", RULE_ADULT_18);
            assertThat(fixture.buildAll()).as("initial build must be clean").isEmpty();

            KieSession session = fixture.newSession();
            List<String> fired = new ArrayList<>();
            session.setGlobal("fired", fired);

            session.insert(person(fixture.factType("Person"), "Ann", 30));

            session.fireAllRules();

            assertThat(fired).containsExactly("adult:Ann");

            fixture.close();
        }
    }

    @Nested
    @DisplayName("rebuilding a resource that declares a type destroys its facts")
    class DeclaredTypeRegeneration {

        @Test
        @DisplayName("C-6: an identical rewrite is destructive, and getFactClass() conceals it")
        void identicalRewriteIsDestructive() {
            Populated state = populated();
            try (SessionFixture fixture = state.fixture()) {
                fixture.write("declare-person", DECLARE_PERSON);   // byte-identical
                assertThat(fixture.incrementalBuild("declare-person").getAddedMessages()).isEmpty();
                fixture.promote();

                assertThat(fixture.factType("Person").getFactClass())
                        .as("the API reports no change at all, which is precisely the trap: a "
                                + "consistency check built on FactType would pass here")
                        .isSameAs(state.personClass());

                assertThat(stillMatches(fixture.session(), state.fired()))
                        .as("C-6: the facts are nonetheless no longer matched, so D-13 must "
                                + "keep declare resources from being rewritten at all")
                        .isFalse();
            }
        }

        @Test
        @DisplayName("C-3: changing a declaration leaves facts present, unmatched and un-erroring")
        void changingADeclarationSilentlyOrphansFacts() {
            Populated state = populated();
            try (SessionFixture fixture = state.fixture()) {
                fixture.write("declare-person", DECLARE_PERSON.replace(
                        "    age  : int\n", "    age  : int\n    email : String\n"));
                assertThat(fixture.incrementalBuild("declare-person").getAddedMessages()).isEmpty();
                fixture.promote();

                KieSession session = fixture.session();
                Class<?> regenerated = fixture.factType("Person").getFactClass();
                assertThat(regenerated.isInstance(state.ann()))
                        .as("the pre-existing fact is not an instance of the new type")
                        .isFalse();
                assertThat(session.getFactCount())
                        .as("yet the session still counts it — nothing was cleaned up")
                        .isEqualTo(2);
                assertThat(stillMatches(session, state.fired()))
                        .as("C-3: and no rule matches it, with no error raised. This is why "
                                + "D-5 retracts rather than leaving the session as the engine "
                                + "left it")
                        .isFalse();
            }
        }

        /**
         * Fires and reports whether the pre-existing Person facts were matched.
         *
         * <p>Tolerant of how the engine fails, because both forms have been observed: zero
         * activations, and a {@code ClassCastException} naming the same class twice. What the
         * design depends on is only that the facts stop being matched.
         */
        private boolean stillMatches(KieSession session, List<String> fired) {
            fired.clear();
            try {
                session.fireAllRules();
            } catch (RuntimeException e) {
                return false;
            }
            return !fired.isEmpty();
        }
    }
}
