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
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.fixtures.CompiledClasses;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/add-imports.feature}, and for
 * {@code redefine-fact-type.feature}'s two amended import scenarios.
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step. The classes these scenarios
 * import are compiled at test time into a scenario-scoped temporary directory and added with a real
 * {@code /classpath add} - a fixture class under {@code src/test/java} is already visible to the
 * parent classloader, so importing one would prove nothing about resolution. Same discipline, and
 * the same reason, as {@code ExtendClasspathSteps}.
 *
 * <p>Written and watched failing - undefined, for every step this class defines - before any of the
 * production code existed.
 */
public class AddImportsSteps {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    private static final String ORDER_SOURCE = """
            package %s;

            public class Order {
                private int total;
                public int getTotal() { return total; }
                public void setTotal(int total) { this.total = total; }
            }
            """;

    private final ShellFixture fixture;
    private final Path tempDir;

    public AddImportsSteps(ShellFixture fixture) throws IOException {
        this.fixture = fixture;
        this.tempDir = Files.createTempDirectory("add-imports");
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

    // ---------------------------------------------------------------------------- preconditions

    @Given("{string} is on the session classpath")
    public void isOnTheSessionClasspath(String binaryName) {
        putOnClasspath(binaryName, "classes-" + binaryName.replace('.', '-'));
    }

    @Given("{string} and {string} are both on the session classpath")
    public void areBothOnTheSessionClasspath(String first, String second) {
        putOnClasspath(first, "classes-" + first.replace('.', '-'));
        putOnClasspath(second, "classes-" + second.replace('.', '-'));
    }

    @Given("a fresh session")
    public void aFreshSession() {
        assertThat(fixture.shell().ruleBase().session().getFactCount())
                .as("nothing has been submitted yet")
                .isZero();
    }

    // ---------------------------------------------------------------------------------- actions

    @When("I import a type that is not on the classpath")
    public void iImportATypeThatIsNotOnTheClasspath() {
        fixture.submit("import com.nowhere.Missing");
    }

    @When("I import a type that is already imported")
    public void iImportATypeThatIsAlreadyImported() {
        fixture.submit("import com.acme.pricing.Order");
    }

    @When("I import a different type under the same simple name")
    public void iImportADifferentTypeUnderTheSameSimpleName() {
        fixture.submit("import com.acme.billing.Order");
    }

    // ------------------------------------------------------------------------------- assertions

    @Then("the import is confirmed")
    public void theImportIsConfirmed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Imported.class,
                imported -> {
                    assertThat(imported.name()).isEqualTo("Order");
                    assertThat(imported.fullyQualifiedName()).isEqualTo("com.acme.pricing.Order");
                });
    }

    @Then("{string} resolves in subsequent patterns")
    public void resolvesInSubsequentPatterns(String simpleName) {
        // The point of the story, and what distinguishes it from extending the classpath: the
        // SIMPLE name.
        fixture.submit("""
                rule "big order"
                when
                    %s(total > 100)
                then
                end
                """.formatted(simpleName));
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
    }

    @Then("the unterminated form is accepted exactly the same way")
    public void theUnterminatedFormIsAcceptedTheSameWay() {
        // The terminated form was just accepted; the unterminated one must reach the same
        // outcome rather than buffering forever, which is exactly what it used to do.
        Outcome terminated = fixture.lastOutcome();
        assertThat(terminated).isInstanceOf(Outcome.Imported.class);

        try (var shell = new dev.kierat.drlshell.Shell()) {
            assertThat(shell.execute("import java.util.Date"))
                    .as("no semicolon: complete at end of line, never buffered")
                    .isPresent()
                    .get()
                    .isInstanceOf(Outcome.Imported.class);
            assertThat(shell.isPending()).isFalse();
        }
    }

    @Then("both wildcard imports are confirmed")
    public void bothWildcardImportsAreConfirmed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Imported.class,
                imported -> assertThat(imported.fullyQualifiedName()).isEqualTo("java.io.*"));
        fixture.submit("/list imports");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).hasSize(2));
    }

    @Then("a type from each package resolves by its simple name")
    public void aTypeFromEachPackageResolvesByItsSimpleName() {
        fixture.submit("""
                declare Holder
                    items : List
                    file : File
                end
                """);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
    }

    @Then("{string} is usable in constraints and consequences")
    public void isUsableInConstraintsAndConsequences(String ignoredCall) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Imported.class,
                imported -> assertThat(imported.staticImport()).isTrue());

        fixture.submit("""
                declare Num
                    v : int
                end
                """);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
        fixture.submit("""
                rule "uses max"
                when
                    Num(max(v, 5) > 4)
                then
                    System.out.println(max(1, 2));
                end
                """);
        assertThat(fixture.lastOutcome())
                .as("the static import must work in the constraint and in the consequence at once")
                .isInstanceOf(Outcome.Defined.class);
    }

    @Then("an error states that the type cannot be resolved")
    public void anErrorStatesThatTheTypeCannotBeResolved() {
        assertThat(rendered()).contains("com.nowhere.Missing").contains("cannot be resolved");
    }

    @Then("suggests {string}")
    public void suggests(String suggestion) {
        assertThat(rendered()).contains(suggestion);
    }

    @Then("no snippet is recorded")
    public void noSnippetIsRecorded() {
        fixture.submit("/list --all");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).isEmpty());
    }

    @Then("{string} and the Drools built-ins are already available without an import")
    public void javaLangAndTheBuiltInsAreAvailableWithoutAnImport(String ignoredPackage) {
        fixture.submit("""
                declare Labelled
                    label : String
                    count : Integer
                end
                """);
        assertThat(fixture.lastOutcome())
                .as("String and Integer resolve with no import - java.lang is pre-imported")
                .isInstanceOf(Outcome.Defined.class);
    }

    // ------------------------------------------------------------- an ordinary snippet

    @Then("the import is listed as a snippet of kind import")
    public void theImportIsListedAsASnippetOfKindImport() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets())
                        .singleElement()
                        .satisfies(row -> assertThat(row.kind()).isEqualTo(SnippetKind.IMPORT)));
    }

    @Then("{string} counts it among the imports")
    public void countsItAmongTheImports(String command) {
        fixture.submit(command);
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.RulesOverview.class,
                overview -> assertThat(overview.importCount()).isEqualTo(1));
    }

    @Then("{string} writes it in the file's import section")
    public void writesItInTheFilesImportSection(String command) throws IOException {
        Path target = tempDir.resolve("saved.drl");
        fixture.submit(command + " " + target);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Saved.class);

        List<String> lines = Files.readAllLines(target);
        assertThat(lines).anySatisfy(line -> assertThat(line).contains("import com.acme.pricing.Order"));
    }

    @Then("{string} removes it")
    public void removesIt(String command) {
        fixture.submit(command);
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Dropped.class,
                dropped -> assertThat(dropped.kind()).isEqualTo(SnippetKind.IMPORT));
    }

    // ------------------------------------------------------------------ redefinition, as amended

    @Then("the import is recorded again, superseding the earlier snippet")
    public void theImportIsRecordedAgainSupersedingTheEarlier() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Reimported.class,
                reimported -> assertThat(reimported.snippetId())
                        .isGreaterThan(reimported.previousSnippetId()));
    }

    @Then("nothing about what that simple name means changes")
    public void nothingAboutTheMeaningChanges() {
        assertThat(rendered()).contains("nothing changed");
        resolvesInSubsequentPatterns("Order");
    }

    @Then("the shell refuses, naming both types and the earlier snippet")
    public void theShellRefusesNamingBothTypes() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ImportRebindingRefused.class,
                refused -> {
                    assertThat(refused.name()).isEqualTo("Order");
                    assertThat(refused.boundFullyQualifiedName()).isEqualTo("com.acme.pricing.Order");
                    assertThat(refused.attemptedFullyQualifiedName()).isEqualTo("com.acme.billing.Order");
                    assertThat(refused.boundSnippetId()).isPositive();
                });
    }

    @Then("what the simple name means is unchanged")
    public void whatTheSimpleNameMeansIsUnchanged() {
        fixture.submit("/types");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypesListed.class,
                listed -> assertThat(listed.types())
                        .filteredOn(type -> type.name().equals("Order"))
                        .singleElement()
                        .satisfies(type -> assertThat(type.origin())
                                .isEqualTo(Outcome.TypeOrigin.IMPORTED)));
    }

    @Then("the shell states that a simple name can be bound only once in a session, and that a "
            + "fresh session is what rebinds it")
    public void theShellStatesTheBindingIsForLife() {
        String rendered = TextRenderer.render(
                fixture.lastOutcomeOfType(Outcome.ImportRebindingRefused.class), PLAIN).orElseThrow();
        assertThat(rendered).contains("only once in a session").contains("/reset");
    }

    // ----------------------------------------------------------------------------------- helpers

    private void putOnClasspath(String binaryName, String directoryName) {
        String packageName = binaryName.substring(0, binaryName.lastIndexOf('.'));
        Path classes = CompiledClasses.intoDirectory(tempDir, directoryName,
                List.of(new CompiledClasses.Unit(binaryName, ORDER_SOURCE.formatted(packageName))));
        fixture.submit("/classpath add " + classes);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ClasspathExtended.class);
    }

    private String rendered() {
        return TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow();
    }
}
