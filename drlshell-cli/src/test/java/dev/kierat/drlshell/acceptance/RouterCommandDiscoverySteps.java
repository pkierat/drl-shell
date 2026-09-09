package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;

/** Steps for {@code features/discover-router-commands.feature} - {@code US-58}. */
public class RouterCommandDiscoverySteps {

    private final SessionRouterFixture fixture;

    public RouterCommandDiscoverySteps(SessionRouterFixture fixture) {
        this.fixture = fixture;
    }

    @Given("a second session named {string}")
    public void aSecondSessionNamed(String alias) {
        fixture.submit("/session new --alias " + alias);
    }

    @When("I list the commands")
    public void iListTheCommands() {
        fixture.submit("/help");
    }

    @When("I ask for help on {string}")
    public void iAskForHelpOn(String command) {
        fixture.submit("/help " + command);
    }

    @When("I type {string} with nothing after it")
    public void iTypeWithNothingAfterIt(String command) {
        fixture.submit(command);
    }

    @When("I mistype it as {string}")
    public void iMistypeItAs(String attempt) {
        fixture.submit(attempt);
    }

    @When("I address {string} at another session")
    public void iAddressAtAnotherSession(String command) {
        fixture.submit(command + " --session other");
    }

    @When("I list the live sessions through the router")
    public void iListTheLiveSessionsThroughTheRouter() {
        fixture.submit("/session");
    }

    @Then("{string} and {string} are listed, each under a topic, each with a summary")
    public void bothAreListed(String first, String second) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandsListed.class, listed -> {
            List<String> names = listed.commands().stream().map(Outcome.CommandSummary::name).toList();
            assertThat(names).contains(name(first), name(second));
            listed.commands().stream()
                    .filter(summary -> names.indexOf(summary.name()) >= 0)
                    .filter(summary -> summary.name().equals(name(first)) || summary.name().equals(name(second)))
                    .forEach(summary -> {
                        assertThat(summary.topic()).isNotBlank();
                        assertThat(summary.help()).isNotBlank();
                        assertThat(summary.syntax()).isNotBlank();
                    });
        });
    }

    @Then("I get its full syntax and an example")
    public void iGetItsFullSyntaxAndAnExample() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandDetailed.class, detailed -> {
            assertThat(detailed.syntax()).isNotBlank();
            assertThat(detailed.example()).isNotBlank();
        });
    }

    @Then("the syntax names the {string} it requires")
    public void theSyntaxNamesTheOption(String option) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandDetailed.class,
                detailed -> assertThat(detailed.syntax()).contains(option));
    }

    @Then("I am given its usage line, never told the command does not exist")
    public void iAmGivenItsUsageLine() {
        assertThat(fixture.lastOutcome())
                .isNotInstanceOf(Outcome.UnknownCommand.class)
                .isInstanceOfSatisfying(Outcome.NoOp.class,
                        noOp -> assertThat(noOp.explanation()).startsWith("usage:"));
    }

    @Then("{string} is among the suggestions")
    public void isAmongTheSuggestions(String suggestion) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.UnknownCommand.class,
                unknown -> assertThat(unknown.suggestions()).contains(suggestion));
    }

    @Then("it is refused as a command that belongs to the shell")
    public void itIsRefusedAsShellScoped() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.CommandNotSessionScoped.class);
    }

    @Then("the session the shell is addressing is still the first one")
    public void theSessionAddressedIsStillTheFirstOne() {
        assertThat(fixture.registry().current().value()).isEqualTo(1L);
    }

    @Then("the sessions are listed, exactly as they were before they were ever listed in \\/help")
    public void theSessionsAreListed() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.SessionsListed.class);
    }

    private static String name(String slashed) {
        return slashed.startsWith("/") ? slashed.substring(1) : slashed;
    }
}
