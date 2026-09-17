package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.spi.AwaitResult;

/**
 * Steps for {@code features/group-several-actions-into-one-watch.feature} - {@code US-62}.
 * Reuses "a service I am attached to", "I switch to the local session and declare a type",
 * "I run {string}", "I answer the question with {string}", "the fact is in the service's working
 * memory" and "nothing is asked" from {@link ConfirmEveryWriteSteps}/{@link
 * AttachedCapabilitySteps} - one glue path, one definition per pattern.
 */
public class GroupSeveralActionsIntoOneWatchSteps {

    private final SessionRouterFixture fixture;
    private final AttachmentFixture service;

    public GroupSeveralActionsIntoOneWatchSteps(SessionRouterFixture fixture, AttachmentFixture service) {
        this.fixture = fixture;
        this.service = service;
    }

    @Given("the service will not trigger the next wait")
    public void theServiceWillNotTriggerTheNextWait() {
        service.engine().scriptAwaitResult(AwaitResult.NOT_TRIGGERED);
    }

    @When("I open a watch block with {string}")
    public void iOpenAWatchBlockWith(String arguments) {
        fixture.submit("/watch " + arguments);
    }

    @When("I add {string} to the block")
    public void iAddToTheBlock(String line) {
        fixture.submit(line);
    }

    @When("I close the watch block")
    public void iCloseTheBlockWithEnd() {
        fixture.submit("/end");
    }

    @When("I cancel the block")
    public void iCancelTheBlock() {
        fixture.submit("/cancel");
    }

    @Then("the block completed, and both actions ran")
    public void theBlockCompletedAndBothActionsRan() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.WatchCompleted.class,
                completed -> {
                    assertThat(completed.results()).hasSize(2);
                    assertThat(completed.releasedByBudget()).isFalse();
                });
    }

    @Then("the service was resumed")
    public void theServiceWasResumed() {
        assertThat(service.engine().wasResumed()).isTrue();
    }

    @Then("the service was not resumed")
    public void theServiceWasNotResumed() {
        assertThat(service.engine().wasResumed()).isFalse();
    }

    @Then("the shell reports that nothing was triggered")
    public void theShellReportsThatNothingWasTriggered() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.WatchNotTriggered.class);
    }

    @Then("the block is refused, naming that the line has no trigger")
    public void theBlockIsRefusedNamingThatTheLineHasNoTrigger() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("has no --after"));
    }

    @Then("nothing was armed")
    public void nothingWasArmed() {
        assertThat(service.engine().lastAwaitedBoundary()).isNull();
    }

    @Then("the block is refused, naming that it must trigger on one operation")
    public void theBlockIsRefusedNamingThatItMustTriggerOnOneOperation() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("one operation"));
    }

    @Then("the block is discarded")
    public void theBlockIsDiscarded() {
        assertThat(fixture.registry().currentShell().isPending()).isFalse();
    }

    @Then("I can open a fresh watch block afterward")
    public void iCanOpenAFreshWatchBlockAfterward() {
        fixture.submit("/watch --wait 5s");
        assertThat(fixture.registry().currentShell().isPending()).isTrue();
    }

    @Then("I am asked to confirm, listing the mutating action")
    public void iAmAskedToConfirmListingTheMutatingAction() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                confirmation -> assertThat(confirmation.action()).contains("insert").contains("Cy"));
    }

    @Then("it is refused as unavailable")
    public void itIsRefusedAsUnavailable() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.CommandUnavailable.class);
    }
}
