package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.fixtures.CompiledClasses;
import dev.kierat.drlshell.memory.AgendaInspector.FireResult;
import dev.kierat.drlshell.memory.AgendaInspector.RuleFiring;

/**
 * Pins the two {@code kie-api} behaviors {@link AgendaInspector} is built on -
 * {@code fireAllRules(int)}'s returned count, and the {@link
 * org.kie.api.runtime.rule.ConsequenceException} a thrown consequence surfaces as (see {@link
 * AgendaInspector}'s own class Javadoc for the spike that found both) - through the component
 * itself, rather than as a second, separate characterization.
 *
 * <p>Drives {@link RuleBase} directly rather than the {@code engine} package's own package-private
 * {@code SessionFixture} rig - {@code AgendaInspector} lives in {@code memory}
 * (solution-design.adoc's own architecture diagram), so its test cannot reach into a
 * package-private test double of a sibling package. {@link RuleBase} is {@code public} exactly so a
 * caller in a different package can drive a real, incrementally-built rule base - the same seam
 * {@code Shell} itself uses.
 */
class AgendaInspectorTest {

    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;

    private static Object person(FactType type, String name, int age) throws Exception {
        Object fact = type.newInstance();
        type.set(fact, "name", name);
        type.set(fact, "age", age);
        return fact;
    }

    private static void addClean(RuleBase ruleBase, String path, String content) {
        assertThat(ruleBase.add(path, content))
                .as("test setup: %s must build cleanly", path)
                .isInstanceOf(RuleBase.BuildResult.Success.class);
    }

    @Nested
    @DisplayName("two eligible rules of different salience")
    class FiringOrder {

        @Test
        @DisplayName("byRule is in firing order, not insertion or definition order")
        void byRuleIsInFiringOrder() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                addClean(ruleBase, "src/main/resources/shell/rule-low.drl", rule("low", 5));
                addClean(ruleBase, "src/main/resources/shell/rule-high.drl", rule("high", 10));

                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));

                FireResult result = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);

                assertThat(result).isInstanceOf(FireResult.Completed.class);
                FireResult.Completed completed = (FireResult.Completed) result;
                assertThat(completed.total()).isEqualTo(2);
                assertThat(completed.byRule())
                        .as("\"high\" (salience 10) fired before \"low\" (salience 5), even "
                                + "though \"low\" was written to the file system first")
                        .containsExactly(new RuleFiring("high", 1), new RuleFiring("low", 1));
                assertThat(completed.limitReached()).isFalse();
            }
        }

        private String rule(String name, int salience) {
            return """
                    package shell;
                    rule "%s"
                        salience %d
                    when
                        $p : Person(age >= 18)
                    then
                        // no-op consequence: only the firing order matters here
                    end
                    """.formatted(name, salience);
        }
    }

    @Nested
    @DisplayName("nothing to fire")
    class NothingToFire {

        @Test
        @DisplayName("Completed(0, [], false) - distinct from a bounded fire that reaches zero after exhaustion")
        void noEligibleActivations() {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);

                FireResult result = AgendaInspector.fire(ruleBase.session(), AgendaInspector.Bound.UNBOUNDED);

                assertThat(result).isEqualTo(new FireResult.Completed(0, java.util.List.of(), false, ""));
            }
        }
    }

    @Nested
    @DisplayName("bounded firing")
    class BoundedFiring {

        @Test
        @DisplayName("a bound reached mid-fire is reported as such, and a follow-up unbounded "
                + "fire on the same session finds and fires the remainder")
        void limitReachedThenRemainderFiresLater() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                addClean(ruleBase, "src/main/resources/shell/rule-adult.drl", """
                        package shell;
                        rule "adult"
                        when
                            $p : Person(age >= 18)
                        then
                            // no-op
                        end
                        """);

                KieSession session = ruleBase.session();
                FactType type = ruleBase.factType("Person").orElseThrow();
                session.insert(person(type, "Ann", 30));
                session.insert(person(type, "Bob", 40));
                session.insert(person(type, "Cid", 50));

                FireResult first = AgendaInspector.fire(session, AgendaInspector.Bound.of(1));
                assertThat(first).isInstanceOf(FireResult.Completed.class);
                FireResult.Completed firstCompleted = (FireResult.Completed) first;
                assertThat(firstCompleted.total()).isEqualTo(1);
                assertThat(firstCompleted.limitReached())
                        .as("the returned total equalled the requested bound: activations may remain")
                        .isTrue();

                FireResult second = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);
                assertThat(second).isInstanceOf(FireResult.Completed.class);
                FireResult.Completed secondCompleted = (FireResult.Completed) second;
                assertThat(secondCompleted.total())
                        .as("nothing was silently lost: the remaining two activations still fire")
                        .isEqualTo(2);
                assertThat(secondCompleted.limitReached()).isFalse();
            }
        }

        @Test
        @DisplayName("a bound exactly equal to the number of eligible activations still reports "
                + "limitReached - the boolean cannot distinguish this from a genuine remainder "
                + "without a second, speculative fire (milestone review F4); TextRenderer's own "
                + "wording, not this boolean, is what must not overclaim")
        void boundExactlyMatchingEligibleActivationsStillReportsLimitReached() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                addClean(ruleBase, "src/main/resources/shell/rule-adult.drl", """
                        package shell;
                        rule "adult"
                        when
                            $p : Person(age >= 18)
                        then
                            // no-op
                        end
                        """);

                KieSession session = ruleBase.session();
                FactType type = ruleBase.factType("Person").orElseThrow();
                session.insert(person(type, "Ann", 30));
                session.insert(person(type, "Bob", 40));

                FireResult exact = AgendaInspector.fire(session, AgendaInspector.Bound.of(2));
                assertThat(exact).isInstanceOf(FireResult.Completed.class);
                FireResult.Completed exactCompleted = (FireResult.Completed) exact;
                assertThat(exactCompleted.total()).isEqualTo(2);
                assertThat(exactCompleted.limitReached())
                        .as("true even though, as the next fire proves, nothing actually remains")
                        .isTrue();

                FireResult followUp = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);
                assertThat(((FireResult.Completed) followUp).total())
                        .as("proves the agenda was already empty when limitReached was reported true")
                        .isZero();
            }
        }
    }

    @Nested
    @DisplayName("a thrown consequence")
    class ThrownConsequence {

        @Test
        @DisplayName("Threw names the rule and the exception's own message; facts modified by "
                + "an earlier activation keep their state; a follow-up fire still works")
        void threwNamesRuleAndMessageAndSessionStaysUsable() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-counter.drl", """
                        package shell;
                        declare Counter
                            value : int
                        end
                        """);
                addClean(ruleBase, "src/main/resources/shell/rule-increment.drl", """
                        package shell;
                        rule "increment"
                            salience 20
                        when
                            $c : Counter(value == 0)
                        then
                            modify($c) { setValue(1) }
                        end
                        """);
                addClean(ruleBase, "src/main/resources/shell/rule-boom.drl", """
                        package shell;
                        rule "boom"
                            salience 10
                        when
                            Counter(value == 1)
                        then
                            throw new IllegalStateException("kaboom");
                        end
                        """);

                KieSession session = ruleBase.session();
                FactType counterType = ruleBase.factType("Counter").orElseThrow();
                Object counter = counterType.newInstance();
                counterType.set(counter, "value", 0);
                session.insert(counter);

                FireResult result = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);

                assertThat(result).isInstanceOf(FireResult.Threw.class);
                FireResult.Threw threw = (FireResult.Threw) result;
                assertThat(threw.ruleName()).isEqualTo("boom");
                assertThat(threw.message())
                        .as("the exception's own message, not Drools' verbose consequence-failure wrapper text")
                        .isEqualTo("kaboom");
                assertThat(threw.cause()).isInstanceOf(IllegalStateException.class);
                assertThat(threw.firedBeforeFailure())
                        .as("\"increment\" completed before \"boom\" threw")
                        .isEqualTo(1);
                assertThat(threw.byRule()).containsExactly(new RuleFiring("increment", 1));
                assertThat(counterType.get(counter, "value"))
                        .as("the fact modified by \"increment\" before the throw keeps its state")
                        .isEqualTo(1);

                FireResult followUp = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);
                assertThat(followUp)
                        .as("the session remains usable after a thrown consequence")
                        .isEqualTo(new FireResult.Completed(0, java.util.List.of(), false, ""));
            }
        }
    }

    @Nested
    @DisplayName("rule consequence output is captured, never leaked straight to the "
            + "real terminal")
    class ConsequenceOutputCapture {

        @Test
        @DisplayName("a consequence's own println is captured, "
                + "not written to the real System.out")
        void printlnIsCapturedNotLeaked() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                addClean(ruleBase, "src/main/resources/shell/rule-adult.drl", """
                        package shell;
                        rule "adult"
                        when
                            $p : Person(age >= 18)
                        then
                            System.out.println("Ann is an adult");
                        end
                        """);
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));

                java.io.PrintStream originalOut = System.out;
                java.io.ByteArrayOutputStream sideChannel = new java.io.ByteArrayOutputStream();
                System.setOut(new java.io.PrintStream(sideChannel, true, java.nio.charset.StandardCharsets.UTF_8));
                FireResult result;
                try {
                    result = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);
                } finally {
                    System.setOut(originalOut);
                }

                assertThat(sideChannel.toString(java.nio.charset.StandardCharsets.UTF_8))
                        .as("nothing reaches the real System.out directly any more")
                        .isEmpty();
                assertThat(result).isInstanceOfSatisfying(FireResult.Completed.class,
                        completed -> assertThat(completed.consequenceOutput()).contains("Ann is an adult"));
            }
        }

        @Test
        @DisplayName("a consequence that writes nothing produces an empty string, not a frame "
                + "with nothing in it")
        void silentConsequenceProducesEmptyOutput() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                addClean(ruleBase, "src/main/resources/shell/rule-adult.drl", """
                        package shell;
                        rule "adult"
                        when
                            $p : Person(age >= 18)
                        then
                            // no output
                        end
                        """);
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));

                FireResult result = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);

                assertThat(result).isInstanceOfSatisfying(FireResult.Completed.class,
                        completed -> assertThat(completed.consequenceOutput()).isEmpty());
            }
        }

        @Test
        @DisplayName("output written before a consequence throws is still captured")
        void outputBeforeAThrowIsStillCaptured() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                addClean(ruleBase, "src/main/resources/shell/rule-boom.drl", """
                        package shell;
                        rule "boom"
                        when
                            $p : Person(age >= 18)
                        then
                            System.out.println("about to explode");
                            throw new IllegalStateException("kaboom");
                        end
                        """);
                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 30));

                FireResult result = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);

                assertThat(result).isInstanceOfSatisfying(FireResult.Threw.class,
                        threw -> assertThat(threw.consequenceOutput()).contains("about to explode"));
            }
        }
    }

    @Nested
    @DisplayName("a fire-time failure that is neither a ConsequenceException nor a ConstraintEvaluationException")
    class OtherFireTimeFailures {

        private static final String THROWING_FUNCTION = """
                package shell;
                function int boom(int n) { return 1 / (n - 1); }
                """;
        private static final String RECURSIVE_FUNCTION = """
                package shell;
                function int deep(int n) { return deep(n + 1); }
                """;

        @Test
        @DisplayName("an eval() that throws is Threw, not propagated - and everything that "
                + "fired first, and everything it printed, is still reported")
        void anEvalThatThrowsIsReportedWithWhatAlreadyFired() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                addClean(ruleBase, "src/main/resources/shell/function.drl", THROWING_FUNCTION);
                addClean(ruleBase, "src/main/resources/shell/rule-prints.drl", """
                        package shell;
                        rule "prints"
                            salience 10
                        when
                            Person()
                        then
                            System.out.println("EARLIER OUTPUT");
                        end
                        """);
                addClean(ruleBase, "src/main/resources/shell/rule-eval.drl", """
                        package shell;
                        rule "eval-throws"
                        when
                            $p : Person()
                            eval(boom($p.getAge()) > 0)
                        then
                        end
                        """);

                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 1));

                FireResult result = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);

                assertThat(result).isInstanceOfSatisfying(FireResult.Threw.class, threw -> {
                    assertThat(threw.byRule())
                            .as("the rule that did fire is still counted")
                            .containsExactly(new RuleFiring("prints", 1));
                    assertThat(threw.consequenceOutput())
                            .as("and what it printed is still returned, not discarded with "
                                    + "the exception")
                            .contains("EARLIER OUTPUT");
                    assertThat(threw.message())
                            .as("the author's own cause, not the generated invoker class this "
                                    + "shell's own build produced")
                            .isEqualTo("/ by zero");
                    assertThat(threw.message()).doesNotContain("Invoker@");
                });
            }
        }

        @Test
        @DisplayName("a function that recurses without a base case is Threw, not a "
                + "StackOverflowError thrown at the caller - an Error is not a RuntimeException")
        void aStackOverflowIsReportedRatherThanPropagated() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                addClean(ruleBase, "src/main/resources/shell/function.drl", RECURSIVE_FUNCTION);
                addClean(ruleBase, "src/main/resources/shell/rule-deep.drl", """
                        package shell;
                        rule "deep"
                        when
                            Person()
                        then
                            System.out.println(deep(1));
                        end
                        """);

                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 1));

                FireResult result = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);

                assertThat(result).isInstanceOfSatisfying(FireResult.Threw.class, threw ->
                        assertThat(threw.message())
                                .as("a StackOverflowError carries no message of its own, so one "
                                        + "naming the likely cause is supplied")
                                .contains("overflowed the stack"));
            }
        }

        @Test
        @DisplayName("a consequence that first loads a class compiled for a newer Java is Threw, naming both "
                + "Java versions - an UnsupportedClassVersionError is not a RuntimeException either")
        void aClassCompiledForANewerJavaIsReportedRatherThanPropagated(@TempDir Path tempDir) throws Exception {
            Path classes = CompiledClasses.intoDirectory(tempDir, "com.acme.Later",
                    "package com.acme; public class Later {}");
            Path classFile = classes.resolve("com/acme/Later.class");
            byte[] bytes = Files.readAllBytes(classFile);
            int running = Runtime.version().feature();
            int major = running + 1 + 44;
            bytes[6] = (byte) (major >>> 8);
            bytes[7] = (byte) major;
            Files.write(classFile, bytes);

            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.classLoader().append(classes);
                addClean(ruleBase, "src/main/resources/shell/declare-person.drl", DECLARE_PERSON);
                // Compiling the consequence reads the class's bytes without defining it, so the rule
                // builds; the JVM refuses the class only when the consequence first runs.
                addClean(ruleBase, "src/main/resources/shell/rule-late.drl", """
                        package shell;
                        rule "late"
                        when
                            Person()
                        then
                            Object later = new com.acme.Later();
                        end
                        """);

                KieSession session = ruleBase.session();
                session.insert(person(ruleBase.factType("Person").orElseThrow(), "Ann", 1));

                FireResult result = AgendaInspector.fire(session, AgendaInspector.Bound.UNBOUNDED);

                assertThat(result).isInstanceOfSatisfying(FireResult.Threw.class, threw ->
                        assertThat(threw.message())
                                .contains("com.acme.Later was compiled for Java " + (running + 1))
                                .contains("this shell runs on Java " + running));
            }
        }
    }

}
