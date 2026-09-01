package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * Steps for {@code features/define-named-queries.feature} (US-10, task T6).
 *
 * <p>Reuses {@code DeclareFactTypesSteps}' {@code "a type {string} has already been
 * declared:"} and {@code "I enter a complete {string} block:"} steps - cucumber's glue is one
 * flat namespace, so a second definition of the same text does not shadow, it breaks the
 * whole suite's glue loading ({@code ExtendClasspathSteps}' own standing warning). Written
 * and watched failing - undefined, for every step this class defines - before {@code
 * Shell.submitQuery} existed (P-2).
 */
public class DefineNamedQueriesSteps {

    private final ShellFixture fixture;

    public DefineNamedQueriesSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    // ---------------------------------------------------------------------------------- actions

    @When("the query declares no parameters:")
    public void theQueryDeclaresNoParameters(String definition) {
        fixture.submit(definition);
    }

    // ------------------------------------------------------------------------------- assertions

    @Then("the query is compiled and confirmed with its name and parameter list")
    public void theQueryIsCompiledAndConfirmedWithItsNameAndParameterList() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Defined.class, defined -> {
            assertThat(defined.kind()).isEqualTo(SnippetKind.QUERY);
            assertThat(defined.name()).isEqualTo("adults");
            assertThat(defined.fields())
                    .extracting(Outcome.FieldSpec::name, Outcome.FieldSpec::type)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple("minAge", "int"));
        });
    }

    @Then("it appears in \\/rules")
    public void itAppearsInRules() {
        fixture.submit("/rules");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesOverview.class,
                overview -> assertThat(overview.queryCount()).isEqualTo(1));
    }

    @Then("it is compiled and confirmed with its name and an empty parameter list")
    public void itIsCompiledAndConfirmedWithItsNameAndAnEmptyParameterList() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Defined.class, defined -> {
            assertThat(defined.kind()).isEqualTo(SnippetKind.QUERY);
            assertThat(defined.name()).isEqualTo("everyone");
            assertThat(defined.fields()).isEmpty();
        });
    }
}
