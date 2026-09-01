package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/list-working-memory.feature} (US-20, task T7).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} and {@code "the shell prints
 * {string}"} steps, {@code DeclareFactTypesSteps}' {@code "a type {string} has already
 * been declared:"} step, and - for the logical-insert amendment below - {@code
 * DefineRulesSteps}' {@code "a rule {string} already exists:"} step - none of those are this
 * story's own concern to re-implement.
 *
 * <p>Written after {@code Shell} already dispatches {@code /facts} for real (US-20 tasks
 * T2–T6): the same deviation from P-2's own "written first" discipline that {@code
 * InsertFactsSteps} already names for {@code /insert}, and for the same reason. What still
 * holds is that every scenario below was watched failing - undefined, for every step this
 * class defines - before this class existed, and run and seen to pass against the real
 * implementation afterwards, not merely written and assumed correct.
 */
public class FactsSteps {

    private final ShellFixture fixture;

    public FactsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("every live fact is listed with its handle id, type and field values")
    public void everyLiveFactIsListedWithItsHandleIdTypeAndFieldValues() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class, listed -> {
            assertThat(listed.rows()).extracting(Outcome.FactRow::handleId).containsExactly(1, 2);
            assertThat(listed.rows()).extracting(Outcome.FactRow::typeName).containsExactly("Person", "Person");
            assertThat(listed.rows().get(0).fields()).containsExactly(
                    new Outcome.FieldValue("name", "\"Ann\""),
                    new Outcome.FieldValue("age", "30"));
        });
    }

    @Then("the total count is printed")
    public void theTotalCountIsPrinted() {
        Outcome.FactsListed listed = (Outcome.FactsListed) fixture.lastOutcome();
        assertThat(rendered()).endsWith(listed.rows().size() + " fact(s)");
    }

    @Then("only Person facts are listed")
    public void onlyPersonFactsAreListed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).extracting(Outcome.FactRow::typeName)
                        .containsExactly("Person"));
    }

    @Then("the shell reports an error naming the unknown type")
    public void theShellReportsAnErrorNamingTheUnknownType() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("Ghost"));
    }

    @Then("only the matching fact is listed")
    public void onlyTheMatchingFactIsListed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class, listed -> {
            assertThat(listed.rows()).hasSize(1);
            assertThat(listed.rows().getFirst().fields()).containsExactly(
                    new Outcome.FieldValue("name", "\"Ann\""),
                    new Outcome.FieldValue("age", "12"));
        });
    }

    @Then("every field of that fact is shown, one per line, with declared types")
    public void everyFieldOfThatFactIsShownOnePerLineWithDeclaredTypes() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactInspected.class,
                inspected -> assertThat(inspected.fields()).containsExactly(
                        new Outcome.FactField("name", "String", "\"Ann\""),
                        new Outcome.FactField("age", "int", "30")));
    }

    @Then("the fact is also shown in the notation \\/insert and \\/update accept")
    public void theFactIsAlsoShownInTheNotationInsertAndUpdateAccept() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactInspected.class);
        assertThat(rendered().lines().toList()).last().isEqualTo("Person(name=\"Ann\", age=30)");
    }

    /**
     * {@code /update $1 <value>} being a no-op cannot be driven yet ({@code /update} does not
     * exist until US-17). Verified instead, per US-20 task T6's own note, by pasting the same
     * pasteable text into a second {@code /insert} and confirming it constructs an equivalent
     * fact - the {@code /update} half is left as a forward reference, not tested here.
     */
    @Then("that text fed back into \\/insert adds an equivalent fact")
    public void thatTextFedBackIntoInsertAddsAnEquivalentFact() {
        String pasteBack = rendered().lines().toList().getLast();

        fixture.submit("/insert " + pasteBack);

        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Inserted.class, inserted -> {
            assertThat(inserted.handleId()).isEqualTo(2);
            assertThat(inserted.typeName()).isEqualTo("Person");
            assertThat(inserted.fields()).containsExactly(
                    new Outcome.FieldValue("name", "\"Ann\""),
                    new Outcome.FieldValue("age", "30"));
        });
    }

    @Then("the shell reports that no such fact exists")
    public void theShellReportsThatNoSuchFactExists() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("$99"));
    }

    @Then("the logically-inserted fact is listed, with a handle id of its own")
    public void theLogicallyInsertedFactIsListedWithAHandleIdOfItsOwn() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class, listed -> {
            assertThat(listed.rows()).extracting(Outcome.FactRow::typeName).contains("Adult");
            assertThat(listed.rows()).extracting(Outcome.FactRow::handleId)
                    .as("ids stay unique even for a handle the registry did not create")
                    .doesNotHaveDuplicates();
        });
    }

    private String rendered() {
        return TextRenderer.render(fixture.lastOutcome(), new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH)).orElseThrow();
    }
}
