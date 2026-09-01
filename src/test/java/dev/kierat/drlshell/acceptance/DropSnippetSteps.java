package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/drop-a-snippet.feature} (US-27, task T6).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step and {@code
 * DeclareFactTypesSteps}'/{@code DefineRulesSteps}' declaration steps - none of those are
 * this story's own concern to re-implement, the same reuse discipline every prior story's
 * steps in this milestone already document. {@code "I answer {string}"} is a thin wrapper
 * over the same {@code "I type {string}"} step, named for readability at a confirmation
 * scenario's own call site - {@code Shell.execute} treats an answer exactly like any other
 * line, so there is nothing else for this step to do.
 *
 * <p>Written after {@code Shell} already dispatches {@code /drop} for real (US-27 tasks
 * T2–T5) - the same deviation from P-2's "written first" discipline every prior acceptance
 * suite already names. What still holds: every scenario below was watched failing -
 * undefined, for every step this class defines - before this class existed, and run and seen
 * to pass against the real implementation afterwards, under both engine profiles.
 */
public class DropSnippetSteps {

    private final ShellFixture fixture;

    public DropSnippetSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @When("I answer {string}")
    public void iAnswer(String answer) {
        fixture.submit(answer);
    }

    @When("I drop the type declaration")
    public void iDropTheTypeDeclaration() {
        fixture.submit("/drop 1");
    }

    @Then("the definition is removed from the KieBase and the removal is confirmed")
    public void theDefinitionIsRemovedFromTheKieBaseAndTheRemovalIsConfirmed() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Dropped.class);
    }

    @Then("working memory is preserved")
    public void workingMemoryIsPreserved() {
        // Milestone review: the milestone plan's own DoD asks that dropping a *rule* leave
        // working memory alone - trivially true if no fact was ever inserted, so this
        // scenario's Given now inserts one and this checks it is still there, not merely
        // that the (otherwise always-zero) count did not change.
        assertThat(fixture.factCount()).isEqualTo(1);
    }

    @Then("it no longer fires or appears in \\/rules")
    public void itNoLongerFiresOrAppearsInRules() {
        fixture.submit("/rules");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesOverview.class,
                overview -> assertThat(overview.rules()).isEmpty());
    }

    @Then("the named definition is dropped")
    public void theNamedDefinitionIsDropped() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Dropped.class,
                dropped -> assertThat(dropped.name()).isEqualTo("adult"));
    }

    @Then("the shell warns which facts will be retracted")
    public void theShellWarnsWhichFactsWillBeRetracted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                confirmation -> assertThat(confirmation.factsToRetract()).isNotEmpty());
    }

    @Then("requires confirmation, or \"--force\", before proceeding")
    public void requiresConfirmationOrForceBeforeProceeding() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ConfirmationRequired.class);
        assertThat(fixture.factCount()).isEqualTo(1);
    }

    @Then("the type is dropped and the fact is retracted")
    public void theTypeIsDroppedAndTheFactIsRetracted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Dropped.class,
                dropped -> assertThat(dropped.retracted()).hasSize(1));
        assertThat(fixture.factCount()).isZero();
    }

    @Then("the shell refuses, naming the rule and its snippet id")
    public void theShellRefusesNamingTheRuleAndItsSnippetId() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.DropRefused.class,
                refused -> assertThat(refused.reason()).contains("adult").contains("snippet"));
    }

    @Then("the dependent rule is still in force")
    public void theDependentRuleIsStillInForce() {
        fixture.submit("/rules");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesOverview.class,
                overview -> assertThat(overview.rules()).hasSize(1));
    }

    @Then("an error is reported and nothing changes")
    public void anErrorIsReportedAndNothingChanges() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.DropRefused.class,
                refused -> assertThat(refused.reason()).contains("no such snippet"));
    }
}
