package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/insert-facts.feature}.
 *
 * <p>Reuses {@link DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"}
 * step - declaring a type is not this story's own concern to re-implement.
 *
 * <p>Written after {@code Shell} already dispatches {@code /insert} for real: the discipline asks
 * for this feature to have been written first and watched fail before any of those tasks existed,
 * which did not happen here - a deviation from this project's own practice, named rather than left
 * silent. What still holds is that every scenario below was run and seen to pass against the real
 * implementation, not merely written and assumed correct.
 */
public class InsertFactsSteps {

    private static final TextRenderer.Options RENDERED =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    private final ShellFixture fixture;

    public InsertFactsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @When("I type {string}")
    public void iTypeInline(String command) {
        fixture.submit(command);
    }

    @When("I type:")
    public void iTypeLong(String command) {
        fixture.submit(command);
    }

    @Then("the fact is constructed and inserted into working memory")
    public void theFactIsConstructedAndInsertedIntoWorkingMemory() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Inserted.class);
        assertThat(fixture.factCount()).isEqualTo(1);
    }

    @Then("the shell prints the assigned fact handle id and a summary of the fact")
    public void theShellPrintsTheAssignedFactHandleIdAndASummaryOfTheFact() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Inserted.class, inserted -> {
            assertThat(inserted.handleId()).isEqualTo(1);
            assertThat(inserted.fields()).isNotEmpty();
        });
    }

    @Then("no rules fire yet")
    public void noRulesFireYet() {
        assertThat(fixture.factCount())
                .as("the fact is in working memory, untouched by any consequence - /insert "
                        + "never calls fireAllRules - firing is /fire's job")
                .isEqualTo(1);
    }

    @Then("the expression is evaluated and the resulting object is inserted")
    public void theExpressionIsEvaluatedAndTheResultingObjectIsInserted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Inserted.class,
                inserted -> assertThat(inserted.typeName()).isEqualTo("Person"));
    }

    @Then("the same holds for any expression yielding an object, so that builder-built and "
            + "factory-built values work without special support")
    public void theSameHoldsForAnyExpressionYieldingAnObject() {
        assertThat(fixture.lastOutcome())
                .as("java.util.List.of(...) is not a declared type at all - proving the claim "
                        + "is not narrower in practice than the story states")
                .isInstanceOf(Outcome.Inserted.class);
    }

    @Given("no type has been declared in the session")
    public void noTypeHasBeenDeclaredInTheSession() {
        assertThat(fixture.shell().ruleBase().kiePackage().map(pkg -> pkg.getFactTypes().size()).orElse(0))
                .as("the scenario is about a session with nothing declared")
                .isZero();
    }

    @Then("the expression is evaluated and the resulting object is inserted as an {string}")
    public void theExpressionIsEvaluatedAndInsertedAs(String typeName) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Inserted.class,
                inserted -> assertThat(inserted.typeName()).isEqualTo(typeName));
    }

    @Then("the fact is listed by \\/facts")
    public void theFactIsListedByFacts() {
        fixture.submit("/facts");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).extracting(Outcome.FactRow::typeName)
                        .containsExactly("Order"));
    }

    @Then("{string} replaces it, evaluated the same way")
    public void replacesItEvaluatedTheSameWay(String command) {
        fixture.submit(command);
        assertThat(fixture.lastOutcome()).isNotInstanceOf(Outcome.Rejected.class);
        assertThat(fixture.factCount()).isEqualTo(1);
    }

    @Then("the inserted Order's total is {int}")
    public void theInsertedOrdersTotalIs(int total) throws ReflectiveOperationException {
        Object order = fixture.shell().ruleBase().session().getObjects().iterator().next();
        assertThat(order.getClass().getMethod("getTotal").invoke(order)).isEqualTo(total);
    }

    @Then("{string} is rejected naming {string} and {string}, and nothing more is inserted")
    public void isRejectedNamingTypeAndField(String command, String typeName, String field) {
        long before = fixture.factCount();
        fixture.submit(command);
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics().getFirst().message())
                        .contains(typeName).contains(field));
        assertThat(fixture.factCount()).isEqualTo(before);
    }

    @Then("the shell prints {string}")
    public void theShellPrintsSomewhere(String expected) {
        assertThat(TextRenderer.render(fixture.lastOutcome(), RENDERED).orElseThrow()).contains(expected);
    }

    @Then("{string} prints {string}")
    public void commandPrints(String command, String expected) {
        fixture.submit(command);
        theShellPrintsSomewhere(expected);
    }

    @Then("{string} is printed without fields")
    public void isPrintedWithoutFields(String command) {
        fixture.submit(command);
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Inserted.class,
                inserted -> assertThat(inserted.fields()).isEmpty());
    }

    @Then("a value written as named fields is read as an assignment list")
    public void aValueWrittenAsNamedFieldsIsReadAsAnAssignmentList() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Inserted.class,
                inserted -> assertThat(inserted.typeName()).isEqualTo("Person"));
    }

    @Then("anything else in a value position is read as a Java expression")
    public void anythingElseInAValuePositionIsReadAsAJavaExpression() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Inserted.class);
    }

    @Then("a bare constructor call is an error suggesting:")
    public void aBareConstructorCallIsAnErrorSuggesting(String suggestion) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement()
                        .satisfies(d -> assertThat(d.message()).contains(suggestion)));
    }

    @Then("the shell prints:")
    public void theShellPrints(String expected) {
        String rendered = TextRenderer.render(fixture.lastOutcome(), new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH))
                .orElseThrow();
        assertThat(rendered).isEqualTo(expected);
    }

    @Then("both facts are inserted and both ids are printed")
    public void bothFactsAreInsertedAndBothIdsArePrinted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.InsertedMany.class,
                many -> assertThat(many.inserted()).extracting(Outcome.Inserted::handleId)
                        .containsExactly(1, 2));
        assertThat(fixture.factCount()).isEqualTo(2);
    }

    @Then("an error names the type")
    public void anErrorNamesTheType() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement()
                        .satisfies(d -> assertThat(d.message()).contains("Ghost")));
    }

    @Then("an error names the field")
    public void anErrorNamesTheField() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement()
                        .satisfies(d -> assertThat(d.message()).contains("Person").contains("nickname")));
    }

    @Then("an error names the field whose value is invalid")
    public void anErrorNamesTheFieldWhoseValueIsInvalid() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).singleElement()
                        .satisfies(d -> assertThat(d.message()).contains("age")));
    }

    @Then("nothing is inserted")
    public void nothingIsInserted() {
        assertThat(fixture.factCount()).isZero();
    }

    @Then("no fact handle id is consumed")
    public void noFactHandleIdIsConsumed() {
        if (fixture.shell().ruleBase().factType("Person").orElse(null) == null) {
            fixture.submit("""
                    declare Person
                        name : String
                        age  : int
                    end
                    """);
        }
        fixture.submit("/insert Person(name = \"Zoe\", age = 1)");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Inserted.class,
                inserted -> assertThat(inserted.handleId())
                        .as("the earlier rejected insert must not have consumed $1")
                        .isEqualTo(1));
    }
}
