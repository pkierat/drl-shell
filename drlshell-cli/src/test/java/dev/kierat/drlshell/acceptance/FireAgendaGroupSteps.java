package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/fire-a-single-agenda-group.feature}.
 *
 * <p>Reuses {@code DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"}
 * step, {@code DefineRulesSteps}' {@code "a rule {string} already exists:"} step, and {@code
 * InsertFactsSteps}' {@code "I type {string}"} step - none of those are this story's own
 * concern to re-implement.
 */
public class FireAgendaGroupSteps {

    private final ShellFixture fixture;

    public FireAgendaGroupSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("only rules in agenda group {string} fire")
    public void onlyRulesInAgendaGroupFire(String group) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.AgendaGroupFired.class, fired -> {
            assertThat(fired.group()).isEqualTo(group);
            assertThat(fired.byRule()).extracting(Outcome.RuleFiring::ruleName).containsExactly(group);
        });
    }

    @Then("the shell reports which group was focused and what fired")
    public void theShellReportsWhichGroupWasFocusedAndWhatFired() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.AgendaGroupFired.class,
                fired -> assertThat(fired.total()).isEqualTo(1));
    }

    @Then("the ungrouped rule {string} is left unfired")
    public void theUngroupedRuleIsLeftUnfired(String ruleName) {
        // proven the same way "nothing fires" proves a refusal touched
        // nothing - a follow-up, unbounded /fire still finds the ungrouped rule's own
        // activation genuinely pending, never silently fired alongside the focused group and
        // never silently destroyed by whatever mechanism kept it from firing above.
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class, fired -> {
            assertThat(fired.total()).isEqualTo(1);
            assertThat(fired.byRule()).extracting(Outcome.RuleFiring::ruleName).containsExactly(ruleName);
        });
    }

    @Then("pending activations are listed, grouped by agenda group, in firing order")
    public void pendingActivationsAreListedGroupedByAgendaGroupInFiringOrder() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.AgendaListed.class, listed -> {
            assertThat(listed.groups()).hasSize(1);
            assertThat(listed.groups().get(0).group()).isEqualTo("MAIN");
        });
    }

    @Then("each entry shows the rule name and the facts it matched")
    public void eachEntryShowsTheRuleNameAndTheFactsItMatched() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.AgendaListed.class, listed -> {
            Outcome.PendingActivation activation = listed.groups().get(0).activations().get(0);
            assertThat(activation.ruleName()).isEqualTo("adult");
            assertThat(activation.matchedFacts()).singleElement().satisfies(
                    fact -> assertThat(fact).contains("Ann"));
        });
    }

    @Then("a warning states that the group has no rules")
    public void aWarningStatesThatTheGroupHasNoRules() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("nosuchgroup"));
    }

    @Then("nothing fires")
    public void nothingFires() {
        // The refusal above never touched focus or fired anything (fixture.lastOutcome() is
        // the NoOp itself, not a RulesFired) - confirmed here by proving the default group's
        // own eligible activation is still there, untouched, for a follow-up /fire to consume.
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).isEqualTo(1));
    }

    @Then("the per-rule report lists them in the order they actually fired")
    public void thePerRuleReportListsThemInTheOrderTheyActuallyFired() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.byRule()).extracting(Outcome.RuleFiring::ruleName)
                        .as("\"high\" (salience 10) fires before \"low\" (salience 1)")
                        .containsExactly("high", "low"));
    }

    @Then("the global {string} is listed with the value {string}")
    public void theGlobalIsListedWithTheValue(String name, String value) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.GlobalsListed.class,
                listed -> assertThat(listed.rows()).filteredOn(row -> row.name().equals(name))
                        .singleElement().satisfies(row -> assertThat(row.renderedValue()).isEqualTo(value)));
    }
}
