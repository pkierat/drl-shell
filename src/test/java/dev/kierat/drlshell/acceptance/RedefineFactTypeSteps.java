package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/redefine-fact-type.feature} (US-14, task T5).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step, {@code
 * DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} and
 * {@code "I declare {string} again:"} steps — none of those are this story's own concern to
 * re-implement, the same reuse discipline every prior story in this milestone's steps already
 * documents.
 *
 * <p>Written after {@code Shell} already dispatches the retraction for real (US-14 tasks
 * T2–T4) — the same deviation from P-2's "written first" discipline every prior acceptance
 * suite in this milestone already names, and for the same reason. What still holds: every
 * scenario below was watched failing — undefined, for every step this class defines — before
 * this class existed, and run and seen to pass against the real implementation afterwards.
 */
public class RedefineFactTypeSteps {

    private final ShellFixture fixture;

    public RedefineFactTypeSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("every fact of that type is retracted and listed for re-insertion")
    public void everyFactOfThatTypeIsRetractedAndListedForReInsertion() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.retracted())
                        .extracting(Outcome.FactRow::typeName)
                        .containsExactly("Person", "Person"));
        assertThat(fixture.factCount()).isZero();
    }

    @Then("the shell states that a type change invalidates facts of that type")
    public void theShellStatesThatATypeChangeInvalidatesFactsOfThatType() {
        assertThat(rendered()).contains("a type change invalidates them");
    }

    @Then("the session stays consistent with the new definition")
    public void theSessionStaysConsistentWithTheNewDefinition() {
        fixture.submit("/insert Person(name = \"Cid\", age = 40, email = \"c@x\")");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Inserted.class);
    }

    @Then("facts of both types are retracted and listed")
    public void factsOfBothTypesAreRetractedAndListed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.retracted())
                        .extracting(Outcome.FactRow::typeName)
                        .containsExactlyInAnyOrder("Person", "Order"));
        assertThat(fixture.factCount()).isZero();
    }

    @Then("the shell states that a type change invalidates them, the same wording either type uses")
    public void theShellStatesThatATypeChangeInvalidatesThemTheSameWordingEitherTypeUses() {
        assertThat(rendered()).contains("a type change invalidates them");
    }

    @Then("the retracted value shows only the fields I originally gave it, none defaulted")
    public void theRetractedValueShowsOnlyTheFieldsIOriginallyGaveIt() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.retracted()).singleElement().satisfies(
                        row -> assertThat(row.fields()).containsExactly(
                                new Outcome.FieldValue("name", "\"Ann\""),
                                new Outcome.FieldValue("age", "30"))));
    }

    @Then("the redefinition is rejected and the previous Person definition remains in force")
    public void theRedefinitionIsRejectedAndThePreviousPersonDefinitionRemainsInForce() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypeRedefinitionFailed.class,
                failed -> assertThat(failed.name()).isEqualTo("Person"));
        assertThat(fixture.shell().factType("Person").getFields()).extracting("name")
                .as("the previous, two-field Person definition, not the broken one")
                .containsExactly("name", "age");
    }

    @Then("the facts of that type are retracted anyway, and listed for re-insertion")
    public void theFactsOfThatTypeAreRetractedAnywayAndListedForReInsertion() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypeRedefinitionFailed.class,
                failed -> assertThat(failed.retracted()).singleElement().satisfies(
                        row -> assertThat(row.fields()).contains(new Outcome.FieldValue("name", "\"Ann\""))));
        assertThat(fixture.factCount()).isZero();
    }

    @Then("the shell states plainly that this command could not fully honor its usual "
            + "guarantee that a rejected snippet leaves working memory untouched")
    // NOTE: the annotation text is a Java string concatenation for readability only — the
    // effective Cucumber expression is one line, matching the feature file's own one-line
    // step (Cucumber does not support the story's own free-text line continuation).
    public void theShellStatesPlainlyThatThisCommandCouldNotFullyHonorItsUsualGuarantee() {
        assertThat(rendered()).contains("could not be restored").contains("remains in force");
        assertThat(rendered())
                .as("must not claim the ordinary P-6 promise a plain Rejected makes, since "
                        + "here it did not hold")
                .doesNotContain("Rule base and working memory unchanged");
    }

    private String rendered() {
        return TextRenderer.render(fixture.lastOutcome(),
                new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH)).orElseThrow();
    }
}
