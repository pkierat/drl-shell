package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/update-facts.feature} (US-17, task T6).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} and {@code "the shell prints
 * {string}"} steps, and {@code DeclareFactTypesSteps}' {@code "a type {string} has already
 * been declared:"} step — none of those are this story's own concern to re-implement, the
 * same reuse discipline {@code DeleteFactsSteps}'s own header already documents.
 *
 * <p>Written after {@code Shell} already dispatches {@code /update} for real (US-17 tasks
 * T2–T5) — the same deviation from P-2's "written first" discipline {@code InsertFactsSteps}
 * already names, and for the same reason. What still holds: every scenario below was watched
 * failing — undefined, for every step this class defines — before this class existed, and run
 * and seen to pass against the real implementation afterwards.
 */
public class UpdateFactsSteps {

    private final ShellFixture fixture;

    public UpdateFactsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("the object behind handle $1 is replaced and the engine is notified")
    public void theObjectBehindHandleIsReplacedAndTheEngineIsNotified() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactReplaced.class,
                replaced -> assertThat(replaced.handleId()).isEqualTo(1));
        assertThat(fixture.factCount())
                .as("a genuine modification, not a retraction plus a re-insertion")
                .isEqualTo(1);
    }

    @Then("the replacement succeeds exactly as it does for a mutable type")
    public void theReplacementSucceedsExactlyAsItDoesForAMutableType() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactReplaced.class);
        assertThat(fixture.factCount()).isEqualTo(1);
    }

    @Then("the echo shows the dropped field as null")
    public void theEchoShowsTheDroppedFieldAsNull() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactReplaced.class,
                replaced -> assertThat(replaced.fields())
                        .contains(new Outcome.FieldValue("name", "null")));
    }

    @Then("the shell reports a no-op")
    public void theShellReportsANoOp() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.NoOp.class);
    }

    @Then("the engine is not notified")
    public void theEngineIsNotNotified() {
        assertThat(fixture.factCount())
                .as("a no-op update must not have changed working memory")
                .isEqualTo(1);
    }

    @Then("an error states that an update may not change a fact's type")
    public void anErrorStatesThatAnUpdateMayNotChangeAFactsType() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement()
                        .satisfies(d -> assertThat(d.message())
                                .contains("may not change a fact's type")));
    }

    @Then("suggests \\/delete followed by \\/insert")
    public void suggestsDeleteFollowedByInsert() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement()
                        .satisfies(d -> assertThat(d.message()).contains("/delete").contains("/insert")));
    }

    @Then("nothing changes")
    public void nothingChanges() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
    }

    /**
     * The "or has been retracted" half of US-17's own "Reject an unknown handle" scenario, which
     * the parameterless step below could not express: it pins {@code $99} literally, and this
     * case is about {@code $1} — an id that <em>was</em> assigned, whose fact a rule's own
     * consequence then deleted. Same message, different cause; a separate step rather than a
     * loosened one, so the original scenario keeps asserting exactly what it always did.
     */
    @Then("an error states that handle {string} is unknown or has been retracted")
    public void anErrorStatesThatHandleIsUnknownOrHasBeenRetracted(String token) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement()
                        .satisfies(d -> assertThat(d.message())
                                .contains(token)
                                .contains("unknown or has been retracted")));
    }

    @Then("an error states that the handle is unknown or has been retracted")
    public void anErrorStatesThatTheHandleIsUnknownOrHasBeenRetracted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement()
                        .satisfies(d -> assertThat(d.message())
                                .contains("$99")
                                .contains("unknown or has been retracted")));
    }

    @Then("a located error is reported")
    public void aLocatedErrorIsReported() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
    }

    @Then("the existing fact is left untouched")
    public void theExistingFactIsLeftUntouched() {
        fixture.submit("/facts $1");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactInspected.class,
                inspected -> assertThat(inspected.fields()).anySatisfy(
                        field -> assertThat(field.value()).isEqualTo("30")));
    }
}
