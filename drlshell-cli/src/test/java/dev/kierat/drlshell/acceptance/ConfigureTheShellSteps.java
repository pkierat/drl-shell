package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/configure-the-shell.feature}.
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step - none of this story's own
 * four scenarios needs a step of its own to submit a line.
 */
public class ConfigureTheShellSteps {

    private final ShellFixture fixture;

    public ConfigureTheShellSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("every shell setting is listed with its current value and its default")
    public void everyShellSettingIsListedWithItsCurrentValueAndItsDefault() {
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.SettingsListed(List.of(
                new Outcome.SettingRow("table.max-width", "80", "80"),
                new Outcome.SettingRow("package", "rules", "rules"),
                new Outcome.SettingRow("fire.stack-trace", "false", "false"),
                new Outcome.SettingRow("ask", "remote", "remote"),
                new Outcome.SettingRow("wait", "", "")))); // M24 T-3
    }

    @Then("the setting takes effect immediately and is confirmed")
    public void theSettingTakesEffectImmediatelyAndIsConfirmed() {
        assertThat(fixture.lastOutcome())
                .isEqualTo(new Outcome.SettingChanged("table.max-width", "120"));

        // "Immediately" is provable only from a second read within the same session, not from
        // Settings' own internals (the same discipline ShellTest's own class Javadoc states).
        fixture.submit("/set");
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.SettingsListed(List.of(
                new Outcome.SettingRow("table.max-width", "120", "80"),
                new Outcome.SettingRow("package", "rules", "rules"),
                new Outcome.SettingRow("fire.stack-trace", "false", "false"),
                new Outcome.SettingRow("ask", "remote", "remote"),
                new Outcome.SettingRow("wait", "", "")))); // M24 T-3
    }

    @Given("a shell setting has been changed and a global has been assigned")
    public void aShellSettingHasBeenChangedAndAGlobalHasBeenAssigned() {
        fixture.submit("global java.util.List auditLog");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.GlobalDeclared.class);
        fixture.submit("/global auditLog = new java.util.ArrayList()");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.GlobalAssigned.class);

        fixture.submit("/set table.max-width 120");
        assertThat(fixture.lastOutcome())
                .isEqualTo(new Outcome.SettingChanged("table.max-width", "120"));
    }

    @Then("the setting keeps its value")
    public void theSettingKeepsItsValue() {
        fixture.submit("/set");
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.SettingsListed(List.of(
                new Outcome.SettingRow("table.max-width", "120", "80"),
                new Outcome.SettingRow("package", "rules", "rules"),
                new Outcome.SettingRow("fire.stack-trace", "false", "false"),
                new Outcome.SettingRow("ask", "remote", "remote"),
                new Outcome.SettingRow("wait", "", "")))); // M24 T-3
    }

    @Then("the global is gone with the rest of the rule base")
    public void theGlobalIsGoneWithTheRestOfTheRuleBase() {
        fixture.submit("/globals");
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.GlobalsListed(List.of()));
    }

    @When("I name a setting that does not exist")
    public void iNameASettingThatDoesNotExist() {
        fixture.submit("/set bogus 1");
    }

    @Then("an error lists the settings that do")
    public void anErrorListsTheSettingsThatDo() {
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.UnknownSetting("bogus",
                List.of("table.max-width", "package", "fire.stack-trace", "ask", "wait"))); // M24 T-3

        // The story's own "an error", never suppressed by --quiet - UnknownCommand's own
        // treatment, checked directly against TextRenderer since ShellFixture never renders.
        String rendered = TextRenderer.render(fixture.lastOutcome(),
                new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH)).orElseThrow();
        assertThat(rendered).contains("bogus").contains("table.max-width");
    }
}
