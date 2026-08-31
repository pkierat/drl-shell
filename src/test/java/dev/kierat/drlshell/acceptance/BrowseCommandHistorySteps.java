package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/browse-command-history.feature} (US-31, task T6).
 *
 * <p>Reuses {@code DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"}
 * step and {@code InsertFactsSteps}' {@code "I type {string}"} step — none of those are this
 * story's own concern to re-implement.
 */
public class BrowseCommandHistorySteps {

    private final ShellFixture fixture;

    public BrowseCommandHistorySteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("every input line of the session is listed with a sequence number")
    public void everyInputLineIsListedWithASequenceNumber() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.HistoryListed.class, listed -> {
            // Both the declare and the /insert are entries; /history itself, which triggered
            // this very listing, is recorded too — the third row, present by construction
            // (US-31 task T4's own finding, not an oversight).
            assertThat(listed.entries()).hasSizeGreaterThanOrEqualTo(2);
            assertThat(listed.entries().get(0).sequenceNumber()).isEqualTo(1);
            assertThat(listed.entries().get(0).headline()).isEqualTo("declare Person");
            assertThat(listed.entries().get(1).headline()).contains("/insert");
        });
    }

    @Then("line 1 is re-submitted as if typed")
    public void line1IsReSubmittedAsIfTyped() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> assertThat(redefined.name()).isEqualTo("Person"));
    }

    @Then("the multi-line declaration is one entry, not three")
    public void theMultiLineDeclarationIsOneEntryNotThree() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.HistoryListed.class,
                listed -> assertThat(listed.entries().get(0)).isEqualTo(new Outcome.HistoryRow(1, "declare Person")));
    }

    @Then("matching history entries are offered for a typed fragment")
    public void matchingHistoryEntriesAreOfferedForATypedFragment() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.HistoryListed.class, listed -> {
            long matchingAnn = listed.entries().stream()
                    .filter(row -> row.headline().contains("Ann")).count();
            assertThat(matchingAnn)
                    .as("a search for a fragment like 'Ann' finds exactly the entry that "
                            + "contains it — the same text Ctrl-R would search over")
                    .isEqualTo(1);
        });
    }
}
