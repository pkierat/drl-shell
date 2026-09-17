package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/run-a-command-at-an-operation-boundary.feature} - {@code US-61}.
 * Reuses "a service I am attached to", "nobody is present to answer a confirmation", "I switch to
 * the local session and declare a type", "I run {string}" and "the service will not trigger the
 * next wait" from {@link ConfirmEveryWriteSteps}/{@link WaitForTheServiceSteps}/{@link
 * AttachedCapabilitySteps}/{@link GroupSeveralActionsIntoOneWatchSteps} - one glue path.
 */
public class RunACommandAtAnOperationBoundarySteps {

    private final SessionRouterFixture fixture;

    public RunACommandAtAnOperationBoundarySteps(SessionRouterFixture fixture) {
        this.fixture = fixture;
    }

    @Then("the command answers with the reading, not refused")
    public void theCommandAnswersWithTheReadingNotRefused() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactsListed.class);
    }

    @Then("it reports that nothing was triggered")
    public void itReportsThatNothingWasTriggered() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("not triggered"));
    }

    @Then("it is refused, naming that a script needs an explicit --wait")
    public void itIsRefusedNamingThatAScriptNeedsAnExplicitWait() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("explicit --wait"));
    }

    @Then("it is refused, naming that this attachment does not support it")
    public void itIsRefusedNamingThatThisAttachmentDoesNotSupportIt() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("does not support"));
    }
}
