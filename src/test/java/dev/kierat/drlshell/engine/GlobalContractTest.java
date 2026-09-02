package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.rule.Global;

/**
 * Pins the milestone plan's own {@code <<globals-hazards>>} table
 * (`docs/tasks/M5/milestone-a-complete-rule-language.adoc`), the raw platform behaviour `US-11`
 * measured before choosing to redefine a global by name rather than pre-empt the compiler the
 * way `Shell.submitImport` does for `C-20`.
 *
 * <p>Asserts Drools' behaviour, not this project's - {@link ImportContractTest}'s own
 * discipline, applied to globals. `Shell.submitGlobal` always redefines by name, so the raw
 * hazard below is never reachable through the real shell; that closure is proven separately, at
 * the {@code Shell} level, by {@code ShellTest}'s own {@code Globals} class - this file exists
 * only to pin what the engine does when nothing stops it.
 */
class GlobalContractTest {

    private static final String DECLARE_PING = "package shell;\ndeclare Ping n : int end\n";
    private static final String GLOBAL_LIST = "package shell;\nglobal java.util.List auditLog;\n";
    private static final String GLOBAL_STRING = "package shell;\nglobal java.lang.String auditLog;\n";
    // Carries its own preamble copy of the global declaration (D-3's own mechanism, the shape
    // Shell.submitRule actually generates) - C-1 already established a rule cannot see a global
    // declared in a sibling resource at all, so a rule that means to test what happens once a
    // global's own declaration changes must not also be testing C-1's own unrelated rejection.
    private static final String RULE_USING_GLOBAL =
            "package shell;\nglobal java.util.List auditLog;\n"
                    + "rule \"g\" when Ping() then auditLog.add(\"fired\"); end\n";

    @Nested
    @DisplayName("Hazard 1: two declarations of one name with conflicting types")
    class ConflictingTypes {

        @Test
        @DisplayName("both installs succeed silently; getGlobalVariables() reports only the last type")
        void theSecondDeclarationInstallsSilentlyAndWins() {
            try (RuleBase ruleBase = new RuleBase()) {
                assertThat(ruleBase.add(path(1), GLOBAL_LIST)).isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.add(path(2), GLOBAL_STRING))
                        .as("no warning at the point the conflicting declaration is made")
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                List<Global> globals = List.copyOf(ruleBase.kiePackage().orElseThrow().getGlobalVariables());
                assertThat(globals).extracting(Global::getName).containsExactly("auditLog");
                assertThat(globals).extracting(Global::getType)
                        .as("the second, conflicting declaration is the one that wins")
                        .containsExactly("java.lang.String");
            }
        }

        @Test
        @DisplayName("a rule already compiled against the first type still compiles; setGlobal "
                + "with that type is then refused")
        void aRuleCompiledAgainstTheFirstTypeIsUnaffectedButSetGlobalIsRefused() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PING);
                assertThat(ruleBase.add(path(2), RULE_USING_GLOBAL))
                        .as("the rule carries its own preamble copy of the global (D-3), so it "
                                + "compiles under the List declaration on its own")
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.add(path(3), GLOBAL_STRING))
                        .as("the conflicting redeclaration, in a third resource, does not "
                                + "retroactively reject the already-installed rule")
                        .isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(ruleBase.hasRule("g")).isTrue();

                assertThatThrownBy(() -> ruleBase.session().setGlobal("auditLog", new ArrayList<>()))
                        .as("the live declaration is now String; a List value is refused")
                        .isInstanceOf(RuntimeException.class)
                        .hasMessageContaining("Illegal class for global");
            }
        }
    }

    @Nested
    @DisplayName("A global's binding is not sticky - C-20's own contrast")
    class NotSticky {

        @Test
        @DisplayName("removing the global's resource and redeclaring under a new type is accepted, "
                + "unlike an import's binding, which no removal ever releases")
        void redeclaringAfterRemovalIsAccepted() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), GLOBAL_LIST);
                assertThat(ruleBase.remove(path(1))).isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.add(path(2), GLOBAL_STRING))
                        .isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThatCode(() -> ruleBase.session().setGlobal("auditLog", "a string"))
                        .as("the new type is genuinely live, not merely accepted at build time")
                        .doesNotThrowAnyException();
            }
        }
    }

    @Nested
    @DisplayName("Hazard 2 and 3: an unassigned global dereferenced at fire time")
    class UnassignedAtFireTime {

        @Test
        @DisplayName("Hazard 2: referenced in a consequence - a ConsequenceException wrapping a "
                + "plain NullPointerException, naming neither a Diagnostic nor a location")
        void referencedInAConsequenceThrows() throws Exception {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), GLOBAL_LIST);
                ruleBase.add(path(2), DECLARE_PING);
                ruleBase.add(path(3), RULE_USING_GLOBAL);
                ruleBase.session().insert(ruleBase.factType("Ping").orElseThrow().newInstance());

                assertThatThrownBy(() -> ruleBase.session().fireAllRules())
                        .hasMessageContaining("auditLog")
                        .hasRootCauseInstanceOf(NullPointerException.class);
            }
        }

        @Test
        @DisplayName("Hazard 3: referenced in a constraint via a method call - throws "
                + "ConstraintEvaluationException, a type distinct from Hazard 2's "
                + "ConsequenceException, and NOT the silent no-match the milestone plan's own "
                + "measurement first assumed (corrected here, empirically, P-3)")
        void referencedInAConstraintViaAMethodCallThrows() throws Exception {
            String ruleUsingGlobalInConstraint = "package shell;\nglobal java.util.List auditLog;\n"
                    + "rule \"c\" when Ping(n == auditLog.size()) then end\n";
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PING);
                ruleBase.add(path(2), ruleUsingGlobalInConstraint);
                ruleBase.session().insert(ruleBase.factType("Ping").orElseThrow().newInstance());

                assertThatThrownBy(() -> ruleBase.session().fireAllRules())
                        .as("a distinct exception type from Hazard 2's own ConsequenceException - "
                                + "AgendaInspector must catch both, separately")
                        .isInstanceOf(org.drools.mvel.ConstraintEvaluationException.class)
                        .hasMessageContaining("auditLog")
                        .hasRootCauseInstanceOf(NullPointerException.class);
            }
        }

        @Test
        @DisplayName("referenced in a constraint via a direct null comparison (no method call) - "
                + "genuinely silent, no exception, the rule simply never matches")
        void referencedInAConstraintViaDirectComparisonIsSilent() throws Exception {
            String ruleUsingGlobalInConstraint = "package shell;\nglobal java.util.List auditLog;\n"
                    + "rule \"c\" when Ping(this != null, auditLog != null) then end\n";
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PING);
                ruleBase.add(path(2), ruleUsingGlobalInConstraint);
                ruleBase.session().insert(ruleBase.factType("Ping").orElseThrow().newInstance());

                assertThat(ruleBase.session().fireAllRules())
                        .as("silent: no exception, and the rule simply never matches, because a "
                                + "direct null comparison never invokes a method on the null value")
                        .isZero();
            }
        }
    }

    @Nested
    @DisplayName("C-22 (post-M8 review S5): a global registration is sticky, like C-20's import binding")
    class StickyRegistration {

        @Test
        @DisplayName("removing the one resource that declared a global does not remove it "
                + "from KiePackage.getGlobalVariables(), even after a fresh whole-project build")
        void removingTheDeclaringResourceLeavesTheRegistrationSticky() {
            try (RuleBase ruleBase = new RuleBase()) {
                assertThat(ruleBase.add(path(1), GLOBAL_LIST)).isInstanceOf(RuleBase.BuildResult.Success.class);
                assertThat(ruleBase.kiePackage().orElseThrow().getGlobalVariables())
                        .extracting(Global::getName).containsExactly("auditLog");

                assertThat(ruleBase.remove(path(1))).isInstanceOf(RuleBase.BuildResult.Success.class);

                assertThat(ruleBase.kiePackage().orElseThrow().getGlobalVariables())
                        .as("sticky: still reported, though nothing declares it any more")
                        .extracting(Global::getName).containsExactly("auditLog");
            }
        }

        @Test
        @DisplayName("unlike C-20, the stickiness has no functional effect - a rule submitted "
                + "afterward, naming the global, is genuinely rejected, because it sees only "
                + "its own resource's preamble (C-1), which no longer declares it")
        void theStickinessDoesNotMakeTheNameResolvableAgain() {
            try (RuleBase ruleBase = new RuleBase()) {
                ruleBase.add(path(1), DECLARE_PING);
                ruleBase.add(path(2), GLOBAL_LIST);
                ruleBase.remove(path(2));

                // A fresh resource with no preamble copy of the declaration - the shape
                // Shell.submitRule generates once the global's own snippet is DROPPED.
                String ruleWithNoGlobalPreamble =
                        "package shell;\nrule \"g\" when Ping() then auditLog.add(\"fired\"); end\n";
                RuleBase.BuildResult result = ruleBase.add(path(3), ruleWithNoGlobalPreamble);

                assertThat(result).isInstanceOf(RuleBase.BuildResult.Rejected.class);
            }
        }
    }

    private static String path(int id) {
        return "src/main/resources/shell/snippet-" + id + ".drl";
    }
}
