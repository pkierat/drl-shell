package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/query-result-tables.feature} (US-25, task T7).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step and {@code
 * DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} step - neither
 * is this story's own concern to re-implement.
 *
 * <p>Exact rendered text is checked here only where the scenario itself is about rendered
 * text (empty-result wording, the ellipsis, the vertical block) - the same boundary {@code
 * InsertFactsSteps#theShellPrints} already established. Everything else asserts on {@code
 * Outcome.QueryResult}'s structured fields, the same split {@code QueryFactsSteps} (US-24)
 * already used.
 *
 * <p>Written after {@code Shell} already dispatches {@code /query}'s {@code --wrap}/{@code
 * --vertical} flags for real (US-25 tasks T3-T6): the same deviation from P-2's own "written
 * first" discipline that every prior acceptance-suite class in this milestone already names,
 * and for the same reason. What still holds is that every scenario here was watched failing -
 * undefined, for every step this class defines - before this class existed, and run and seen
 * to pass against the real implementation afterwards, not merely written and assumed correct.
 */
public class QueryResultTableSteps {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    private final ShellFixture fixture;
    private Outcome firstRun;
    private Outcome secondRun;

    public QueryResultTableSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("columns are aligned, headed by the bound variable names, in declaration order")
    public void columnsAreAlignedHeadedByTheBoundVariableNames() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class,
                result -> assertThat(result.columns()).containsExactly("$n", "$a"));
    }

    @Then("values are rendered compactly, strings quoted and nulls shown as {string}")
    public void valuesAreRenderedCompactlyStringsQuotedAndNullsShownAs(String nullLiteral) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class, result -> {
            assertThat(result.rows()).hasSize(2);
            assertThat(result.rows()).extracting(row -> row.cells().get(0).value())
                    .as("the omitted-name fact renders the literal text \"%s\", the string-typed "
                            + "fact renders quoted", nullLiteral)
                    .containsExactlyInAnyOrder(nullLiteral, "\"Ann\"");
        });
    }

    @Then("the shell prints {string} and the column headers, and no table body")
    public void theShellPrintsAndTheColumnHeadersAndNoTableBody(String footer) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class,
                result -> assertThat(result.rows()).isEmpty());

        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered.lines().toList())
                .as("exactly one header line, then the footer - no data row in between")
                .hasSize(2);
        assertThat(rendered).endsWith(footer);
    }

    @Then("it is truncated with an ellipsis")
    public void itIsTruncatedWithAnEllipsis() {
        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered).contains("...").doesNotContain("x".repeat(88));
    }

    @Then("{string} or {string} shows it in full")
    public void showsItInFull(String wrapCommand, String verticalCommand) {
        assertShowsInFull(wrapCommand);
        assertShowsInFull(verticalCommand);
    }

    private void assertShowsInFull(String command) {
        fixture.submit(command + " Person($n : name)");
        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered).as("%s renders the value in full, never truncated", command)
                .contains("x".repeat(88))
                .doesNotContain("...");
    }

    @When("I pass {string}")
    public void iPass(String flag) {
        fixture.submit("/query " + flag + " Person($n : name, $a : age)");
    }

    @Then("each row is printed as \"column: value\" lines separated by a blank line")
    public void eachRowIsPrintedAsColumnValueLinesSeparatedByABlankLine() {
        assertThat(fixture.lastOutcome())
                .isInstanceOfSatisfying(Outcome.QueryResult.class,
                        result -> assertThat(result.layout()).isEqualTo(Outcome.Layout.VERTICAL));

        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered).isEqualTo("$n: \"Ann\"\n$a: 31\n\n1 row(s)");
    }

    @When("I run the same query twice against unchanged working memory")
    public void iRunTheSameQueryTwiceAgainstUnchangedWorkingMemory() {
        fixture.submit("/query Person($n : name)");
        firstRun = fixture.lastOutcome();
        fixture.submit("/query Person($n : name)");
        secondRun = fixture.lastOutcome();
    }

    @Then("the rows appear in the same order both times")
    public void theRowsAppearInTheSameOrderBothTimes() {
        assertThat(firstRun).isInstanceOfSatisfying(Outcome.QueryResult.class,
                first -> assertThat(secondRun).isInstanceOfSatisfying(Outcome.QueryResult.class,
                        second -> assertThat(second.rows()).isEqualTo(first.rows())));
    }
}
