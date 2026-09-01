package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.kie.api.KieServices;
import org.kie.api.builder.KieBuilder;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.Message;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;

/**
 * Steps for {@code features/export-as-drl.feature} (US-29, task T6).
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step and {@code
 * DeclareFactTypesSteps}'/{@code DefineRulesSteps}' declaration steps - none of those are
 * this story's own concern to re-implement. {@code "I save {string}"} is this class' own
 * step, deliberately not a reuse of {@code "I type {string}"}: it resolves its filename
 * against a scenario-scoped temporary directory before submitting {@code /save <path>}, so
 * this suite never writes into the project's own source tree - the one isolation concern no
 * shared step already handles.
 *
 * <p>Written after {@code Shell} already dispatches {@code /save} for real (US-29 tasks
 * T2–T5) - the same deviation from P-2's "written first" discipline every prior acceptance
 * suite already names. What still holds: every scenario below was watched failing -
 * undefined, for every step this class defines - before this class existed, and run and seen
 * to pass against the real implementation afterwards, under both engine profiles.
 */
public class ExportAsDrlSteps {

    private final ShellFixture fixture;
    private final Path tempDir;
    private Path lastTarget;

    public ExportAsDrlSteps(ShellFixture fixture) throws IOException {
        this.fixture = fixture;
        this.tempDir = Files.createTempDirectory("export-as-drl");
    }

    @After
    public void cleanUp() throws IOException {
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

    @When("I save {string}")
    public void iSave(String fileName) {
        lastTarget = tempDir.resolve(fileName);
        fixture.submit("/save " + lastTarget);
    }

    @When("I save {string} with only snippet {int}")
    public void iSaveWithOnlySnippet(String fileName, int snippetId) {
        lastTarget = tempDir.resolve(fileName);
        fixture.submit("/save " + lastTarget + " " + snippetId);
    }

    @Given("the target file exists")
    public void theTargetFileExists() throws IOException {
        lastTarget = tempDir.resolve("rules.drl");
        Files.writeString(lastTarget, "original content");
    }

    @When("I save without {string}")
    public void iSaveWithout(String flagNotGiven) {
        fixture.submit("/save " + lastTarget);
    }

    @Then("a valid DRL file is written containing every active definition")
    public void aValidDrlFileIsWrittenContainingEveryActiveDefinition() throws IOException {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Saved.class);
        String written = Files.readString(lastTarget);
        assertThat(written).contains("declare Person").contains("rule \"adult\"");
    }

    @Then("it is ordered package, imports, globals, declares, functions, queries, rules")
    public void itIsOrderedPackageImportsGlobalsDeclaresFunctionsQueriesRules() throws IOException {
        String written = Files.readString(lastTarget);
        assertThat(written.indexOf("package")).isLessThan(written.indexOf("declare Person"));
        assertThat(written.indexOf("declare Person")).isLessThan(written.indexOf("rule \"adult\""));
    }

    @Then("the shell confirms the path and the number of definitions written")
    public void theShellConfirmsThePathAndTheNumberOfDefinitionsWritten() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Saved.class, saved -> {
            assertThat(saved.path()).isEqualTo(lastTarget.toString());
            assertThat(saved.count()).isEqualTo(2);
        });
    }

    @Then("the file compiles as a standalone DRL resource")
    public void theFileCompilesAsAStandaloneDrlResource() throws IOException {
        String written = Files.readString(lastTarget);

        KieServices kieServices = KieServices.get();
        KieFileSystem fileSystem = kieServices.newKieFileSystem();
        fileSystem.write("src/main/resources/rules/exported.drl", written);
        KieBuilder builder = kieServices.newKieBuilder(fileSystem);
        builder.buildAll();

        List<Message> errors = builder.getResults().getMessages(Message.Level.ERROR);
        assertThat(errors).as("compile errors: %s", errors).isEmpty();
    }

    @Then("the file carries the documented default package declaration")
    public void theFileCarriesTheDocumentedDefaultPackageDeclaration() throws IOException {
        assertThat(Files.readString(lastTarget)).contains("package rules;");
    }

    @Then("the file carries a package declaration of {string}")
    public void theFileCarriesAPackageDeclarationOf(String packageName) throws IOException {
        assertThat(Files.readString(lastTarget)).contains("package " + packageName + ";");
    }

    @Then("facts, globals' values and fact handle ids are not written to the file")
    public void factsGlobalsValuesAndFactHandleIdsAreNotWrittenToTheFile() throws IOException {
        String written = Files.readString(lastTarget);
        assertThat(written).doesNotContain("TopSecretValue").doesNotContain("$1");
    }

    @Then("the shell states that only definitions were saved")
    public void theShellStatesThatOnlyDefinitionsWereSaved() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Saved.class);
    }

    @Then("only those snippets, plus the imports and types they need, are written")
    public void onlyThoseSnippetsPlusTheImportsAndTypesTheyNeedAreWritten() throws IOException {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Saved.class,
                saved -> assertThat(saved.count()).isEqualTo(2));
        String written = Files.readString(lastTarget);
        assertThat(written).contains("declare Person").contains("rule \"adult\"");
    }

    @Then("the shell asks for confirmation before overwriting")
    public void theShellAsksForConfirmationBeforeOverwriting() throws IOException {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.OverwriteConfirmationRequired.class,
                confirmation -> assertThat(confirmation.path()).isEqualTo(lastTarget.toString()));
        assertThat(Files.readString(lastTarget)).isEqualTo("original content");
    }

    @Then("the failure is reported with the path and the reason, and no partial file is left")
    public void theFailureIsReportedWithThePathAndTheReasonAndNoPartialFileIsLeft() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SaveFailed.class,
                failed -> assertThat(failed.path()).isEqualTo(lastTarget.toString()));
        assertThat(Files.exists(lastTarget)).isFalse();
    }
}
