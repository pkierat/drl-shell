package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;

/**
 * Steps for {@code features/list-snippets.feature} (US-26, task T6).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step, {@code
 * DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} step, and
 * {@code DefineRulesSteps}' {@code "a rule {string} already exists:"} step - none of those
 * are this story's own concern to re-implement, the same reuse discipline {@code
 * DiscoverCommandsSteps}' own header already documents.
 *
 * <p>Written after {@code Shell} already dispatches {@code /list} for real (US-26 tasks
 * T2–T5) - the same deviation from P-2's "written first" discipline {@code InsertFactsSteps}
 * already names, and for the same reason. What still holds: every scenario below was watched
 * failing - undefined, for every step this class defines - before this class existed, and run
 * and seen to pass against the real implementation afterwards.
 */
public class ListSnippetsSteps {

    private final ShellFixture fixture;

    public ListSnippetsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("every active snippet is listed with its id, kind and source text")
    public void everyActiveSnippetIsListedWithItsIdKindAndSourceText() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class, listed -> {
            assertThat(listed.snippets()).hasSize(2);
            assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::status)
                    .containsOnly(SnippetStatus.ACTIVE);
            assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::kind)
                    .containsExactly(SnippetKind.DECLARE, SnippetKind.RULE);
        });
    }

    @Then("superseded and rejected snippets are omitted")
    public void supersededAndRejectedSnippetsAreOmitted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).hasSize(2));
    }

    @Then("superseded snippets are also shown, marked as overwritten or dropped")
    public void supersededSnippetsAreAlsoShownMarkedAsOverwrittenOrDropped() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::status)
                        .containsExactly(SnippetStatus.OVERWRITTEN, SnippetStatus.ACTIVE));
    }

    @Then("only the rule snippet is listed")
    public void onlyTheRuleSnippetIsListed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::kind)
                        .containsExactly(SnippetKind.RULE));
    }

    @Then("only the type snippet is listed")
    public void onlyTheTypeSnippetIsListed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::kind)
                        .containsExactly(SnippetKind.DECLARE));
    }

    @Then("the full source of snippet {int} is printed verbatim, ready to copy")
    public void theFullSourceOfSnippetIsPrintedVerbatimReadyToCopy(Integer id) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetShown.class, shown -> {
            assertThat(shown.id()).isEqualTo(id);
            assertThat(shown.source()).contains("declare Person");
        });
    }

    @Then("{string} reports that nothing is defined")
    public void reportsThatNothingIsDefined(String command) {
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.SnippetsListed(List.of()));
    }
}
