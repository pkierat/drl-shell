package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/redefine-fact-type.feature} .
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step, {@code
 * DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} and
 * {@code "I declare {string} again:"} steps, and {@code DefineRulesSteps}' {@code "a rule {string}
 * already exists:"} step - none of those are this story's own concern to re-implement, the same
 * reuse discipline every prior story in this milestone's steps already documents.
 *
 * <p>The "broken redefinition" scenario's own steps were watched failing against the pre-retirement
 * production code for the intended reason - a new assertion on the unchanged fact count failed,
 * since that code retracted unconditionally - before {@code RuleBase.probeReplacement} existed to
 * make the new scenario true. Every other scenario here predates that change and was watched
 * failing - undefined - before this class existed, per the story's original wording.
 *
 * <p>The two steps for a type the author did not change serve the scenario of that name, which
 * now lives in {@code keep-facts-across-a-redefinition.feature}; the steps for "The two builds
 * disagree" are in {@link KeepFactsAcrossARedefinitionSteps}.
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

    @Then("only the {string} fact is retracted and listed")
    public void onlyTheFactIsRetractedAndListed(String typeName) {
        // The fact kept live wraps the redefinition in the refresh report.
        Outcome outcome = fixture.lastOutcome() instanceof Outcome.WorkingMemoryRefreshed refreshed
                ? refreshed.inner()
                : fixture.lastOutcome();
        assertThat(outcome).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.retracted())
                        .extracting(Outcome.FactRow::typeName)
                        .containsExactly(typeName));
        assertThat(rendered()).contains("a type change invalidates them");
    }

    @Then("the {string} fact is still in working memory, with its values and its id")
    public void theFactIsStillInWorkingMemory(String typeName) {
        fixture.submit("/facts");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).singleElement().satisfies(row -> {
                    assertThat(row.typeName()).isEqualTo(typeName);
                    assertThat(row.handleId()).isEqualTo(2);
                    assertThat(row.fields()).containsExactly(new Outcome.FieldValue("total", "9.99"));
                }));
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
        assertThat(fixture.lastOutcome()).isExactlyInstanceOf(Outcome.Rejected.class);
        assertThat(fixture.shell().ruleBase().factType("Person").orElse(null).getFields()).extracting("name")
                .as("the previous, two-field Person definition, not the broken one")
                .containsExactly("name", "age");
    }

    @Then("every fact of every declared type is still in working memory")
    public void everyFactOfEveryDeclaredTypeIsStillInWorkingMemory() {
        assertThat(fixture.factCount())
                .as("Person's and Order's facts both survive - nothing was retracted")
                .isEqualTo(2);
    }

    @Then("each is still readable through its handle and still matched by the rules")
    public void eachIsStillReadableThroughItsHandleAndStillMatchedByTheRules() {
        fixture.submit("/facts");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows())
                        .extracting(Outcome.FactRow::typeName)
                        .containsExactlyInAnyOrder("Person", "Order"));

        fixture.submit("/fire");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.total())
                        .as("Ann still matches the rule that was already in force")
                        .isEqualTo(1));
    }

    @Then("the error is the ordinary compilation diagnostic, with nothing said about lost facts")
    public void theErrorIsTheOrdinaryCompilationDiagnosticWithNothingSaidAboutLostFacts() {
        Outcome.Rejected rejected = fixture.lastOutcomeOfType(Outcome.Rejected.class);
        assertThat(rejected.diagnostics()).isNotEmpty();
        String rendered = TextRenderer.render(rejected,
                new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH)).orElseThrow();
        assertThat(rendered)
                .as("the ordinary no-corruption promise, genuinely true here since nothing was retracted")
                .contains("Rule base and working memory unchanged")
                .doesNotContain("Retracted")
                .doesNotContain("could not be restored");
    }

    private String rendered() {
        return TextRenderer.render(fixture.lastOutcome(),
                new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH)).orElseThrow();
    }
}
