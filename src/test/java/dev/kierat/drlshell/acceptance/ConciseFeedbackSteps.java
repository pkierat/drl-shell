package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import io.cucumber.java.en.And;
import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/concise-feedback.feature} (US-36, task T5).
 *
 * <p>Reuses {@code DeclareFactTypesSteps}' {@code "I enter a complete {string} block:"} and
 * {@code "a type {string} has already been declared:"} steps, {@code DefineRulesSteps}' own
 * {@code "a rule {string} already exists:"} step, {@code InsertFactsSteps}' {@code "I type
 * {string}"} step, and {@code LoadDefinitionsSteps}' {@code "a file {string} containing:"}/
 * {@code "I open {string}"} steps - none of those are this story's own concern to
 * re-implement.
 *
 * <p>The channel assertions render {@link #fixture}'s own {@link ShellFixture#lastOutcome()}
 * directly through {@link TextRenderer}, the same seam {@code DiscoverCommandsSteps}' own
 * {@code --quiet} test already uses - {@code Shell.execute} never writes a stream (D-7), so a
 * channel's marker can only be observed by rendering the returned {@code Outcome} explicitly.
 */
public class ConciseFeedbackSteps {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);
    private static final TextRenderer.Options QUIET =
            new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);

    private final ShellFixture fixture;

    public ConciseFeedbackSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("a single line states what changed, naming Person")
    public void aSingleLineStatesWhatChangedNamingPerson() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.name()).isEqualTo("Person"));
        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered.lines().count()).as("a single line").isEqualTo(1);
        assertThat(rendered).contains("Person");
    }

    @Then("a shell message carries none of the Warning:, Error: or > markers")
    public void aShellMessageCarriesNoMarker() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Inserted.class);
        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered).doesNotContain("Warning:").doesNotContain("Error:").doesNotStartWith(">");
    }

    @Then("a warning carries the Warning: marker")
    public void aWarningCarriesTheWarningMarker() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(fixture.lastOutcome().isFailure()).isFalse());
        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered).startsWith("Warning:");
    }

    @Then("an error carries the Error: marker")
    public void anErrorCarriesTheErrorMarker() {
        assertThat(fixture.lastOutcome().isFailure()).isTrue();
        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered).contains("Error:");
    }

    @Then("consequence output carries the > marker, before the fired-count summary")
    public void consequenceOutputCarriesTheMarkerBeforeTheSummary() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesFired.class,
                fired -> assertThat(fired.consequenceOutput()).contains("hello, Ann"));
        List<String> lines = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow().lines().toList();
        int consequenceLine = indexOfFirst(lines, line -> line.startsWith(">"));
        int summaryLine = indexOfFirst(lines, line -> line.contains("rule(s) fired"));
        assertThat(consequenceLine).as("a '>' line exists").isNotEqualTo(-1);
        assertThat(summaryLine).as("the fired-count summary exists").isNotEqualTo(-1);
        assertThat(consequenceLine).as("consequence output precedes the summary").isLessThan(summaryLine);
    }

    private static int indexOfFirst(List<String> lines, java.util.function.Predicate<String> match) {
        for (int i = 0; i < lines.size(); i++) {
            if (match.test(lines.get(i))) {
                return i;
            }
        }
        return -1;
    }

    @And("every marker survives with colour disabled")
    public void everyMarkerSurvivesWithColourDisabled() {
        String rendered = TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
        assertThat(rendered).as("no ANSI escape sequence").doesNotContain("\u001B[");
    }

    @Then("that is reported as a no-op, not as a success and not as an error")
    public void thatIsReportedAsANoOp() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.NoOp.class);
        assertThat(fixture.lastOutcome().isFailure()).isFalse();
    }

    @Then("the report states exactly one succeeded and one failed, naming the failure")
    public void theReportStatesExactlyOneSucceededAndOneFailed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FileLoaded.class, loaded -> {
            assertThat(loaded.succeeded()).isEqualTo(1);
            assertThat(loaded.failed()).isEqualTo(1);
            assertThat(loaded.failures()).hasSize(1);
        });
    }

    @Then("the confirmation is suppressed under --quiet")
    public void theConfirmationIsSuppressedUnderQuiet() {
        assertThat(TextRenderer.render(fixture.lastOutcome(), QUIET)).isEmpty();
    }

    @Then("the error is not suppressed under --quiet")
    public void theErrorIsNotSuppressedUnderQuiet() {
        assertThat(fixture.lastOutcome().isFailure()).isTrue();
        assertThat(TextRenderer.render(fixture.lastOutcome(), QUIET)).isPresent();
    }
}
