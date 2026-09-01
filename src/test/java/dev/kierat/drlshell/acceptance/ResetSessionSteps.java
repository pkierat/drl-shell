package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/session-lifecycle.feature}'s two {@code US-03} scenarios
 * (docs/tasks/M4/us-03.adoc, task T5).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"}, {@code ExtendClasspathSteps}'
 * {@code "the session has definitions and facts"}, its classpath-entry {@code Given}s, and
 * {@code DropSnippetSteps}'/{@code UpdateFactsSteps}' own step vocabulary where a scenario needs
 * exactly what they already assert - none of that is this story's own concern to reimplement.
 *
 * <p>Written and watched failing - {@code Outcome.UnknownCommand}, no {@code /reset} registered
 * yet - before {@code ResetCommand} existed (P-2).
 */
public class ResetSessionSteps {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    private final ShellFixture fixture;

    public ResetSessionSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("all snippets are discarded")
    public void allSnippetsAreDiscarded() {
        fixture.submit("/list");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(
                Outcome.SnippetsListed.class, listed -> assertThat(listed.snippets()).isEmpty());
    }

    @Then("the KieBase is rebuilt empty")
    public void theKieBaseIsRebuiltEmpty() {
        // Not merely that SnippetStore forgot Person (the previous step already proved that) -
        // that the *engine* did too: redeclaring it must be an ordinary Defined, never a
        // TypeRedefined against a snippet the fresh RuleBase has never heard of.
        fixture.submit("""
                declare Person
                    name : String
                end
                """);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
    }

    @Then("working memory is empty")
    public void workingMemoryIsEmpty() {
        assertThat(fixture.factCount()).isZero();
    }

    @Then("the command history and the session classpath are preserved")
    public void theCommandHistoryAndTheSessionClasspathArePreserved() {
        // History: US-31/US-34 are deferred, so there is no store to preserve yet - vacuously
        // true, per milestone-a-replaceable-session.adoc's own note. What is real is the
        // classpath: the entry added by this scenario's own Given must still be listed.
        fixture.submit("/classpath");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ClasspathListed.class,
                listed -> assertThat(listed.entries()).isNotEmpty());
    }

    @Then("the shell reports {string}")
    public void theShellReports(String expected) {
        Outcome.SessionReset reset = fixture.lastOutcomeOfType(Outcome.SessionReset.class);
        assertThat(TextRenderer.render(reset, PLAIN).orElseThrow()).isEqualTo(expected);
    }

    @Then("all facts are retracted and fact handle ids restart at $1")
    public void allFactsAreRetractedAndIdsRestart() {
        assertThat(fixture.factCount()).isZero();
        fixture.submit("/insert Person(name = \"Zed\")");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(
                Outcome.Inserted.class, inserted -> assertThat(inserted.handleId()).isEqualTo(1));
    }

    @Then("every definition remains in force")
    public void everyDefinitionRemainsInForce() {
        fixture.submit("/list");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> {
                    assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::status)
                            .containsOnly(SnippetStatus.ACTIVE);
                    assertThat(listed.snippets()).extracting(Outcome.SnippetSummary::headline)
                            .containsExactlyInAnyOrder("declare Person", "rule \"greet\"");
                });
    }
}
