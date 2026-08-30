package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;

/**
 * Pins the two platform facts `US-09` (and the M5 milestone plan) rest on: a DRL function
 * crosses resources exactly like an import — `C-1` does not reach it — and, unlike an import,
 * it cannot see a global under any arrangement, which is why `D-3`'s preamble narrows to
 * exclude function resources entirely (`docs/tasks/M5/milestone-a-complete-rule-language.adoc`
 * `<<d3-correction>>`).
 *
 * <p>Asserts Drools' behaviour, not this project's — the regression suite for the next engine
 * upgrade. When one of these fails, the engine has changed and `D-3`/`US-09`'s own task plan
 * need revisiting; do not adjust the assertion to make it pass.
 */
class FunctionContractTest {

    private static final String DECLARE_NUM = "package shell;\ndeclare Num v : int end\n";
    private static final String FUNCTION_TWICE =
            "package shell;\nfunction int twice(int n) { return n * 2; }\n";

    @Nested
    @DisplayName("a function crosses resources like an import — C-1 does not reach it")
    class CrossesResources {

        @Test
        @DisplayName("a rule's CONSEQUENCE calling a function alone in a sibling resource "
                + "compiles and fires; the control with no function anywhere is rejected")
        void consequenceCallsSiblingFunction() {
            try (RuleBase ruleBase = new RuleBase()) {
                assertThat(ruleBase.add(path(1), FUNCTION_TWICE)).isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(ruleBase.add(path(2), DECLARE_NUM)).isInstanceOf(RuleBase.BuildResult.Success.class);

                RuleBase.BuildResult result = ruleBase.add(path(3),
                        "package shell;\nrule \"r\" when $n : Num() then twice($n.getV()); end\n");

                assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(ruleBase.hasRule("r")).isTrue();
                insertNum(ruleBase, 5);
                assertThat(ruleBase.session().fireAllRules()).isEqualTo(1);
            }
            try (RuleBase control = new RuleBase()) {
                control.add(path(2), DECLARE_NUM);
                RuleBase.BuildResult result = control.add(path(3),
                        "package shell;\nrule \"r\" when $n : Num() then twice($n.getV()); end\n");
                assertThat(result)
                        .as("control: no function defined anywhere, the rule must be rejected")
                        .isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                                rejected -> assertThat(rejected.failures())
                                        .extracting(RuleBase.BuildFailure::message)
                                        .anySatisfy(message -> assertThat(message)
                                                .contains("undefined")));
            }
        }

        @Test
        @DisplayName("a rule's CONSTRAINT using a sibling function compiles and matches")
        void constraintUsesSiblingFunction() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), FUNCTION_TWICE);
                ruleBase.add(path(2), DECLARE_NUM);

                RuleBase.BuildResult result = ruleBase.add(path(3),
                        "package shell;\nrule \"r\" when $n : Num(twice(v) > 8) then end\n");

                assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
                insertNum(ruleBase, 5);
                assertThat(ruleBase.session().fireAllRules()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("a function calling another function defined in a different sibling resource")
        void functionCallsSiblingFunction() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), FUNCTION_TWICE);
                assertThat(ruleBase.add(path(2),
                        "package shell;\nfunction int quad(int n) { return twice(twice(n)); }\n"))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);
                ruleBase.add(path(3), DECLARE_NUM);

                RuleBase.BuildResult result = ruleBase.add(path(4),
                        "package shell;\nrule \"r\" when $n : Num(quad(v) == 8) then end\n");

                assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
                insertNum(ruleBase, 2);
                assertThat(ruleBase.session().fireAllRules()).isEqualTo(1);
            }
        }

        @Test
        @DisplayName("a function used inside a sibling QUERY")
        void queryUsesSiblingFunction() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), FUNCTION_TWICE);
                ruleBase.add(path(2), DECLARE_NUM);

                RuleBase.BuildResult result = ruleBase.add(path(3),
                        "package shell;\nquery \"big\"() $n : Num(twice(v) > 8) end\n");

                assertThat(result).isInstanceOf(RuleBase.BuildResult.Success.class);
                insertNum(ruleBase, 5);
                assertThat(ruleBase.session().getQueryResults("big").size()).isEqualTo(1);
            }
        }
    }

    @Nested
    @DisplayName("D-3's correction: a function body cannot reference a global, preamble or not")
    class CannotSeeAGlobal {

        @Test
        @DisplayName("rejected WITH a global preamble copy in the function's own resource")
        void rejectedWithPreambleCopy() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), "package shell;\nglobal java.util.List auditLog;\n");

                RuleBase.BuildResult result = ruleBase.add(path(2),
                        "package shell;\nglobal java.util.List auditLog;\n"
                                + "function int count() { return auditLog.size(); }\n");

                assertThat(result).isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                        rejected -> assertThat(rejected.failures())
                                .extracting(RuleBase.BuildFailure::message)
                                .anySatisfy(message -> assertThat(message).contains("importing")));
            }
        }

        @Test
        @DisplayName("the control: rejected identically WITHOUT a preamble copy — proves the "
                + "preamble was never what would have helped")
        void rejectedWithoutPreambleCopyToo() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), "package shell;\nglobal java.util.List auditLog;\n");

                RuleBase.BuildResult result = ruleBase.add(path(2),
                        "package shell;\nfunction int count() { return auditLog.size(); }\n");

                assertThat(result).isInstanceOf(RuleBase.BuildResult.Rejected.class);
            }
        }
    }

    @Nested
    @DisplayName("redefining a function: safe, but not quiet in the way US-09's amended "
            + "scenario now states precisely")
    class Redefinition {

        @Test
        @DisplayName("a fact already fired over does NOT re-fire when the function it calls "
                + "is redefined")
        void alreadyFiredFactDoesNotReFire() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), FUNCTION_TWICE);
                ruleBase.add(path(2), DECLARE_NUM);
                ruleBase.add(path(3),
                        "package shell;\nrule \"r\" when $n : Num() then twice($n.getV()); end\n");
                insertNum(ruleBase, 5);
                assertThat(ruleBase.session().fireAllRules())
                        .as("fired once, over the one fact present")
                        .isEqualTo(1);

                assertThat(ruleBase.replace(path(1), path(4),
                        "package shell;\nfunction int twice(int n) { return n * 100; }\n"))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.session().fireAllRules())
                        .as("the already-matched fact must not re-activate merely because the "
                                + "function it calls changed")
                        .isZero();
            }
        }

        @Test
        @DisplayName("a fact matched for the first time AFTER the redefinition uses the new behaviour")
        void newlyMatchedFactUsesNewBehaviour() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), FUNCTION_TWICE);
                ruleBase.add(path(2), DECLARE_NUM);
                ruleBase.add(path(3),
                        "package shell;\nrule \"r\" when $n : Num() then "
                                + "insert(new java.util.concurrent.atomic.AtomicInteger(twice($n.getV()))); end\n");
                ruleBase.replace(path(1), path(4),
                        "package shell;\nfunction int twice(int n) { return n * 100; }\n");

                insertNum(ruleBase, 7);
                ruleBase.session().fireAllRules();

                boolean sawNewBehaviour = ruleBase.session().getObjects().stream()
                        .filter(java.util.concurrent.atomic.AtomicInteger.class::isInstance)
                        .map(java.util.concurrent.atomic.AtomicInteger.class::cast)
                        .anyMatch(value -> value.get() == 700);
                assertThat(sawNewBehaviour)
                        .as("a fact matched for the first time after redefinition sees twice(7) == 700")
                        .isTrue();
            }
        }
    }

    @Nested
    @DisplayName("the diagnostic a bare add()/add() duplicate produces — measured, and "
            + "unreachable through Shell.submitFunction's own redefinition bookkeeping")
    class DuplicateNameDiagnostic {

        @Test
        @DisplayName("two functions of the same name in two live resources: rejected, with a "
                + "diagnostic this shell does not attempt to translate")
        void duplicateFunctionNameIsRejected() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), FUNCTION_TWICE);

                RuleBase.BuildResult result = ruleBase.add(path(2),
                        "package shell;\nfunction int twice(int n) { return n * 3; }\n");

                assertThat(result).isInstanceOf(RuleBase.BuildResult.Rejected.class);
            }
        }
    }

    private static void insertNum(RuleBase ruleBase, int v) {
        try {
            FactType type = ruleBase.factType("Num").orElseThrow();
            Object fact = type.newInstance();
            type.set(fact, "v", v);
            ruleBase.session().insert(fact);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String path(int id) {
        return "src/main/resources/shell/snippet-" + id + ".drl";
    }
}
