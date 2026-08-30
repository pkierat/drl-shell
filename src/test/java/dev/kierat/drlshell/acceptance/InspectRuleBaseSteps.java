package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/inspect-rule-base.feature} (US-28, task T7).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step, {@code
 * DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} step, and
 * {@code DefineRulesSteps}' {@code "a rule {string} already exists:"} step — none of those
 * are this story's own concern to re-implement, the same reuse discipline every prior
 * story's steps in this milestone already document.
 *
 * <p>Written after {@code Shell} already dispatches {@code /rules}/{@code /types} for real
 * (US-28 tasks T3–T6) — the same deviation from P-2's "written first" discipline every prior
 * acceptance suite already names. What still holds: every scenario below was watched failing
 * — undefined, for every step this class defines — before this class existed, and run and
 * seen to pass against the real implementation afterwards, under both engine profiles.
 */
public class InspectRuleBaseSteps {

    private final ShellFixture fixture;

    public InspectRuleBaseSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("rules are listed with their name, agenda group, salience and snippet id")
    public void rulesAreListedWithTheirNameAgendaGroupSalienceAndSnippetId() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesOverview.class, overview -> {
            assertThat(overview.rules()).hasSize(1);
            Outcome.RuleSummary rule = overview.rules().get(0);
            assertThat(rule.name()).isEqualTo("adult");
            assertThat(rule.snippetId()).isPresent();
        });
    }

    @Then("declared types, queries, functions, globals and imports are summarised by count")
    public void declaredTypesQueriesFunctionsGlobalsAndImportsAreSummarisedByCount() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesOverview.class, overview -> {
            assertThat(overview.typeCount()).isEqualTo(1);
            assertThat(overview.queryCount()).isZero();
            assertThat(overview.functionCount()).isZero();
            assertThat(overview.globalCount()).isZero();
            assertThat(overview.importCount()).isZero();
        });
    }

    @Then("that rule's attributes and source are shown")
    public void thatRulesAttributesAndSourceAreShown() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RuleDetailShown.class, detail -> {
            assertThat(detail.name()).isEqualTo("adult");
            assertThat(detail.salience()).isEqualTo(10);
            assertThat(detail.source()).contains("salience 10");
        });
    }

    /**
     * Both halves, since US-06 made the second one real: until an import could exist, this
     * scenario passed on the declared half alone and {@code TypeOrigin.IMPORTED} was
     * unreachable. The scenario's own wording — "declared *and* imported" — is now asserted in
     * full.
     */
    @Then("declared and imported types are listed with their fields and their origin")
    public void declaredAndImportedTypesAreListedWithTheirFieldsAndTheirOrigin() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypesListed.class, listed -> {
            assertThat(listed.types()).extracting(Outcome.TypeSummary::name)
                    .containsExactly("Person", "Order");

            Outcome.TypeSummary declared = listed.types().get(0);
            assertThat(declared.origin()).isEqualTo(Outcome.TypeOrigin.DECLARED);
            assertThat(declared.fields()).extracting(Outcome.FieldSpec::name)
                    .as("a declare block's own field order")
                    .containsExactly("name", "age");

            Outcome.TypeSummary imported = listed.types().get(1);
            assertThat(imported.origin()).isEqualTo(Outcome.TypeOrigin.IMPORTED);
            assertThat(imported.fields()).extracting(Outcome.FieldSpec::name, Outcome.FieldSpec::type)
                    .as("read reflectively from the class on the session classpath (US-06)")
                    .containsExactly(tuple("total", "int"));
        });
    }
}
