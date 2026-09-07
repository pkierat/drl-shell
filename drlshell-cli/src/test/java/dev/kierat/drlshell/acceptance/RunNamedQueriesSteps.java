package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/run-named-queries.feature}.
 *
 * <p>Reuses {@code DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} and
 * {@code "I enter a complete {string} block:"} steps, and {@code InsertFactsSteps}'
 * {@code "I type {string}"} step - none is this story's own concern to redefine.
 *
 * <p>Written after {@code QueryCommand} already dispatches a named invocation for real: the same
 * deviation from the "written first" discipline {@code QueryFactsSteps} and
 * {@code DefineNamedQueriesSteps} already name, and for the same reason. What still holds is that
 * every scenario here was watched failing - undefined, for every step this class defines - before
 * this class existed (confirmed directly: 8 scenarios, all failing with
 * {@code UndefinedStepException}, every other feature in the suite unaffected), and run and seen to
 * pass against the real implementation afterward, not merely written and assumed correct.
 */
public class RunNamedQueriesSteps {

    private final ShellFixture fixture;

    public RunNamedQueriesSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("the query runs against current working memory")
    public void theQueryRunsAgainstCurrentWorkingMemory() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.QueryResult.class);
    }

    @Then("results are shown as a table with one column per bound declaration")
    public void resultsAreShownAsATableWithOneColumnPerBoundDeclaration() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class, result -> {
            assertThat(result.columns())
                    .as("minAge was bound to a real value, not a hole - noise, not a column")
                    .containsExactly("$p");
            assertThat(result.rows()).hasSize(1);
            assertThat(result.rows().get(0).cells())
                    .containsExactly(new Outcome.FieldValue("$p", "Person(name=\"Anna\", age=31)"));
        });
    }

    @Then("the row count is printed")
    public void theRowCountIsPrinted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class,
                result -> assertThat(result.rows()).hasSize(1));
    }

    @Then("the query runs")
    public void theQueryRuns() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class,
                result -> assertThat(result.rows()).hasSize(1));
    }

    @Then("it is treated as an output position and appears as a result column")
    public void itIsTreatedAsAnOutputPositionAndAppearsAsAResultColumn() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class, result -> {
            assertThat(result.columns())
                    .as("the hole parameter is a column, the bound one (\"label\") is not")
                    .containsExactly("lo", "$p");
            assertThat(result.rows()).hasSize(1);
            assertThat(result.rows().get(0).cells()).contains(new Outcome.FieldValue("lo", "40"));
        });
    }

    @Then("an error states the expected signature")
    public void anErrorStatesTheExpectedSignature() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class, rejected -> {
            assertThat(rejected.diagnostics()).singleElement().satisfies(d ->
                    assertThat(d.message()).contains("adults").contains("(int minAge)"));
        });
    }

    @Then("no query is run")
    public void noQueryIsRun() {
        // nothing here could touch working memory regardless (the "Queries never mutate"
        // scenario already proves that for a query that *does* run) - this step's own job is
        // only the shape of the rejection.
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
    }

    @Then("working memory is unchanged and no rule fires")
    public void workingMemoryIsUnchangedAndNoRuleFires() {
        long before = fixture.shell().ruleBase().session().getFactCount();
        assertThat(before).isEqualTo(1);
        assertThat(fixture.shell().ruleBase().session().fireAllRules())
                .as("a named query never inserts, deletes or updates - nothing for /fire to do")
                .isZero();
        assertThat(fixture.shell().ruleBase().session().getFactCount()).isEqualTo(before);
    }
}
