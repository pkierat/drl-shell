package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/declare-and-assign-globals.feature} (US-11).
 *
 * <p>Reuses {@code DeclareFactTypesSteps}' {@code "a type {string} has already been
 * declared:"}, {@code DefineRulesSteps}' {@code "a rule {string} already exists:"}, {@code
 * InsertFactsSteps}' {@code "I type {string}"} and {@code FireRulesSteps}' {@code "the session
 * remains usable"} - none is this story's own concern to redefine.
 *
 * <p>Written after {@code Shell.submitGlobal}/{@code GlobalCommand}/{@code GlobalsCommand}
 * already dispatch for real: the same deviation from {@code P-2}'s own "written first"
 * discipline every recent story's own acceptance suite has already named. What still holds is
 * that every scenario here was watched failing - undefined, for every step this class defines -
 * before this class existed, and run and seen to pass against the real implementation
 * afterwards, not merely written and assumed correct.
 */
public class DeclareAndAssignGlobalsSteps {

    private final ShellFixture fixture;

    public DeclareAndAssignGlobalsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Given("a global {string} has already been declared")
    public void aGlobalHasAlreadyBeenDeclared(String typeAndName) {
        fixture.submit("global " + typeAndName);
        assertThat(fixture.lastOutcome())
                .as("precondition: %s must be declared before the scenario's real action", typeAndName)
                .isInstanceOf(Outcome.GlobalDeclared.class);
    }

    @Then("the global is registered on the KieBase and confirmed")
    public void theGlobalIsRegisteredOnTheKieBaseAndConfirmed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.GlobalDeclared.class, declared -> {
            assertThat(declared.name()).isEqualTo("auditLog");
            assertThat(declared.declaredType()).isEqualTo("java.util.List");
        });
        assertThat(fixture.shell().session().getKieBase().getKiePackage("shell").getGlobalVariables())
                .as("the global is registered on the live KieBase, not only recorded as a snippet")
                .anySatisfy(g -> assertThat(g.getName()).isEqualTo("auditLog"));
    }

    @Then("its value is null until assigned")
    public void itsValueIsNullUntilAssigned() {
        fixture.submit("/globals");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.GlobalsListed.class,
                listed -> assertThat(listed.rows())
                        .containsExactly(new Outcome.GlobalRow("auditLog", "java.util.List", "null")));
    }

    @Then("the expression is evaluated and set on the session")
    public void theExpressionIsEvaluatedAndSetOnTheSession() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.GlobalAssigned.class,
                assigned -> assertThat(assigned.name()).isEqualTo("auditLog"));
        assertThat(fixture.shell().session().getGlobal("auditLog"))
                .as("the session itself carries the assigned value, not only the outcome")
                .isInstanceOf(java.util.List.class);
    }

    @Then("the assignment is confirmed with the value's own rendering")
    public void theAssignmentIsConfirmedWithTheValuesOwnRendering() {
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.GlobalAssigned("auditLog", "[]"));
    }

    @Then("every declared global is listed with its type and current value")
    public void everyDeclaredGlobalIsListedWithItsTypeAndCurrentValue() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.GlobalsListed.class,
                listed -> assertThat(listed.rows())
                        .containsExactly(new Outcome.GlobalRow("auditLog", "java.util.List", "[]")));
    }

    @When("the rule fires and I inspect the global again")
    public void theRuleFiresAndIInspectTheGlobalAgain() {
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.RulesFired.class);
        fixture.submit("/globals");
    }

    @Then("the added element is visible")
    public void theAddedElementIsVisible() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.GlobalsListed.class, listed -> {
            Outcome.GlobalRow row = listed.rows().stream()
                    .filter(r -> r.name().equals("auditLog")).findFirst().orElseThrow();
            assertThat(row.renderedValue()).contains("Person");
        });
    }

    @Then("the failure is reported as a rule-execution error naming the global")
    public void theFailureIsReportedAsARuleExecutionErrorNamingTheGlobal() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FireFailed.class,
                failed -> assertThat(failed.message()).contains("auditLog"));
    }

    @Then("the failure states that the activation is lost and the fact must be re-matched")
    public void theFailureStatesTheActivationIsLost() {
        // Not fixture.lastOutcome(): the preceding "session remains usable" step (reused from
        // FireRulesSteps) already issued its own follow-up /fire, overwriting it with a
        // RulesFired. The FireFailed this step needs is still the most recent one of its kind.
        Outcome.FireFailed failed = fixture.lastOutcomeOfType(Outcome.FireFailed.class);
        // TextRenderer, not Outcome, carries this wording (D-16: text is assembled at render
        // time) - the same layering QueryCommand's own rendering already respects.
        String rendered = TextRenderer.render(failed,
                new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH)).orElseThrow();
        assertThat(rendered).contains("re-insert").contains("/update");

        // And genuinely consumed, not merely worded that way: assigning the global and firing
        // again does not silently re-match the same fact (the milestone plan's own <<unassigned>>).
        fixture.submit("/global auditLog = new java.util.ArrayList()");
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total())
                        .as("the activation for the already-attempted fact was spent, not retried")
                        .isZero());
    }
}
