package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.drools.mvel.ConstraintEvaluationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.rule.ConsequenceException;

/**
 * Pins {@code C-25}: <b>the author's own rule code runs during a promotion and during a
 * bound-zero fire, not only during {@code fireAllRules()} - and when it throws there, it throws
 * out of the engine call this shell made for an entirely different reason.</b>
 *
 * <p>Asserts Drools' behaviour, not this project's - {@link ImportContractTest}'s,
 * {@link GlobalContractTest}'s and {@link QueryResourceRemovalContractTest}'s own discipline.
 * What the shell does about it is proven separately, at the {@code Shell} level, by
 * {@code ShellTest.RuntimeEvaluationFailures}. This file exists to pin what the engine does
 * when nothing catches it, so that a Drools upgrade which changes any of it is noticed rather
 * than silently relied on.
 *
 * <p><b>Seven measurements in two groups, and the first two are the whole of the post-M13
 * review's {@code X1} and {@code X2}.</b> A promotion evaluates every live fact against whatever the candidate
 * added, so a constraint that throws throws out of {@code KieContainer.updateToVersion} - and
 * the resource stays promoted regardless, which is how a snippet this shell reported as
 * rejected stayed live. A bound-zero fire - the shell's own propagation flush, made before
 * every install - throws for the same rule, which is how a {@code finally} that removes a
 * transient resource was defeated by the very call it makes to remove it.
 *
 * <p>The other two are the shapes {@code AgendaInspector} has to recognize. Not every fire-time
 * failure is a {@link ConsequenceException} or a {@link ConstraintEvaluationException}: an
 * {@code eval()} that throws surfaces as a plain {@link RuntimeException} naming a generated
 * invoker class, and a function that recurses without a base case surfaces as a
 * {@link StackOverflowError}, which is not an {@code Exception} at all.
 */
class RuntimeEvaluationFailureContractTest {

    private static final String DECLARE_PERSON = "package shell;\ndeclare Person\n  age : int\nend\n";
    /** Fine for every argument but {@code 1}, which divides by zero. */
    private static final String THROWING_FUNCTION =
            "package shell;\nfunction int boom(int n) { return 1 / (n - 1); }\n";
    private static final String RECURSIVE_FUNCTION =
            "package shell;\nfunction int deep(int n) { return deep(n + 1); }\n";
    private static final String CONSTRAINT_RULE =
            "package shell;\nrule \"constraint\" when Person(boom(age) > 0) then end\n";
    private static final String EVAL_RULE =
            "package shell;\nrule \"evalrule\" when $p : Person() eval(1 / ($p.getAge() - 1) > 0) then end\n";
    private static final String THROWING_CONSEQUENCE =
            "package shell;\nrule \"cons\" when Person() then throw new IllegalStateException(\"boom\");\nend\n";
    private static final String RECURSIVE_CONSEQUENCE =
            "package shell;\nrule \"deep\" when Person() then System.out.println(deep(1));\nend\n";

    @Nested
    @DisplayName("a constraint that throws while it is evaluated")
    class AConstraintThatThrows {

        @Test
        @DisplayName("throws out of the promotion itself - phase two runs the author's own code")
        void throwsOutOfThePromotion() {
            try (SessionFixture fixture = sessionWithAMatchingFact()) {
                fixture.write("rule", CONSTRAINT_RULE);

                assertThatThrownBy(() -> SessionFixture.capturingConsoleReturning(fixture::rebuildAndPromote))
                        .isInstanceOf(ConstraintEvaluationException.class)
                        .hasMessageContaining("boom(age) > 0");
            }
        }

        @Test
        @DisplayName("and the resource is promoted anyway: the rule is live after the throw")
        void isPromotedAnyway() {
            try (SessionFixture fixture = sessionWithAMatchingFact()) {
                fixture.write("rule", CONSTRAINT_RULE);
                try {
                    SessionFixture.capturingConsoleReturning(fixture::rebuildAndPromote);
                } catch (RuntimeException expected) {
                    // measured above
                }

                assertThat(fixture.hasRule("constraint"))
                        .as("nothing about the throw un-promotes what was promoted - a caller "
                                + "that treats it as \"the install did not happen\" is wrong")
                        .isTrue();
            }
        }

        @Test
        @DisplayName("throws out of a bound-zero fire too - the shell's own propagation flush, "
                + "made before every install and every removal, for a fact the rule has not "
                + "yet been evaluated against")
        void throwsOutOfABoundZeroFire() {
            try (SessionFixture fixture = sessionWithNoFacts()) {
                fixture.write("rule", CONSTRAINT_RULE);
                SessionFixture.capturingConsoleReturning(fixture::rebuildAndPromote);
                insertPerson(fixture, 1);

                assertThatThrownBy(() -> fixture.session().fireAllRules(0))
                        .as("a bound of zero fires nothing, but it does propagate - and "
                                + "propagating means evaluating the author's own constraint")
                        .isInstanceOf(ConstraintEvaluationException.class);
            }
        }

        @Test
        @DisplayName("but removing the rule's resource is clean once nothing fires first")
        void removalItselfIsClean() {
            try (SessionFixture fixture = sessionWithAMatchingFact()) {
                fixture.write("rule", CONSTRAINT_RULE);
                try {
                    SessionFixture.capturingConsoleReturning(fixture::rebuildAndPromote);
                } catch (RuntimeException expected) {
                    // measured above
                }

                fixture.delete("rule");

                assertThatCode(() -> SessionFixture.capturingConsoleReturning(fixture::rebuildAndPromote))
                        .as("the removal is not what the engine objects to - only the "
                                + "propagation the shell forces before it")
                        .doesNotThrowAnyException();
            }
        }
    }

    @Nested
    @DisplayName("what a fire-time failure actually is")
    class FireTimeShapes {

        @Test
        @DisplayName("an ordinary consequence exception is wrapped in ConsequenceException - the control")
        void aConsequenceExceptionIsWrapped() {
            try (SessionFixture fixture = sessionWithAMatchingFact()) {
                install(fixture, THROWING_CONSEQUENCE);

                assertThatThrownBy(() -> fixture.session().fireAllRules())
                        .isInstanceOf(ConsequenceException.class);
            }
        }

        @Test
        @DisplayName("an eval() that throws is a plain RuntimeException - neither of the two "
                + "shapes AgendaInspector used to name, and its message opens with a generated "
                + "invoker class, the real cause riding underneath")
        void anEvalIsAPlainRuntimeException() {
            try (SessionFixture fixture = sessionWithAMatchingFact()) {
                install(fixture, EVAL_RULE);

                assertThatThrownBy(() -> fixture.session().fireAllRules())
                        .isExactlyInstanceOf(RuntimeException.class)
                        .hasMessageContaining("Invoker@")
                        .hasCauseInstanceOf(ArithmeticException.class)
                        .cause().hasMessage("/ by zero");
            }
        }

        @Test
        @DisplayName("a function that recurses without a base case is a StackOverflowError - "
                + "not an Exception at all, so no catch of RuntimeException sees it")
        void aRunawayFunctionIsAnError() {
            try (SessionFixture fixture = sessionWithAMatchingFact()) {
                fixture.write("deepfn", RECURSIVE_FUNCTION);
                install(fixture, RECURSIVE_CONSEQUENCE);

                assertThatThrownBy(() -> SessionFixture.capturingConsole(() -> fixture.session().fireAllRules()))
                        .isInstanceOf(StackOverflowError.class);
            }
        }
    }

    /** One live {@code Person(age = 1)}, already propagated, and {@code boom} available to call. */
    private static SessionFixture sessionWithAMatchingFact() {
        SessionFixture fixture = sessionWithNoFacts();
        insertPerson(fixture, 1);
        fixture.session().fireAllRules(0);
        return fixture;
    }

    /** The declared type and {@code boom}, one live session, nothing inserted yet. */
    private static SessionFixture sessionWithNoFacts() {
        SessionFixture fixture = new SessionFixture();
        fixture.write("declare", DECLARE_PERSON).write("function", THROWING_FUNCTION);
        SessionFixture.capturingConsoleReturning(fixture::buildAll);
        fixture.newSession();
        return fixture;
    }

    private static void insertPerson(SessionFixture fixture, int age) {
        try {
            FactType person = fixture.factType("Person");
            Object fact = person.newInstance();
            person.set(fact, "age", age);
            fixture.session().insert(fact);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void install(SessionFixture fixture, String drl) {
        fixture.write("rule", drl);
        SessionFixture.capturingConsoleReturning(fixture::rebuildAndPromote);
    }
}
