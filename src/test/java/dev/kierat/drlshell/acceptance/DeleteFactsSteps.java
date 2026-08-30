package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/delete-facts.feature} (US-18, task T6).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step, {@code
 * DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} step, and
 * {@code DefineRulesSteps}' {@code "a rule {string} already exists:"} step — none of those
 * are this story's own concern to re-implement, the same reuse discipline {@code FactsSteps}'
 * own header already documents.
 *
 * <p>Written after {@code Shell} already dispatches {@code /delete} for real (US-18 tasks
 * T2–T5) — the same deviation from P-2's "written first" discipline {@code InsertFactsSteps}
 * already names, and for the same reason. What still holds: every scenario below was watched
 * failing — undefined, for every step this class defines — before this class existed, and run
 * and seen to pass against the real implementation afterwards.
 */
public class DeleteFactsSteps {

    private final ShellFixture fixture;

    public DeleteFactsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("the fact is retracted and the deletion is confirmed with the fact's summary")
    public void theFactIsRetractedAndTheDeletionIsConfirmedWithTheFactsSummary() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Retracted.class, retracted -> {
            assertThat(retracted.handleId()).isEqualTo(1);
            assertThat(retracted.typeName()).isEqualTo("Person");
            assertThat(retracted.fields()).isNotEmpty();
        });
        assertThat(fixture.factCount()).isZero();
    }

    @Then("the id is not reused")
    public void theIdIsNotReused() {
        fixture.submit("/insert Person(name = \"Zoe\", age = 1)");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Inserted.class,
                inserted -> assertThat(inserted.handleId())
                        .as("a freshly assigned id must never repeat one a /delete already released")
                        .isEqualTo(2));
    }

    @Then("both facts are retracted and each is confirmed")
    public void bothFactsAreRetractedAndEachIsConfirmed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RetractedMany.class,
                many -> assertThat(many.retracted()).extracting(Outcome.Retracted::handleId)
                        .containsExactly(1, 3));
        assertThat(fixture.factCount()).isEqualTo(1);
    }

    @Then("the fact named by neither id is still live")
    public void theFactNamedByNeitherIdIsStillLive() {
        fixture.submit("/facts $2");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactInspected.class);
    }

    @Then("working memory is emptied and the number of retracted facts is reported")
    public void workingMemoryIsEmptiedAndTheNumberOfRetractedFactsIsReported() {
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.AllRetracted(2));
        assertThat(fixture.factCount()).isZero();
    }

    /**
     * The story's own "Delete everything" wording, asserted against a working memory the
     * registry alone cannot describe: a fact a consequence retracted must not be counted, and a
     * fact a consequence inserted must be. The parameterless step above pins the two-fact
     * shell-driven case and is deliberately left alone.
     */
    @Then("{int} fact(s) is/are reported retracted and working memory is empty")
    public void factsAreReportedRetractedAndWorkingMemoryIsEmpty(int expected) {
        assertThat(fixture.lastOutcome()).isEqualTo(new Outcome.AllRetracted(expected));
        assertThat(fixture.factCount()).isZero();
    }

    @Then("all definitions remain in force")
    public void allDefinitionsRemainInForce() {
        fixture.submit("/insert Person(name = \"Zoe\", age = 1)");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Inserted.class);
    }

    @Then("an error is reported and no other fact is affected")
    public void anErrorIsReportedAndNoOtherFactIsAffected() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Rejected.class,
                rejected -> assertThat(rejected.diagnostics()).isNotEmpty());
    }

    @Then("the fact named by the good id is still live")
    public void theFactNamedByTheGoodIdIsStillLive() {
        fixture.submit("/facts $1");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactInspected.class);
    }

    @Then("the rule {string} still fires against the newly inserted fact")
    public void theRuleStillFiresAgainstTheNewlyInsertedFact(String ruleName) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class, fired -> {
            assertThat(fired.total()).isEqualTo(1);
            assertThat(fired.byRule()).extracting(Outcome.RuleFiring::ruleName).containsExactly(ruleName);
        });
    }
}
