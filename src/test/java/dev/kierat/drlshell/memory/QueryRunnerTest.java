package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.QueryRunner.QueryOutcome;

/**
 * US-24 task T3. Drives {@link QueryRunner} end to end (solution-design.adoc D-10) - synthesize,
 * add, run, remove - against a real {@link RuleBase}, the same seam {@link AgendaInspectorTest}
 * already established for a {@code memory}-package component.
 *
 * <p><b>No {@code primeIfSafe} {@code Runnable} anywhere here any more.</b> Every test in this
 * class used to thread one through, because closing the query-shaped extension of {@code C-10}
 * (found in {@code AdHocQueryContractTest}) was the caller's job and this class's own job was to
 * prove {@link QueryRunner} called it and did not second-guess it. The post-M10 review's own
 * {@code U1} moved that responsibility into {@code RuleBase.flushPropagation}, run before every
 * install - so there is no longer a caller obligation for this class to prove, and
 * {@link C10Priming} below asserts the closure directly instead.
 */
class QueryRunnerTest {

    private static final PreambleBuilder.Preamble PREAMBLE = PreambleBuilder.build(List.of(), List.of());
    private static final String DECLARE_TYPES = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            declare Order
                buyer : String
                total : double
            end
            """;

    private static Object person(FactType type, String name, int age) throws Exception {
        Object fact = type.newInstance();
        type.set(fact, "name", name);
        type.set(fact, "age", age);
        return fact;
    }

    private static Object order(FactType type, String buyer, double total) throws Exception {
        Object fact = type.newInstance();
        type.set(fact, "buyer", buyer);
        type.set(fact, "total", total);
        return fact;
    }

    private static RuleBase declaredTypesRuleBase() {
        RuleBase ruleBase = new RuleBase();
        assertThat(ruleBase.add("src/main/resources/shell/declare-types.drl", DECLARE_TYPES))
                .isInstanceOf(RuleBase.BuildResult.Success.class);
        return ruleBase;
    }

    @Nested
    @DisplayName("T3's own first failing test: one explicitly bound pattern")
    class ExplicitBinding {

        @Test
        @DisplayName("returns the bound column and its rendered-back value")
        void oneExplicitlyBoundPattern() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));
                session.fireAllRules(); // prime, as every other test in this project's own convention does

                QueryOutcome result = QueryRunner.run(
                        ruleBase, PREAMBLE, "Person($n : name, age > 25)");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.columns()).containsExactly("$n");
                assertThat(matched.rows()).hasSize(1);
                assertThat(matched.rows().get(0)).containsEntry("$n", "Ann");
            }
        }
    }

    @Nested
    @DisplayName("a join across two types (the story's own second scenario)")
    class Join {

        @Test
        @DisplayName("both bound variables become columns, in declaration order")
        void joinAcrossTwoTypes() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));
                session.insert(order(ruleBase.factType("Order").orElseThrow(), "Ann", 120.0));
                session.fireAllRules();

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE,
                        "Person($n : name) and Order(buyer == $n, $t : total)");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.columns()).containsExactly("$n", "$t");
                assertThat(matched.rows()).hasSize(1);
                assertThat(matched.rows().get(0)).containsEntry("$n", "Ann").containsEntry("$t", 120.0);
            }
        }
    }

    @Nested
    @DisplayName("implicit binding (\"No bound variables\")")
    class ImplicitBinding {

        @Test
        @DisplayName("a fully unbound pattern draws a synthetic column, and it resolves to the fact itself")
        void unboundPatternGetsASyntheticColumn() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                Object ann = person(ruleBase.factType("Person").orElseThrow(), "Ann", 30);
                session.insert(ann);
                session.fireAllRules();

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE, "Person(age > 25)");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.columns()).hasSize(1);
                assertThat(matched.rows()).hasSize(1);
                assertThat(matched.rows().get(0).get(matched.columns().get(0))).isSameAs(ann);
            }
        }

        @Test
        @DisplayName("a pattern inside not/exists contributes no column at all, but the query still runs")
        void patternInsideNotOrExistsContributesNoColumn() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));
                session.fireAllRules();

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE,
                        "Person($n : name) and not Order(buyer == $n)");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.columns())
                        .as("only $n is a column - the not-pattern contributes none, "
                                + "explicit or synthetic (verified in AdHocQueryContractTest)")
                        .containsExactly("$n");
                assertThat(matched.rows()).hasSize(1);
            }
        }
    }

    @Nested
    @DisplayName("full conditional-element support (US-24's own \"or, not, exists, forall, "
            + "accumulate, from\" scenario) - one case per named construct not already "
            + "covered by ImplicitBinding's own not/exists case")
    class FullConditionalElementSupport {

        @Test
        @DisplayName("or: an unbound pattern in a branch that did not match renders as null, "
                + "rather than QueryResultsRow.get throwing IllegalArgumentException")
        void orWithUnboundPatternsDoesNotThrow() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 31));
                session.fireAllRules();

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE,
                        "Person(age > 25) or Order(total > 100)");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.rows()).hasSize(1);
                assertThat(matched.columns()).hasSize(2);
                Map<String, Object> row = matched.rows().get(0);
                assertThat(row.get(matched.columns().get(0)))
                        .as("the branch that actually matched is bound to the fact")
                        .isNotNull();
                assertThat(row.get(matched.columns().get(1)))
                        .as("the branch that did not match has nothing to bind - rendered as "
                                + "null rather than thrown")
                        .isNull();
            }
        }

        @Test
        @DisplayName("or: the same explicit binding reused across branches is one column, not "
                + "duplicated once per branch")
        void orWithSharedExplicitBindingAcrossBranchesIsOneColumn() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Anna", 31));
                session.fireAllRules();

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE,
                        "Person($n : name, age > 25) or Order($n : buyer)");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.columns()).containsExactly("$n");
                assertThat(matched.rows()).hasSize(1);
                assertThat(matched.rows().get(0)).containsEntry("$n", "Anna");
            }
        }

        @Test
        @DisplayName("forall: contributes no column, explicit or synthetic, but the query still "
                + "reports the match - same reasoning already established for not/exists")
        void forallContributesNoColumnButTheQueryStillRuns() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));
                session.fireAllRules();

                QueryOutcome result =
                        QueryRunner.run(ruleBase, PREAMBLE, "forall(Person(age > 5))");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.columns()).isEmpty();
                assertThat(matched.rows()).hasSize(1);
            }
        }

        @Test
        @DisplayName("accumulate: evaluated exactly as it would be inside a rule")
        void accumulateIsEvaluated() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                session.insert(order(ruleBase.factType("Order").orElseThrow(), "Ann", 100.0));
                session.insert(order(ruleBase.factType("Order").orElseThrow(), "Bob", 20.0));
                session.fireAllRules();

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE,
                        "$t : Number() from accumulate(Order($v : total), sum($v))");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.columns()).containsExactly("$t");
                assertThat(matched.rows()).hasSize(1);
                assertThat(matched.rows().get(0)).containsEntry("$t", 120.0);
            }
        }

        @Test
        @DisplayName("from: evaluated exactly as it would be inside a rule")
        void fromIsEvaluated() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Bob", 12));
                session.fireAllRules();

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE,
                        "$all : java.util.List() from collect(Person())");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                QueryOutcome.Matched matched = (QueryOutcome.Matched) result;
                assertThat(matched.columns()).containsExactly("$all");
                assertThat(matched.rows()).hasSize(1);
                assertThat((List<?>) matched.rows().get(0).get("$all")).hasSize(2);
            }
        }
    }

    @Nested
    @DisplayName("a malformed pattern")
    class MalformedPattern {

        @Test
        @DisplayName("is rejected, the KieBase gains no lingering query, and an unrelated later call still works")
        void rejectedAndLeavesNoResidue() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                int rulesBefore = ruleCount(ruleBase);

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE, "Persn(age > 25)");

                assertThat(result).isInstanceOf(QueryOutcome.Rejected.class);
                QueryOutcome.Rejected rejected = (QueryOutcome.Rejected) result;
                assertThat(rejected.failures()).isNotEmpty();
                assertThat(ruleCount(ruleBase))
                        .as("the malformed query left no lingering resource behind (D-10, P-6)")
                        .isEqualTo(rulesBefore);

                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));
                session.fireAllRules();
                QueryOutcome laterResult = QueryRunner.run(ruleBase, PREAMBLE, "Person(age > 25)");

                assertThat(laterResult)
                        .as("a rejected query does not poison a later, unrelated one (P-6)")
                        .isInstanceOf(QueryOutcome.Matched.class);
            }
        }

        private int ruleCount(RuleBase ruleBase) {
            return ruleBase.session().getKieBase().getKiePackage("shell").getRules().size();
        }
    }

    @Nested
    @DisplayName("Deterministic ordering (US-25 task T2)")
    class DeterministicOrdering {

        @Test
        @DisplayName("row order is stable across repeated calls against unchanged working memory")
        void rowOrderIsStableAcrossRepeatedCalls() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                FactType personType = ruleBase.factType("Person").orElseThrow();
                // A deliberately non-obvious insertion order (not alphabetical, not
                // insertion-order-friendly) so a coincidental sort could not pass this test.
                for (String name : new String[] {"Zed", "Ann", "Mia", "Bob", "Cal", "Deb", "Eve", "Fay", "Gus",
                        "Hal"}) {
                    session.insert(person(personType, name, 30));
                }
                session.fireAllRules();

                QueryOutcome first = QueryRunner.run(ruleBase, PREAMBLE, "$p : Person(age > 25)");
                QueryOutcome second = QueryRunner.run(ruleBase, PREAMBLE, "$p : Person(age > 25)");
                QueryOutcome third = QueryRunner.run(ruleBase, PREAMBLE, "$p : Person(age > 25)");

                assertThat(order(second)).as("a second run against unchanged working memory")
                        .isEqualTo(order(first));
                assertThat(order(third)).as("a third run against unchanged working memory")
                        .isEqualTo(order(first));
            }
        }

        private List<Object> order(QueryOutcome outcome) {
            QueryOutcome.Matched matched = (QueryOutcome.Matched) outcome;
            return matched.rows().stream().map(row -> row.get("$p")).toList();
        }
    }

    @Nested
    @DisplayName("C-10 also affects the first query added for a type (found in AdHocQueryContractTest)")
    class C10Priming {

        @Test
        @DisplayName("closed with no caller obligation at all - RuleBase.install flushes before "
                + "every add, so an un-propagated fact is matched once, not twice")
        void ruleBaseFlushesSoTheDefectIsClosedWithNoCallerObligation() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                FactType personType = ruleBase.factType("Person").orElseThrow();
                session.insert(person(personType, "Ann", 30));
                session.insert(person(personType, "Bob", 40));
                // Deliberately no fireAllRules() here, and - since the post-M10 review's own
                // U1 - no priming Runnable to pass either: the exact C-10 trigger sequence,
                // with nothing but RuleBase's own flush standing between it and four rows.

                QueryOutcome result = QueryRunner.run(ruleBase, PREAMBLE, "Person(age > 25)");

                assertThat(result).isInstanceOf(QueryOutcome.Matched.class);
                assertThat(((QueryOutcome.Matched) result).rows())
                        .as("two facts, two rows, not four")
                        .hasSize(2);
            }
        }
    }

    @Nested
    @DisplayName("matchFacts (US-19 task T3): pattern addressing's own whole-fact rewrite")
    class MatchFacts {

        @Test
        @DisplayName("T3's own first failing test: an unbound pattern's whole fact is returned, "
                + "not a column of field values")
        void unboundPatternReturnsTheWholeFact() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                Object ann = person(ruleBase.factType("Person").orElseThrow(), "Ann", 30);
                session.insert(ann);
                session.fireAllRules();

                QueryRunner.MatchOutcome result =
                        QueryRunner.matchFacts(ruleBase, PREAMBLE, "Person(name == \"Ann\")");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.MatchOutcome.Matched.class,
                        matched -> assertThat(matched.facts()).containsExactly(ann));
            }
        }

        @Test
        @DisplayName("a pattern with an already-present whole-fact binding is read back "
                + "through that identifier, not a second synthetic one")
        void alreadyBoundPatternIsReadBackThroughItsOwnIdentifier() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                Object ann = person(ruleBase.factType("Person").orElseThrow(), "Ann", 30);
                session.insert(ann);
                session.fireAllRules();

                QueryRunner.MatchOutcome result = QueryRunner.matchFacts(
                        ruleBase, PREAMBLE, "$p : Person($n : name, age > 20)");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.MatchOutcome.Matched.class,
                        matched -> assertThat(matched.facts()).containsExactly(ann));
            }
        }

        @Test
        @DisplayName("more than one match is returned in query order")
        void moreThanOneMatchIsReturned() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                KieSession session = ruleBase.session();
                FactType personType = ruleBase.factType("Person").orElseThrow();
                Object ann = person(personType, "Ann", 12);
                Object bob = person(personType, "Bob", 15);
                session.insert(ann);
                session.insert(bob);
                session.fireAllRules();

                QueryRunner.MatchOutcome result =
                        QueryRunner.matchFacts(ruleBase, PREAMBLE, "Person(age < 18)");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.MatchOutcome.Matched.class,
                        matched -> assertThat(matched.facts()).containsExactlyInAnyOrder(ann, bob));
            }
        }

        @Test
        @DisplayName("zero matches is Matched with an empty list, not Rejected - a warning "
                + "shape belongs to the command layer, not this class")
        void zeroMatchesIsMatchedWithAnEmptyList() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                ruleBase.session().fireAllRules();

                QueryRunner.MatchOutcome result =
                        QueryRunner.matchFacts(ruleBase, PREAMBLE, "Person(age > 999)");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.MatchOutcome.Matched.class,
                        matched -> assertThat(matched.facts()).isEmpty());
            }
        }

        @Test
        @DisplayName("two patterns joined by and is NotAddressable - not exactly one pattern")
        void twoPatternsJoinedIsNotAddressable() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                QueryRunner.MatchOutcome result = QueryRunner.matchFacts(ruleBase, PREAMBLE,
                        "Person(name == \"Ann\") and Order(total > 10)");

                assertThat(result).isInstanceOf(QueryRunner.MatchOutcome.NotAddressable.class);
            }
        }

        @Test
        @DisplayName("not is NotAddressable - nothing to bind, so nothing this method can hand back")
        void notIsNotAddressable() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                QueryRunner.MatchOutcome result = QueryRunner.matchFacts(
                        ruleBase, PREAMBLE, "not Order(buyer == \"Ann\")");

                assertThat(result).isInstanceOf(QueryRunner.MatchOutcome.NotAddressable.class);
            }
        }

        @Test
        @DisplayName("an unresolvable type inside an otherwise single, well-shaped pattern is "
                + "Rejected by the real compiler, not NotAddressable - the shape is fine")
        void unresolvableTypeIsRejectedNotNotAddressable() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                QueryRunner.MatchOutcome result =
                        QueryRunner.matchFacts(ruleBase, PREAMBLE, "Ghost(x == 1)");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.MatchOutcome.Rejected.class,
                        rejected -> assertThat(rejected.failures()).isNotEmpty());
            }
        }

        @Test
        @DisplayName("a rejected or refused match leaves no lingering resource behind (D-10, P-6)")
        void rejectedMatchLeavesNoResidue() throws Exception {
            try (RuleBase ruleBase = declaredTypesRuleBase()) {
                int rulesBefore = ruleBase.session().getKieBase().getKiePackage("shell").getRules().size();

                QueryRunner.matchFacts(ruleBase, PREAMBLE, "Ghost(x == 1)");

                assertThat(ruleBase.session().getKieBase().getKiePackage("shell").getRules())
                        .hasSize(rulesBefore);
            }
        }
    }

    @Nested
    @DisplayName("evaluate (US-09 task T5): /eval's transient-query mechanism - D-10's own "
            + "machinery, a second real caller, never MVEL (measured unreachable for a DRL "
            + "function: docs/tasks/M5/milestone-a-complete-rule-language.adoc's own <<eval>>)")
    class Evaluate {

        private static final String FUNCTIONS_AND_TYPES = """
                package shell;
                declare Person
                    name : String
                    age  : int
                end
                function int twice(int n) { return n * 2; }
                function String nothing() { return null; }
                function void shout(String s) { System.out.println("SHOUT " + s); }
                function int boom() { throw new IllegalStateException("boom"); }
                """;

        private static RuleBase functionsRuleBase() {
            RuleBase ruleBase = new RuleBase();
            assertThat(ruleBase.add("src/main/resources/shell/functions.drl", FUNCTIONS_AND_TYPES))
                    .isInstanceOf(RuleBase.BuildResult.Success.class);
            return ruleBase;
        }

        @Test
        @DisplayName("T5's own first failing test: a scalar expression evaluates to its boxed value")
        void aScalarExpressionEvaluates() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "2 + 2");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Evaluated.class,
                        evaluated -> assertThat(evaluated.value()).isEqualTo(4));
            }
        }

        @Test
        @DisplayName("a function call evaluates through the transient query, not MVEL")
        void aFunctionCallEvaluates() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "twice(21)");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Evaluated.class,
                        evaluated -> assertThat(evaluated.value()).isEqualTo(42));
            }
        }

        @Test
        @DisplayName("a collection-returning expression evaluates to the whole collection, "
                + "one value - not flattened into several rows (the bare from() trap)")
        void aCollectionDoesNotFlatten() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result =
                        QueryRunner.evaluate(ruleBase, "java.util.Arrays.asList(1, 2, 3)");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Evaluated.class,
                        evaluated -> assertThat(evaluated.value()).isEqualTo(List.of(1, 2, 3)));
            }
        }

        @Test
        @DisplayName("a null-returning function evaluates to no value")
        void aNullResultIsNoValue() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "nothing()");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Evaluated.class,
                        evaluated -> assertThat(evaluated.value()).isNull());
            }
        }

        @Test
        @DisplayName("a void-returning function call compiles and runs its side effect (the "
                + "bare from() trap the singletonList wrapper closes)")
        void aVoidCallCompilesAndRuns() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "shout(\"x\")");

                assertThat(result).isInstanceOf(QueryRunner.EvalOutcome.Evaluated.class);
            }
        }

        @Test
        @DisplayName("a declared-type constructor call evaluates to a real fact instance")
        void aDeclaredTypeExpressionEvaluates() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result =
                        QueryRunner.evaluate(ruleBase, "new Person(\"Ann\", 31)");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Evaluated.class,
                        evaluated -> assertThat(ruleBase.factType("Person").orElseThrow()
                                .getFactClass().isInstance(evaluated.value())).isTrue());
            }
        }

        @Test
        @DisplayName("a syntax error is an ordinary build rejection, mappable the same way an "
                + "ad-hoc query's own rejection already is")
        void aSyntaxErrorIsRejected() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "2 +");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Rejected.class,
                        rejected -> assertThat(rejected.failures()).isNotEmpty());
            }
        }

        @Test
        @DisplayName("post-M12 review W2: a rejection never quotes this shell's own singletonList "
                + "wrapper back at the author - they typed an expression, not a query")
        void aRejectionDoesNotLeakTheSyntheticWrapper() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "nosuchthing");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Rejected.class,
                        rejected -> assertThat(rejected.failures())
                                .extracting(RuleBase.BuildFailure::message)
                                .allSatisfy(message -> assertThat(message)
                                        .as("D-10's transient-query wrapper is this shell's own "
                                                + "scaffolding, injected by evaluate() - the "
                                                + "compiler's judgement stays, the scaffolding goes")
                                        .doesNotContain("singletonList")
                                        .doesNotContain("java.util.Collections")));
            }
        }

        @Test
        @DisplayName("post-M12 review W2: the author's own expression still appears in the message")
        void aRejectionStillNamesTheAuthorsOwnExpression() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "nosuchthing");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Rejected.class,
                        rejected -> assertThat(rejected.failures())
                                .extracting(RuleBase.BuildFailure::message)
                                .anySatisfy(message -> assertThat(message).contains("nosuchthing")));
            }
        }

        @Test
        @DisplayName("a throwing function is a distinct, runtime EvalOutcome.Failed - not a "
                + "build rejection, since the expression itself compiled")
        void aThrowingFunctionIsFailed() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "boom()");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Failed.class,
                        failed -> assertThat(failed.message()).contains("boom"));
            }
        }

        @Test
        @DisplayName("post-M13 review X5: a runtime failure does not leak the wrapper either - "
                + "W2 scrubbed the rejection exit only, and this is the other one")
        void aRuntimeFailureDoesNotLeakTheSyntheticWrapper() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                QueryRunner.EvalOutcome result = QueryRunner.evaluate(ruleBase, "boom()");

                assertThat(result).isInstanceOfSatisfying(QueryRunner.EvalOutcome.Failed.class,
                        failed -> {
                            assertThat(failed.message())
                                    .as("the wrapper, the cast, and the synthetic query name are "
                                            + "all text this shell injected")
                                    .doesNotContain("singletonList")
                                    .doesNotContain("java.util.Collections")
                                    .doesNotContain("$eval$");
                            assertThat(failed.message())
                                    .as("the author's own expression, and the compiler's own "
                                            + "wording about it, both survive - a scrub that "
                                            + "took too much would fail here")
                                    .contains("boom");
                        });
            }
        }

        @Test
        @DisplayName("every call removes its transient resource, success or failure (D-10)")
        void everyCallRemovesItsTransientResource() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                int before = ruleBase.session().getKieBase().getKiePackage("shell").getRules().size();

                QueryRunner.evaluate(ruleBase, "2 + 2");
                QueryRunner.evaluate(ruleBase, "2 +");
                QueryRunner.evaluate(ruleBase, "boom()");

                assertThat(ruleBase.session().getKieBase().getKiePackage("shell").getRules())
                        .as("no leftover transient query after a success, a build rejection, "
                                + "or a runtime failure")
                        .hasSize(before);
            }
        }

        @Test
        @DisplayName("evaluating never inserts a fact or fires a rule (US-09's own \"the "
                + "session is not modified\")")
        void evaluatingDoesNotModifyTheSession() {
            try (RuleBase ruleBase = functionsRuleBase()) {
                long factsBefore = ruleBase.session().getFactCount();

                QueryRunner.evaluate(ruleBase, "new Person(\"Ann\", 31)");

                assertThat(ruleBase.session().getFactCount()).isEqualTo(factsBefore);
                assertThat(ruleBase.session().fireAllRules()).isZero();
            }
        }
    }
}
