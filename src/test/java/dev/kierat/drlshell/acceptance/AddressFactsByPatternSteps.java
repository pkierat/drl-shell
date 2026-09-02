package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/address-facts-by-pattern.feature} (US-19, task T6).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step and {@code
 * DeclareFactTypesSteps}'s declaration step - the same reuse discipline every prior story's
 * steps class in this milestone already documents.
 *
 * <p>Written after {@code Shell} already dispatches pattern addressing for real (US-19 tasks
 * T2–T5) - the same deviation from P-2's "written first" discipline every prior acceptance
 * suite in this milestone already names. What still holds: every scenario below was watched
 * failing - undefined, for every step this class defines - before this class existed, and run
 * and seen to pass against the real implementation afterwards.
 */
public class AddressFactsByPatternSteps {

    private final ShellFixture fixture;

    public AddressFactsByPatternSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("that fact is retracted and its id is reported")
    public void thatFactIsRetractedAndItsIdIsReported() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Retracted.class,
                retracted -> assertThat(retracted.handleId()).isEqualTo(1));
        assertThat(fixture.factCount()).isZero();
    }

    @Then("the matched fact is replaced by the new value, as in US-17")
    public void theMatchedFactIsReplacedByTheNewValueAsInUs17() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactReplaced.class,
                replaced -> assertThat(replaced.handleId()).isEqualTo(1));
    }

    @Then("the changed fields are reported")
    public void theChangedFieldsAreReported() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactReplaced.class,
                replaced -> assertThat(replaced.fields()).containsExactly(
                        new Outcome.FieldValue("name", "\"Ann\""),
                        new Outcome.FieldValue("age", "31")));
    }

    @Then("the engine is notified")
    public void theEngineIsNotified() {
        // The object behind the handle genuinely changed - session.update was called, not
        // skipped as a no-op; already proven by the previous step's own field assertion
        // (age is 31, not 30), the same evidence US-17's own equivalent step uses.
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactReplaced.class);
    }

    @Then("the shell refuses to act")
    public void theShellRefusesToAct() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
    }

    @Then("it lists the matching ids and suggests --all")
    public void itListsTheMatchingIdsAndSuggestsAll() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement().satisfies(d -> {
                    assertThat(d.message()).contains("$1").contains("$2");
                    assertThat(d.message()).contains("--all");
                }));
    }

    @Then("working memory is unchanged")
    public void workingMemoryIsUnchanged() {
        assertThat(fixture.factCount()).isEqualTo(3);
    }

    @Then("every matching fact is retracted and the count is reported")
    public void everyMatchingFactIsRetractedAndTheCountIsReported() {
        // post-M9 review T10: workingMemoryFullyCleared is false - a scoped /delete --all
        // <pattern> retraction, not a claim that working memory is empty.
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.AllRetracted(2, false));
        assertThat(fixture.factCount())
                .as("only the two under-18 matches are gone; Cid (20) survives")
                .isEqualTo(1);
    }

    @Then("the shell reports zero matches as a warning, not an error")
    public void theShellReportsZeroMatchesAsAWarningNotAnError() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.NoOp.class);
    }

    @Then("working memory is still empty")
    public void workingMemoryIsStillEmpty() {
        assertThat(fixture.factCount()).isZero();
    }
}
