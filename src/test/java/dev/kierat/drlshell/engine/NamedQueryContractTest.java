package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.rule.QueryResults;
import org.kie.api.runtime.rule.Variable;

/**
 * Pins the platform fact `US-10` rests on: `C-10` reaches a *named* query's own installation,
 * not only the ad-hoc synthetic query `QueryRunner` already primes for. A fact inserted but
 * never fired over, then a named query installed with no priming in between, double-counts —
 * in the query's own results, and in a rule added after it that matches the same fact.
 *
 * <p>Asserts Drools' behaviour, not this project's — the regression suite for the next engine
 * upgrade. When one of these fails, the engine has changed and `Shell.submitQuery` needs
 * revisiting; do not adjust the assertion to make it pass.
 */
class NamedQueryContractTest {

    private static final String DECLARE_NUM = "package shell;\ndeclare Num v : int end\n";
    private static final String QUERY_ADULTS =
            "package shell;\nquery \"adults\"() $n : Num() end\n";

    @Nested
    @DisplayName("C-10 reaches a named query's own installation")
    class ReachesNamedQueryInstallation {

        @Test
        @DisplayName("without priming: the query's own results double-count for a fact "
                + "already present but never fired over")
        void withoutPrimingTheQueryItselfDoubleCounts() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_NUM);
                insertNum(ruleBase, 5);

                ruleBase.add(path(2), QUERY_ADULTS);

                QueryResults results = ruleBase.session().getQueryResults("adults");
                assertThat(results.size())
                        .as("C-10's own shape: one fact, reported twice, with no priming")
                        .isEqualTo(2);
            }
        }

        @Test
        @DisplayName("without priming, a RULE added afterward matching the same fact also "
                + "double-fires — the corruption outlives the query's own installation")
        void withoutPrimingALaterRuleAlsoDoubleFires() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_NUM);
                insertNum(ruleBase, 5);

                ruleBase.add(path(2), QUERY_ADULTS);
                ruleBase.add(path(3),
                        "package shell;\nrule \"r\" when $n : Num() then System.out.println(\"FIRED\"); end\n");

                assertThat(ruleBase.session().fireAllRules()).isEqualTo(2);
            }
        }

        @Test
        @DisplayName("WITH priming (one fireAllRules() between the insert and the query's own "
                + "add()) — the fix Shell.submitQuery must apply — both report correctly")
        void withPrimingBothReportCorrectly() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_NUM);
                insertNum(ruleBase, 5);

                ruleBase.session().fireAllRules(); // the fix

                ruleBase.add(path(2), QUERY_ADULTS);
                assertThat(ruleBase.session().getQueryResults("adults").size()).isEqualTo(1);

                ruleBase.add(path(3),
                        "package shell;\nrule \"r\" when $n : Num() then System.out.println(\"FIRED\"); end\n");
                assertThat(ruleBase.session().fireAllRules()).isEqualTo(1);
            }
        }
    }

    @Nested
    @DisplayName("redefining a query")
    class Redefinition {

        @Test
        @DisplayName("a live fact survives redefinition — count unchanged, same instance")
        void aLiveFactSurvivesRedefinition() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_NUM);
                Object fact = insertNum(ruleBase, 5);
                ruleBase.add(path(2), QUERY_ADULTS);
                ruleBase.session().fireAllRules();

                assertThat(ruleBase.replace(path(2), path(3),
                        "package shell;\nquery \"adults\"() $n : Num(v > 100) end\n"))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.session().getFactCount()).isEqualTo(1);
                assertThat(ruleBase.session().getObjects().contains(fact)).isTrue();
                assertThat(ruleBase.session().getQueryResults("adults"))
                        .as("the redefined constraint takes effect immediately")
                        .isEmpty();
            }
        }

        @Test
        @DisplayName("redefining a query does not disturb an unrelated, already-fired rule "
                + "(C-8's full rebuild does not retroactively re-match an untouched rule)")
        void redefinitionDoesNotDisturbAnUnrelatedAlreadyFiredRule() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_NUM);
                ruleBase.add(path(2), QUERY_ADULTS);
                ruleBase.add(path(3),
                        "package shell;\nrule \"r\" when $n : Num() then System.out.println(\"FIRED\"); end\n");
                insertNum(ruleBase, 5);
                assertThat(ruleBase.session().fireAllRules())
                        .as("fired once, over the one fact present")
                        .isEqualTo(1);

                assertThat(ruleBase.replace(path(2), path(4),
                        "package shell;\nquery \"adults\"() $n : Num(v > 0) end\n"))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.session().fireAllRules())
                        .as("the already-fired rule must not re-activate merely because an "
                                + "unrelated query resource was redefined")
                        .isZero();
            }
        }
    }

    @Nested
    @DisplayName("US-23: invoking a named query directly through getQueryResults")
    class RunningANamedQuery {

        private static final String DECLARE_PERSON =
                "package shell;\ndeclare Person name : String age : int end\n";
        private static final String QUERY_BETWEEN =
                "package shell;\nquery \"between\"(int lo, String label) "
                        + "$p : Person(age == lo, name == label) end\n";
        private static final String QUERY_ADULTS =
                "package shell;\nquery \"adults\"(int minAge) $p : Person(age >= minAge) end\n";

        @Test
        @DisplayName("a hole argument (Variable.v) is a genuine per-row output, not null and "
                + "not the literal Variable.v")
        void aHoleArgumentIsAGenuinePerRowOutput() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PERSON);
                Object bob = insertPerson(ruleBase, "Bob", 40);
                ruleBase.session().fireAllRules();

                ruleBase.add(path(2), QUERY_BETWEEN);
                QueryResults results = ruleBase.session().getQueryResults("between", Variable.v, "Bob");

                assertThat(results.size()).isEqualTo(1);
                assertThat(results.iterator().next().get("lo"))
                        .as("the hole resolves to the fact's own matched value")
                        .isEqualTo(40);
                assertThat(results.iterator().next().get("$p")).isEqualTo(bob);
            }
        }

        @Test
        @DisplayName("a bound (non-hole) parameter is still readable — noise, not absent")
        void aBoundParameterIsStillReadable() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PERSON);
                insertPerson(ruleBase, "Bob", 40);
                ruleBase.session().fireAllRules();

                ruleBase.add(path(2), QUERY_BETWEEN);
                QueryResults results = ruleBase.session().getQueryResults("between", 40, "Bob");

                assertThat(results.size()).isEqualTo(1);
                assertThat(results.iterator().next().get("lo"))
                        .as("readable even though US-23's own column selection excludes it")
                        .isEqualTo(40);
            }
        }

        @Test
        @DisplayName("too few arguments: an attributable RuntimeException naming expected and actual counts")
        void tooFewArgumentsIsAttributable() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PERSON);
                ruleBase.add(path(2), QUERY_ADULTS);

                assertThatThrownBy(() -> ruleBase.session().getQueryResults("adults"))
                        .isInstanceOf(RuntimeException.class)
                        .hasMessageContaining("wrong number of arguments")
                        .hasMessageContaining("Expected 1, actual 0");
            }
        }

        @Test
        @DisplayName("a wrong-typed argument, with a fact live so the constraint is actually "
                + "evaluated, throws ConstraintEvaluationException — not caught as an arity error")
        void aWrongTypedArgumentThrowsOnlyWhenAFactIsLiveToEvaluateAgainst() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PERSON);
                ruleBase.add(path(2), QUERY_ADULTS);
                insertPerson(ruleBase, "Bob", 40);
                ruleBase.session().fireAllRules();

                assertThatThrownBy(() -> ruleBase.session().getQueryResults("adults", "eighteen"))
                        .isInstanceOf(org.drools.mvel.ConstraintEvaluationException.class)
                        .hasMessageContaining("age >= minAge");
            }
        }

        @Test
        @DisplayName("the same wrong-typed argument throws nothing at all with no fact live — "
                + "the constraint is never evaluated, so this must not be mistaken for a fix")
        void aWrongTypedArgumentIsSilentWithNoFactLiveToEvaluateAgainst() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PERSON);
                ruleBase.add(path(2), QUERY_ADULTS);

                QueryResults results = ruleBase.session().getQueryResults("adults", "eighteen");
                assertThat(results.size()).isZero();
            }
        }

        private Object insertPerson(RuleBase ruleBase, String name, int age) {
            try {
                FactType type = ruleBase.factType("Person").orElseThrow();
                Object fact = type.newInstance();
                type.set(fact, "name", name);
                type.set(fact, "age", age);
                ruleBase.session().insert(fact);
                return fact;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static Object insertNum(RuleBase ruleBase, int v) {
        try {
            FactType type = ruleBase.factType("Num").orElseThrow();
            Object fact = type.newInstance();
            type.set(fact, "v", v);
            ruleBase.session().insert(fact);
            return fact;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String path(int id) {
        return "src/main/resources/shell/snippet-" + id + ".drl";
    }
}
