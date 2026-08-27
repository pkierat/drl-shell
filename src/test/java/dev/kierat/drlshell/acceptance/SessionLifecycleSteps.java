package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.kierat.drlshell.DrlShell;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

/**
 * Steps for {@code features/session-lifecycle.feature} (US-01).
 */
public class SessionLifecycleSteps {

    private final ShellFixture fixture;

    public SessionLifecycleSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Given("no session is running")
    public void noSessionIsRunning() {
        assertThat(fixture.output()).isEmpty();
    }

    @When("I launch the shell with no arguments")
    public void iLaunchTheShellWithNoArguments() {
        DrlShell.banner().lines().forEach(fixture::record);
    }

    @Then("a banner shows the shell version and the Drools engine version")
    public void aBannerShowsTheShellAndEngineVersion() {
        assertThat(fixture.output())
                .isNotEmpty()
                .first(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .contains("DRLShell")
                .contains("Drools " + DrlShell.droolsVersion());
    }

    @Then("I am told how to get help and how to quit")
    public void iAmToldHowToGetHelpAndHowToQuit() {
        assertThat(String.join("\n", fixture.output())).contains("/help").contains("/exit");
    }
}
