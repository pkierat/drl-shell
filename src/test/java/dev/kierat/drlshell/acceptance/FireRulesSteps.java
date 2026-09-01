package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.kie.api.definition.type.FactType;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/fire-rules.feature} (US-21, task T7).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} and {@code "the shell prints
 * {string}"} steps, {@code DeclareFactTypesSteps}' {@code "a type {string} has already been
 * declared:"} step, and {@code DefineRulesSteps}' {@code "a rule {string} already exists:"}
 * step - none of those are this story's own concern to re-implement.
 *
 * <p>Written after {@code Shell} already dispatches {@code /fire} for real (US-21 tasks
 * T2–T6): the same deviation from P-2's own "written first" discipline that {@code
 * InsertFactsSteps} and {@code FactsSteps} already name, and for the same reason. What still
 * holds is that every scenario here was watched failing - undefined, for every step this class
 * defines - before this class existed, and run and seen to pass against the real
 * implementation afterwards, not merely written and assumed correct.
 */
public class FireRulesSteps {

    private final ShellFixture fixture;

    public FireRulesSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @When("I type {string} with no eligible activations")
    public void iTypeWithNoEligibleActivations(String command) {
        fixture.submit(command);
    }

    @Then("fireAllRules is called on the session")
    public void fireAllRulesIsCalledOnTheSession() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.RulesFired.class);
    }

    @Then("the number of activations fired is reported, with a per-rule breakdown")
    public void theNumberOfActivationsFiredIsReportedWithAPerRuleBreakdown() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class, fired -> {
            assertThat(fired.total()).isGreaterThan(0);
            assertThat(fired.byRule()).isNotEmpty();
            assertThat(fired.byRule().stream().mapToInt(Outcome.RuleFiring::count).sum())
                    .as("total is the real fired count, never re-derived from byRule.size() alone")
                    .isEqualTo(fired.total());
        });
    }

    /**
     * US-36 (M7): a consequence's own output no longer leaks straight to the real terminal
     * outside this shell's own control (found building that story) - it is captured into the
     * {@code Outcome} itself and reaches the terminal only through {@code TextRenderer}'s own
     * rendering, framed and marked as its own channel. This asserts the same claim the
     * scenario's own wording makes ("appears in the terminal"), against the layer that is
     * actually true of now: what a real driver would print, not a raw, unmediated capture of
     * {@code System.out}.
     */
    @Then("any output produced by consequences appears in the terminal")
    public void anyOutputProducedByConsequencesAppearsInTheTerminal() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.consequenceOutput()).contains("Anna is an adult"));
    }

    @Then("at most {int} activations fire")
    public void atMostActivationsFire(int max) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total()).isLessThanOrEqualTo(max));
    }

    @Then("the shell states whether the limit was reached and activations remain")
    public void theShellStatesWhetherTheLimitWasReachedAndActivationsRemain() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.limitReached())
                        .as("the requested bound (1) was reached with 2 activations eligible")
                        .isTrue());
    }

    @Then("the remaining activation fires, proving nothing was silently lost")
    public void theRemainingActivationFiresProvingNothingWasSilentlyLost() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class, fired -> {
            assertThat(fired.total()).isEqualTo(1);
            assertThat(fired.limitReached()).isFalse();
        });
    }

    @Then("the rule name and the exception message are reported")
    public void theRuleNameAndTheExceptionMessageAreReported() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FireFailed.class, failed -> {
            assertThat(failed.ruleName()).isEqualTo("boom");
            assertThat(failed.message()).isEqualTo("kaboom");
        });
    }

    @Then("the facts already modified by earlier activations keep their state")
    public void theFactsAlreadyModifiedByEarlierActivationsKeepTheirState() {
        FactType counterType = fixture.shell().factType("Counter");
        Object counter = fixture.shell().session().getObjects().stream()
                .filter(counterType.getFactClass()::isInstance)
                .findFirst()
                .orElseThrow();
        assertThat(counterType.get(counter, "value"))
                .as("\"increment\" fired before \"boom\" threw, and its own modify() must survive")
                .isEqualTo(1);
    }

    @Then("the session remains usable")
    public void theSessionRemainsUsable() {
        fixture.submit("/fire");
        assertThat(fixture.lastOutcome())
                .as("a follow-up command succeeds in the same session, after the earlier throw")
                .isInstanceOf(Outcome.RulesFired.class);
    }

    @Then("{string} fires exactly {int} time")
    public void ruleFiresExactlyNTime(String ruleName, int times) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.byRule()).containsExactly(new Outcome.RuleFiring(ruleName, times)));
    }
}
