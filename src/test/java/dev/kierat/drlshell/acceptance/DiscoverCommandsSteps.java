package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Then;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/discover-commands.feature} (US-05, task T6).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step and {@code
 * DeclareFactTypesSteps}' {@code "a type {string} has already been declared:"} step - neither
 * is this story's own concern to re-implement, the same reuse discipline {@code
 * DeleteFactsSteps}' own header already documents.
 *
 * <p>Written after {@code Shell} already dispatches {@code /help} for real (US-05 tasks
 * T2–T5) - the same deviation from P-2's "written first" discipline {@code InsertFactsSteps}
 * already names, and for the same reason. What still holds: every scenario below was watched
 * failing - undefined, for every step this class defines - before this class existed, and run
 * and seen to pass against the real implementation afterwards.
 */
public class DiscoverCommandsSteps {

    private final ShellFixture fixture;

    public DiscoverCommandsSteps(ShellFixture fixture) {
        this.fixture = fixture;
    }

    @Then("all commands are listed, grouped by topic, each with a one-line summary")
    public void allCommandsAreListedGroupedByTopicEachWithAOneLineSummary() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandsListed.class, listed -> {
            assertThat(listed.commands()).extracting(Outcome.CommandSummary::name)
                    .contains("help", "insert", "facts", "fire", "query", "delete", "update");
            assertThat(listed.commands()).allSatisfy(command -> {
                assertThat(command.topic()).isNotBlank();
                assertThat(command.help()).isNotBlank();
            });
        });
    }

    @Then("the full syntax of \\/insert is shown with at least one example")
    public void theFullSyntaxOfInsertIsShownWithAtLeastOneExample() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandDetailed.class, detailed -> {
            assertThat(detailed.name()).isEqualTo("insert");
            assertThat(detailed.syntax()).isEqualTo("/insert <value>[; <value>]");
            assertThat(detailed.example()).isNotBlank();
        });
    }

    @Then("an error states that the command is unknown")
    public void anErrorStatesThatTheCommandIsUnknown() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.UnknownCommand.class,
                unknown -> assertThat(unknown.attempted()).isEqualTo("nonsense"));
    }

    @Then("up to three similarly-spelled commands are suggested")
    public void upToThreeSimilarlySpelledCommandsAreSuggested() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.UnknownCommand.class,
                unknown -> assertThat(unknown.suggestions()).hasSizeLessThanOrEqualTo(3));
    }

    @Then("the session is otherwise unaffected")
    public void theSessionIsOtherwiseUnaffected() {
        assertThat(fixture.factCount()).isEqualTo(1);
        assertThat(fixture.shell().factType("Person")).isNotNull();
    }

    @Then("the unknown command error is still shown with --quiet")
    public void theUnknownCommandErrorIsStillShownWithQuiet() {
        TextRenderer.Options quiet = new TextRenderer.Options(false, true, TextRenderer.DEFAULT_TABLE_WIDTH);
        assertThat(TextRenderer.render(fixture.lastOutcome(), quiet)).isPresent();
    }
}
