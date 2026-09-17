package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/wait-for-the-service.feature} - {@code US-60}. Reuses "a service I
 * am attached to" and "I switch to the local session and declare a type" from {@link
 * ConfirmEveryWriteSteps} - Cucumber shares one glue path across every step class, and redefining
 * an identical pattern here would make it ambiguous rather than merely redundant.
 */
public class WaitForTheServiceSteps {

    private final SessionRouterFixture fixture;

    public WaitForTheServiceSteps(SessionRouterFixture fixture) {
        this.fixture = fixture;
    }

    @Given("nobody is present to answer a confirmation")
    public void nobodyIsPresentToAnswerAConfirmation() {
        fixture.registry().currentShell().disableConfirmations();
    }

    @When("I set the standing wait to {string}")
    public void iSetTheStandingWaitTo(String value) {
        fixture.submit("/set wait " + value);
    }

    @When("I try to set the standing wait to {string}")
    public void iTryToSetTheStandingWaitTo(String value) {
        fixture.submit("/set wait " + value);
    }

    @Then("the command answers normally, not refused")
    public void theCommandAnswersNormallyNotRefused() {
        assertThat(fixture.lastOutcome()).isNotInstanceOfAny(Outcome.NoOp.class, Outcome.CommandUnavailable.class);
    }

    @Then("it is refused, naming that nobody is present to interrupt an unbounded wait")
    public void itIsRefusedNamingThatNobodyIsPresent() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("nobody is present"));
    }

    @Then("a later read with no --wait of its own still answers normally")
    public void aLaterReadWithNoWaitStillAnswersNormally() {
        fixture.submit("/facts");
        theCommandAnswersNormallyNotRefused();
    }
}
