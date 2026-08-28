package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/query-facts.feature} (US-24, task T7).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step and
 * {@code DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} step —
 * neither is this story's own concern to re-implement.
 *
 * <p>Written after {@code Shell} already dispatches {@code /query} for real (US-24 tasks
 * T2–T6): the same deviation from P-2's own "written first" discipline that {@code
 * InsertFactsSteps}, {@code FactsSteps} and {@code FireRulesSteps} already name, and for the
 * same reason. What still holds is that every scenario here was watched failing — undefined,
 * for every step this class defines — before this class existed, and run and seen to pass
 * against the real implementation afterwards, not merely written and assumed correct.
 */
public class QueryFactsSteps {

    private final ShellFixture fixture;

    public QueryFactsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("matches are shown as a table with a column per bound variable")
    public void matchesAreShownAsATableWithAColumnPerBoundVariable() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class, result -> {
            assertThat(result.columns()).containsExactly("$n");
            assertThat(result.rows()).hasSize(1);
            assertThat(result.rows().get(0).cells())
                    .containsExactly(new Outcome.FieldValue("$n", "\"Anna\""));
        });
    }

    @Then("the temporary query is discarded, leaving no snippet behind")
    public void theTemporaryQueryIsDiscardedLeavingNoSnippetBehind() {
        assertThat(fixture.shell().session().getKieBase().getKiePackage("shell").getRules())
                .as("this scenario never defines a rule or a named query — the only way this "
                        + "can be non-empty is a synthetic $adhoc$n query left behind (D-10)")
                .isEmpty();
    }

    @Then("the join is evaluated and both bound variables become columns")
    public void theJoinIsEvaluatedAndBothBoundVariablesBecomeColumns() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class, result -> {
            assertThat(result.columns()).containsExactly("$n", "$t");
            assertThat(result.rows()).hasSize(1);
            assertThat(result.rows().get(0).cells()).containsExactly(
                    new Outcome.FieldValue("$n", "\"Anna\""),
                    new Outcome.FieldValue("$t", "120.0"));
        });
    }

    @Then("they are evaluated exactly as they would be inside a rule")
    public void theyAreEvaluatedExactlyAsTheyWouldBeInsideARule() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class, result -> {
            assertThat(result.columns())
                    .as("the not-pattern contributes no column of its own (solution-design.adoc D-10)")
                    .containsExactly("$n");
            assertThat(result.rows())
                    .as("Anna has no Order, so \"not Order(buyer == $n)\" succeeds for her")
                    .hasSize(1);
        });
    }

    @Then("the shell binds each pattern's fact implicitly and shows those columns")
    public void theShellBindsEachPatternsFactImplicitlyAndShowsThoseColumns() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.QueryResult.class, result -> {
            assertThat(result.columns()).hasSize(1);
            assertThat(result.rows()).hasSize(1);
            assertThat(result.rows().get(0).cells().get(0).value())
                    .as("the implicitly-bound column resolves to the whole fact, rendered in "
                            + "the assignment notation D-16 makes canonical")
                    .isEqualTo("Person(name=\"Anna\", age=31)");
        });
    }

    @Then("the error is reported as in US-15")
    public void theErrorIsReportedAsInUs15() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class, rejected -> {
            assertThat(rejected.diagnostics()).singleElement().satisfies(d -> {
                assertThat(d.message()).contains("Persn");
                assertThat(d.snippetId()).as("an ad-hoc query is never a Snippet (D-10)").isEmpty();
            });
        });
    }

    @Then("the session and its snippets are unchanged")
    public void theSessionAndItsSnippetsAreUnchanged() {
        assertThat(fixture.shell().factType("Person"))
                .as("the declared type survives the rejected query untouched")
                .isNotNull();

        fixture.submit("/query Person(age > 25)");
        assertThat(fixture.lastOutcome())
                .as("the rejected query did not poison a later, unrelated one (P-6)")
                .isInstanceOf(Outcome.QueryResult.class);
    }
}
