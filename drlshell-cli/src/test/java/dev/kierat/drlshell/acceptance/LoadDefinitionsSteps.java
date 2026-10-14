package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * Steps for {@code features/load-definitions-from-a-file.feature}.
 *
 * <p>Follows {@code ExportAsDrlSteps}' own shape: every file this suite reads or writes
 * lives in a scenario-scoped temporary directory, never this project's own source tree.
 * "A file this shell itself wrote can be read back" needs a second, independent {@link
 * Shell} - the one scenario in this class that does not go through {@link ShellFixture}'s
 * own single shell, since the whole point is that nothing about the fresh session was set
 * up by hand.
 */
public class LoadDefinitionsSteps {

    private final ShellFixture fixture;
    private final Path tempDir;
    private Path lastFile;
    private Shell freshShell;

    public LoadDefinitionsSteps(ShellFixture fixture) throws IOException {
        this.fixture = fixture;
        this.tempDir = Files.createTempDirectory("load-definitions");
    }

    @After
    public void cleanUp() throws IOException {
        if (freshShell != null) {
            freshShell.close();
        }
        try (var paths = Files.walk(tempDir)) {
            paths.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best effort only - a leftover temp file is a nuisance, not a test failure
                }
            });
        }
    }

    @Given("a file {string} containing:")
    public void aFileContaining(String fileName, String content) throws IOException {
        Files.writeString(tempDir.resolve(fileName), content);
    }

    @When("I open {string}")
    public void iOpen(String fileName) {
        lastFile = tempDir.resolve(fileName);
        fixture.submit("/open " + lastFile);
    }

    @Given("the session is saved to {string}")
    public void theSessionIsSavedTo(String fileName) {
        lastFile = tempDir.resolve(fileName);
        fixture.submit("/save " + lastFile);
    }

    @When("I open {string} into a fresh session")
    public void iOpenIntoAFreshSession(String fileName) {
        Path file = tempDir.resolve(fileName);
        freshShell = new Shell();
        freshShell.execute("/open " + file);
    }

    @Then("each definition becomes a snippet, as if I had typed it")
    public void eachDefinitionBecomesASnippetAsIfIHadTypedIt() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FileLoaded.class,
                loaded -> {
                    assertThat(loaded.succeeded()).isEqualTo(2);
                    assertThat(loaded.failed()).isZero();
                });
        assertThat(fixture.shell().ruleBase().factType("Person").orElse(null)).isNotNull();
    }

    @Then("a summary reports how many definitions were loaded")
    public void aSummaryReportsHowManyDefinitionsWereLoaded() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FileLoaded.class,
                loaded -> assertThat(loaded.succeeded()).isGreaterThan(0));
    }

    @Then("its lines are executed in order, as if typed")
    public void itsLinesAreExecutedInOrderAsIfTyped() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FileLoaded.class,
                loaded -> {
                    // Only the rule counts as a "definition", per the amended rule: the /insert
                    // line still ran - proven by the fact count below - but is not tallied into
                    // this summary.
                    assertThat(loaded.succeeded()).isEqualTo(1);
                    assertThat(loaded.failed()).isZero();
                });
        assertThat(fixture.factCount()).isEqualTo(1);
    }

    @Then("the failure is reported with the file name and line number")
    public void theFailureIsReportedWithTheFileNameAndLineNumber() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FileLoaded.class, loaded -> {
            assertThat(loaded.path()).isEqualTo(lastFile.toString());
            assertThat(loaded.failures()).hasSize(1);
            // The failing "declare Broken ... end" block begins on line 4 of the file
            // (a blank line, then "declare Person" x3, then a blank line before it).
            assertThat(loaded.failures().get(0).fileLine()).isEqualTo(5);
        });
    }

    @Then("the remaining definitions still load")
    public void theRemainingDefinitionsStillLoad() {
        assertThat(fixture.lastOutcomeOfType(Outcome.FileLoaded.class).succeeded()).isEqualTo(2);
        assertThat(fixture.shell().ruleBase().factType("Person").orElse(null)).isNotNull();
    }

    @Then("a summary states how many succeeded and how many failed")
    public void aSummaryStatesHowManySucceededAndHowManyFailed() {
        assertThat(fixture.lastOutcomeOfType(Outcome.FileLoaded.class)).satisfies(loaded -> {
            assertThat(loaded.succeeded()).isEqualTo(2);
            assertThat(loaded.failed()).isEqualTo(1);
        });
    }

    @Then("the redefinition is reported as replacing the earlier snippet")
    public void theRedefinitionIsReportedAsReplacingTheEarlierSnippet() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FileLoaded.class,
                loaded -> {
                    assertThat(loaded.succeeded()).isEqualTo(1);
                    assertThat(loaded.failed()).isZero();
                });
        assertThat(fixture.shell().ruleBase().factType("Person").orElse(null).getFields()).hasSize(2);
    }

    @Then("fact {string} is still present")
    public void factIsStillPresent(String handleId) {
        fixture.submit("/facts " + handleId);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactInspected.class);
    }

    @Then("an error names the path and the session is unchanged")
    public void anErrorNamesThePathAndTheSessionIsUnchanged() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FileLoadRefused.class,
                refused -> assertThat(refused.path()).isEqualTo(lastFile.toString()));
        assertThat(fixture.shell().isPending()).isFalse();
    }

    @Then("every saved definition is present in the fresh session")
    public void everySavedDefinitionIsPresentInTheFreshSession() {
        assertThat(freshShell.ruleBase().factType("Person").orElse(null)).isNotNull();
        assertThat(freshShell.execute("/rules")).get()
                .isInstanceOfSatisfying(Outcome.RulesOverview.class,
                        overview -> assertThat(overview.rules())
                                .anyMatch(rule -> rule.name().equals("adult")));
    }

    // ------------------------------------------------------------- a file's own package line

    @Then("the rule compiles")
    public void theRuleCompiles() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FileLoaded.class, loaded -> {
            assertThat(loaded.failures()).as("nothing in the file was rejected").isEmpty();
            assertThat(loaded.succeeded()).as("the package line, the import and the rule").isEqualTo(3);
        });
    }

    @Then("the package line is installed as the import {string}")
    public void thePackageLineIsInstalledAsTheImport(String fullyQualifiedName) {
        assertThat(activeImports()).extracting(Snippet.Import::fullyQualifiedName)
                .containsExactly(fullyQualifiedName, "java.util.*");
    }

    @Then("that import is listed, dropped and saved like any other")
    public void thatImportIsListedDroppedAndSavedLikeAnyOther() throws IOException {
        Snippet.Import packageImport = activeImports().getFirst();

        fixture.submit("/list imports");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).hasSize(2));

        Path saved = tempDir.resolve("saved.drl");
        fixture.submit("/save " + saved);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Saved.class);
        assertThat(Files.readAllLines(saved)).anySatisfy(line -> assertThat(line).contains("import com.acme.*"));

        // Refused while the rule uses it, as for any import, so the rule goes first.
        fixture.submit("/drop rule \"big order\"");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Dropped.class);
        fixture.submit("/drop " + packageImport.id().value());
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Dropped.class,
                dropped -> assertThat(dropped.kind()).isEqualTo(SnippetKind.IMPORT));
    }

    private List<Snippet.Import> activeImports() {
        return fixture.shell().snippetStore().activeByKind(SnippetKind.IMPORT).stream()
                .map(Snippet.Import.class::cast)
                .toList();
    }
}
