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
import dev.kierat.drlshell.fixtures.CompiledClasses;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * Steps for {@code features/extend-classpath.feature}.
 *
 * <p>Reuses {@code InsertFactsSteps}' {@code "I type {string}"} step. Everything else is this
 * story's own, for one reason: every class these scenarios resolve must be compiled at test time
 * into a scenario-scoped temporary directory. A fixture class under {@code src/test/java} is
 * already visible to the parent classloader every {@code SessionClassLoader} delegates to, so it
 * would resolve whether or not the classloader fix exists - the scenarios would pass against no
 * implementation at all. See {@link CompiledClasses}.
 *
 * <p>Written and watched failing - undefined, for every step this class defines - before any of the
 * production code existed.
 *
 * <p>{@code "working memory is preserved"} is deliberately <em>not</em> defined here:
 * {@code DropSnippetSteps} already owns it, asserting exactly what this story means by it, and
 * cucumber's glue is one flat namespace - a second definition of the same text does not shadow, it
 * breaks the whole suite's glue loading.
 */
public class ExtendClasspathSteps {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    private static final String ORDER_SOURCE = """
            package com.acme.pricing;

            public class Order {
                private int total;
                public int getTotal() { return total; }
                public void setTotal(int total) { this.total = total; }
            }
            """;

    /** Same binary name as the shell's own {@code declare Person}, different fields. */
    private static final String RIVAL_PERSON_SOURCE = """
            package shell;

            public class Person {
                private int unrelated;
                public int getUnrelated() { return unrelated; }
                public void setUnrelated(int unrelated) { this.unrelated = unrelated; }
            }
            """;

    private final ShellFixture fixture;
    private final Path tempDir;
    private Path entry;
    private Path secondEntry;

    public ExtendClasspathSteps(ShellFixture fixture) throws IOException {
        this.fixture = fixture;
        this.tempDir = Files.createTempDirectory("extend-classpath");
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

    @Given("{string} is compiled into a directory the shell cannot already see")
    public void isCompiledIntoADirectory(String binaryName) {
        entry = CompiledClasses.intoDirectory(tempDir, binaryName, ORDER_SOURCE);
        assertThat(classIsInvisibleToTheTestJvm(binaryName)).isTrue();
    }

    @Given("a rival {string} is compiled into a directory the shell cannot already see")
    public void aRivalIsCompiledIntoADirectory(String binaryName) {
        entry = CompiledClasses.intoDirectory(tempDir, binaryName, RIVAL_PERSON_SOURCE);
        assertThat(classIsInvisibleToTheTestJvm(binaryName)).isTrue();
    }

    @Given("{string} is compiled for a newer Java than the shell runs on")
    public void isCompiledForANewerJava(String binaryName) throws IOException {
        entry = CompiledClasses.intoDirectory(tempDir, binaryName, ORDER_SOURCE);
        // No compiler on this JVM can target a newer Java, so the class file's major version is
        // raised after compiling it. The JVM's own refusal to define it is what this scenario
        // needs, and that refusal reads nothing past the version.
        Path classFile = entry.resolve(binaryName.replace('.', '/') + ".class");
        byte[] bytes = Files.readAllBytes(classFile);
        int major = Runtime.version().feature() + 1 + 44;
        bytes[6] = (byte) (major >>> 8);
        bytes[7] = (byte) major;
        Files.write(classFile, bytes);
    }

    @Given("{string} is packaged into a JAR the shell cannot already see")
    public void isPackagedIntoAJar(String binaryName) {
        entry = CompiledClasses.intoJar(tempDir, "pricing.jar", binaryName, ORDER_SOURCE);
        assertThat(classIsInvisibleToTheTestJvm(binaryName)).isTrue();
    }

    @Given("the session has definitions and facts")
    public void theSessionHasDefinitionsAndFacts() {
        fixture.submit("""
                declare Person
                    name : String
                end
                """);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
        fixture.submit("""
                rule "greet"
                when
                    $p : Person(name != null)
                then
                end
                """);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
        fixture.submit("/insert Person(name = \"Ann\")");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Inserted.class);
    }

    @Given("I have added that directory to the session classpath")
    public void iHaveAddedThatDirectory() {
        iAddThatDirectory();
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ClasspathExtended.class);
    }

    /**
     * The second classpath entry of a reset scenario - deliberately an empty directory rather than a second
     * compiled class: proving the survivor is kept needs a harmless entry, not another type,
     * and an empty directory is the cheapest thing {@code SessionClassLoader.append} accepts.
     */
    @Given("a second, empty directory is also on the session classpath")
    public void aSecondEmptyDirectoryIsAlsoOnTheClasspath() throws IOException {
        secondEntry = Files.createDirectory(tempDir.resolve("second-entry"));
        fixture.submit("/classpath add " + secondEntry);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ClasspathExtended.class);
    }

    /** The entry a prior step added has since vanished from disk. */
    @Given("that directory is deleted from disk")
    public void thatDirectoryIsDeletedFromDisk() throws IOException {
        deleteRecursively(entry);
    }

    @Given("the second directory is deleted from disk")
    public void theSecondDirectoryIsDeletedFromDisk() throws IOException {
        deleteRecursively(secondEntry);
    }

    // ---------------------------------------------------------------------------------- actions

    @When("I add that directory to the session classpath")
    public void iAddThatDirectory() {
        fixture.submit("/classpath add " + entry);
    }

    @When("I add that JAR to the session classpath")
    public void iAddThatJar() {
        iAddThatDirectory();
    }

    @When("I add a path that does not exist to the session classpath")
    public void iAddAPathThatDoesNotExist() {
        entry = tempDir.resolve("no-such-directory");
        fixture.submit("/classpath add " + entry);
    }

    // ------------------------------------------------------------------------------ assertions

    @Then("the entry is appended to the session classpath")
    public void theEntryIsAppended() {
        assertThat(currentClasspath()).containsExactly(entry.toAbsolutePath().normalize().toString());
    }

    @Then("the entry is confirmed with its resolved absolute path")
    public void theEntryIsConfirmedWithItsAbsolutePath() {
        assertThat(fixture.lastOutcomeOfType(Outcome.ClasspathExtended.class).resolvedPath())
                .isEqualTo(entry.toAbsolutePath().normalize().toString());
    }

    @Then("types on that path become importable")
    public void typesOnThatPathBecomeImportable() {
        // The `import` command belongs to another story; what extending the classpath fixes is that
        // the type is resolvable in DRL at all . Proved here by its fully-qualified name.
        fixture.submit("""
                rule "big order"
                when
                    com.acme.pricing.Order(total > 100)
                then
                end
                """);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
    }

    @Then("the existing snippets are rebuilt against the new classpath before it is accepted")
    public void theExistingSnippetsAreRebuilt() {
        Outcome.ClasspathExtended extended = fixture.lastOutcomeOfType(Outcome.ClasspathExtended.class);
        assertThat(extended.ruleCount())
                .as("what the rebuild actually found, not a guess")
                .isEqualTo(1);
        assertThat(extended.queryCount()).isZero();
        assertThat(extended.factCount())
                .as("the append reports the facts it did not disturb")
                .isEqualTo(1);
    }

    @Then("the entry is appended only because every existing snippet still compiles")
    public void theEntryIsAppendedOnlyBecauseEverythingStillCompiles() {
        // The "only" half is proved by the next scenario, where a breaking entry is refused.
        // What this scenario can show is that the append happened and cost nothing: the entry
        // is on the classpath, and every definition that was active before it still is.
        assertThat(fixture.lastOutcomeOfType(Outcome.ClasspathExtended.class)).isNotNull();
        assertThat(currentClasspath()).containsExactly(entry.toAbsolutePath().normalize().toString());
        fixture.submit("/list");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).hasSize(2));
    }

    @Then("every snippet that no longer compiles is named, with its id and the reason")
    public void everyBrokenSnippetIsNamed() {
        Outcome.ClasspathRejected rejected = fixture.lastOutcomeOfType(Outcome.ClasspathRejected.class);
        assertThat(rejected.broken()).isNotEmpty();
        assertThat(rejected.broken()).allSatisfy(broken -> {
            assertThat(broken.snippetId()).isNotNull();
            assertThat(broken.name()).isNotBlank();
            assertThat(broken.reasons()).isNotEmpty();
            assertThat(broken.reasons()).allSatisfy(reason -> assertThat(reason).isNotBlank());
        });
        assertThat(rejected.broken()).anySatisfy(
                broken -> assertThat(broken.name()).isEqualTo("Person"));
    }

    @When("I submit a definition that names {string}")
    public void iSubmitADefinitionThatNames(String binaryName) {
        fixture.submit("""
                declare Holder
                    order : %s
                end
                """.formatted(binaryName));
    }

    @Then("the definition is rejected with a message naming the class, the Java it was compiled for and the Java "
            + "the shell runs on")
    public void theDefinitionIsRejectedNamingBothJavaVersions() {
        int running = Runtime.version().feature();
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Rejected.class);
        assertThat(TextRenderer.render(fixture.lastOutcome(), PLAIN).orElseThrow())
                .contains("com.acme.pricing.Order")
                .contains("Java " + (running + 1))
                .contains("Java " + running);
        fixture.submit("/list");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SnippetsListed.class,
                listed -> assertThat(listed.snippets()).as("the declare and the rule, nothing more").hasSize(2));
    }

    @Then("the entry is not added and the session classpath is unchanged")
    public void theEntryIsNotAdded() {
        assertThat(currentClasspath()).isEmpty();
    }

    @Then("the session is still usable: working memory is intact and the next snippet still builds")
    public void theSessionIsStillUsable() {
        assertThat(fixture.factCount()).isEqualTo(1);
        fixture.submit("""
                rule "still building"
                when
                    $p : Person(name == "Ann")
                then
                end
                """);
        assertThat(fixture.lastOutcome())
                .as("the poisoned entry must never have reached the live rule base")
                .isInstanceOf(Outcome.Defined.class);
    }

    @Then("the shell says that starting a fresh session is the way to take the entry anyway")
    public void theShellNamesTheEscapeHatch() {
        Outcome.ClasspathRejected rejected = fixture.lastOutcomeOfType(Outcome.ClasspathRejected.class);
        // /reset is the escape hatch now that it exists - see TextRenderer.
        assertThat(TextRenderer.render(rejected, PLAIN).orElseThrow())
                .contains("/reset");
    }

    @Then("an error names the path")
    public void anErrorNamesThePath() {
        Outcome.ClasspathRejected rejected = fixture.lastOutcomeOfType(Outcome.ClasspathRejected.class);
        assertThat(rejected.path()).contains(entry.getFileName().toString());
        assertThat(rejected.reason()).isNotBlank();
        assertThat(rejected.broken()).isEmpty();
        assertThat(TextRenderer.render(rejected, PLAIN).orElseThrow())
                .contains(entry.getFileName().toString());
    }

    @Then("the session classpath is unchanged")
    public void theSessionClasspathIsUnchanged() {
        assertThat(currentClasspath()).isEmpty();
    }

    @Then("every entry is listed in resolution order")
    public void everyEntryIsListedInResolutionOrder() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ClasspathListed.class,
                listed -> assertThat(listed.entries())
                        .containsExactly(entry.toAbsolutePath().normalize().toString()));
    }

    // ---------------------------------------------------------------------------- vanished-entry assertions

    @Then("the entry is dropped from the session classpath")
    public void theEntryIsDroppedFromTheClasspath() {
        assertThat(currentClasspath()).doesNotContain(resolvedEntry());
    }

    @Then("the drop is reported, naming the entry and why it was dropped")
    public void theDropIsReportedNamingTheEntryAndWhy() {
        Outcome.SessionReset reset = fixture.lastOutcomeOfType(Outcome.SessionReset.class);
        assertThat(reset.dropped()).anySatisfy(dropped -> {
            assertThat(dropped.path()).isEqualTo(resolvedEntry());
            assertThat(dropped.reason()).isNotBlank();
        });
        assertThat(TextRenderer.render(reset, PLAIN).orElseThrow()).contains(resolvedEntry());
    }

    @Then("the surviving entry is still on the session classpath afterward")
    public void theSurvivingEntryIsStillOnTheClasspath() {
        assertThat(currentClasspath()).contains(resolvedSecondEntry());
    }

    @Then("the dropped entry is no longer listed")
    public void theDroppedEntryIsNoLongerListed() {
        assertThat(currentClasspath()).doesNotContain(resolvedEntry());
    }

    @Then("every entry is dropped and named")
    public void everyEntryIsDroppedAndNamed() {
        Outcome.SessionReset reset = fixture.lastOutcomeOfType(Outcome.SessionReset.class);
        assertThat(reset.dropped()).extracting(Outcome.DroppedClasspathEntry::path)
                .containsExactlyInAnyOrder(resolvedEntry(), resolvedSecondEntry());
        assertThat(reset.dropped()).allSatisfy(dropped -> assertThat(dropped.reason()).isNotBlank());
        assertThat(currentClasspath()).isEmpty();
    }

    @Then("the reset still completes")
    public void theResetStillCompletes() {
        // The regression guard: this path once threw and Shell.execute's backstop
        // turned the escaping exception into Outcome.InternalError instead. Read by type,
        // like every other assertion here that runs after a step already moved lastOutcome on.
        assertThat(fixture.lastOutcomeOfType(Outcome.SessionReset.class)).isNotNull();
    }

    @Then("the session classpath still lists the vanished entry, untouched")
    public void theSessionClasspathStillListsTheVanishedEntry() {
        assertThat(currentClasspath()).containsExactly(resolvedEntry());
    }

    // ---------------------------------------------------------------------------- /classpath remove steps

    private List<String> definitionsBeforeRemoval = List.of();
    private long factCountBeforeRemoval;

    @Given("a rule references a type only that directory provides")
    public void aRuleReferencesATypeOnlyThatDirectoryProvides() {
        fixture.submit("""
                rule "big order"
                when
                    com.acme.pricing.Order(total > 100)
                then
                end
                """);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
    }

    @Given("a global has been declared and assigned a value")
    public void aGlobalHasBeenDeclaredAndAssignedAValue() {
        fixture.submit("global java.lang.String greeting");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.GlobalDeclared.class);
        fixture.submit("/global greeting = \"hello\"");
        assertThat(fixture.shell().ruleBase().session().getGlobal("greeting")).isEqualTo("hello");
    }

    @Given("a removal of the second directory is awaiting confirmation")
    public void aRemovalOfTheSecondDirectoryIsAwaitingConfirmation() {
        snapshotBeforeRemoval();
        fixture.submit("/classpath remove " + secondEntry);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ConfirmationRequired.class);
    }

    @When("I remove the second directory from the session classpath")
    public void iRemoveTheSecondDirectory() {
        snapshotBeforeRemoval();
        fixture.submit("/classpath remove " + secondEntry);
    }

    @When("I remove the second directory from the session classpath with --force")
    public void iRemoveTheSecondDirectoryWithForce() {
        snapshotBeforeRemoval();
        fixture.submit("/classpath remove " + secondEntry + " --force");
    }

    @When("I remove that directory from the session classpath with --force")
    public void iRemoveThatDirectoryWithForce() {
        snapshotBeforeRemoval();
        fixture.submit("/classpath remove " + entry + " --force");
    }

    @When("I remove a path that is not on the session classpath")
    public void iRemoveAPathThatIsNotOnTheClasspath() {
        entry = tempDir.resolve("never-added");
        fixture.submit("/classpath remove " + entry);
    }

    @Then("the second directory is gone from the session classpath")
    public void theSecondDirectoryIsGone() {
        assertThat(currentClasspath()).doesNotContain(resolvedSecondEntry());
    }

    @Then("the second directory is still on the session classpath")
    public void theSecondDirectoryIsStillOnTheClasspath() {
        assertThat(currentClasspath()).contains(resolvedSecondEntry());
    }

    /**
     * The one assertion here that reads the classpath directly rather than through
     * {@code /classpath}, and it has to: a confirmation is still pending, and {@code Shell}
     * resolves a pending question with the <em>next line typed</em> - so submitting
     * anything at all, including a read-only command, would answer the question instead of
     * observing the state while it is open.
     */
    @Then("nothing has been removed while the question is still open")
    public void nothingHasBeenRemovedWhileTheQuestionIsOpen() {
        assertThat(fixture.shell().ruleBase().classLoader().entries()).contains(resolvedSecondEntry());
        assertThat(fixture.factCount()).isEqualTo(factCountBeforeRemoval);
    }

    @Then("that directory is still on the session classpath")
    public void thatDirectoryIsStillOnTheClasspath() {
        assertThat(currentClasspath()).contains(resolvedEntry());
    }

    /**
     * The story's own "with its snippet id and its verbatim text unchanged" - the whole point of
     * replaying resources rather than re-recording snippets, and the assertion that fails the
     * moment anyone reaches for {@code SnippetStore.reinstall} here.
     */
    @Then("every definition is still active, with its snippet id and its verbatim text unchanged")
    public void everyDefinitionIsStillActiveWithItsIdAndTextUnchanged() {
        assertThat(activeDefinitions())
                .as("same ids, same text, same order")
                .isEqualTo(definitionsBeforeRemoval)
                .isNotEmpty();
    }

    @Then("the removal is confirmed, reporting what it cost")
    public void theRemovalIsConfirmedReportingWhatItCost() {
        Outcome.ClasspathRemoved removed = fixture.lastOutcomeOfType(Outcome.ClasspathRemoved.class);
        assertThat(removed.resolvedPath()).isEqualTo(resolvedSecondEntry());
        assertThat(removed.retracted())
                .as("the facts working memory held could not survive the rebuild")
                .isNotEmpty();
        assertThat(TextRenderer.render(removed, PLAIN).orElseThrow())
                .contains(resolvedSecondEntry())
                .contains("fact(s) retracted");
    }

    @Then("the shell refuses, naming the dependent definition and its snippet id")
    public void theShellRefusesNamingTheDependentDefinition() {
        Outcome.ClasspathRemovalRefused refused =
                fixture.lastOutcomeOfType(Outcome.ClasspathRemovalRefused.class);
        assertThat(refused.broken()).isNotEmpty();
        assertThat(refused.broken()).allSatisfy(broken -> {
            assertThat(broken.snippetId()).isNotNull();
            assertThat(broken.reasons()).isNotEmpty();
        });
        assertThat(TextRenderer.render(refused, PLAIN).orElseThrow())
                .contains(resolvedEntry())
                .contains("snippet " + refused.broken().getFirst().snippetId());
    }

    @Then("the shell reports which facts will be retracted, with their values")
    public void theShellReportsWhichFactsWillBeRetracted() {
        Outcome.ConfirmationRequired required =
                fixture.lastOutcomeOfType(Outcome.ConfirmationRequired.class);
        assertThat(required.action()).contains(resolvedSecondEntry());
        assertThat(required.affectedFacts())
                .isNotEmpty()
                .allSatisfy(row -> assertThat(row.fields()).isNotEmpty());
    }

    @Then("the facts that would have been retracted are still in working memory")
    public void theFactsAreStillInWorkingMemory() {
        assertThat(fixture.factCount()).isEqualTo(factCountBeforeRemoval);
    }

    @Then("the global is still declared")
    public void theGlobalIsStillDeclared() {
        fixture.submit("/globals");
        assertThat(fixture.lastOutcomeOfType(Outcome.GlobalsListed.class).rows())
                .as("the declaration is a snippet and replays; only the assigned value is lost")
                .anySatisfy(row -> assertThat(row.name()).isEqualTo("greeting"));
    }

    @Then("the removal reports that its assigned value was lost")
    public void theRemovalReportsTheAssignedValueWasLost() {
        Outcome.ClasspathRemoved removed = fixture.lastOutcomeOfType(Outcome.ClasspathRemoved.class);
        assertThat(removed.globalsWhoseValueWasLost()).containsExactly("greeting");
        assertThat(TextRenderer.render(removed, PLAIN).orElseThrow())
                .contains("greeting")
                .contains("did not survive");
        assertThat(fixture.shell().ruleBase().session().getGlobal("greeting"))
                .as("and it really is gone - the declaration replays, the value does not")
                .isNull();
    }

    @Then("an error names the path that is not on the classpath")
    public void anErrorNamesThePathThatIsNotOnTheClasspath() {
        Outcome.ClasspathRemovalRefused refused =
                fixture.lastOutcomeOfType(Outcome.ClasspathRemovalRefused.class);
        assertThat(refused.path()).contains(entry.getFileName().toString());
        assertThat(refused.reason()).isNotBlank();
        assertThat(refused.broken()).isEmpty();
    }

    private void snapshotBeforeRemoval() {
        definitionsBeforeRemoval = activeDefinitions();
        factCountBeforeRemoval = fixture.factCount();
    }

    /** Every active snippet as {@code id:text}, read through the shell's own store. */
    private List<String> activeDefinitions() {
        return fixture.shell().snippetStore().all().stream()
                .filter(snippet -> snippet.status()
                        == dev.kierat.drlshell.definitions.SnippetStatus.ACTIVE)
                .map(snippet -> snippet.id().value() + ":" + snippet.verbatimSource())
                .toList();
    }

    // ----------------------------------------------------------------------------------- helpers

    private String resolvedEntry() {
        return entry.toAbsolutePath().normalize().toString();
    }

    private String resolvedSecondEntry() {
        return secondEntry.toAbsolutePath().normalize().toString();
    }

    private static void deleteRecursively(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted((a, b) -> b.compareTo(a)).toList()) {
                Files.delete(path);
            }
        }
    }

    /**
     * The classpath as the shell itself reports it - read through {@code /classpath}, never a
     * test-only seam into {@code RuleBase}. Submitting a command inside an assertion moves
     * {@code lastOutcome} on, which is exactly why the steps above read theirs through {@link
     * ShellFixture#lastOutcomeOfType} instead.
     */
    private List<String> currentClasspath() {
        fixture.submit("/classpath");
        return ((Outcome.ClasspathListed) fixture.lastOutcome()).entries();
    }

    /**
     * The precondition every scenario here depends on: the class must genuinely be absent from
     * the test JVM's own classpath, or the scenario proves nothing (see this class's Javadoc).
     */
    private static boolean classIsInvisibleToTheTestJvm(String binaryName) {
        try {
            Class.forName(binaryName, false, ExtendClasspathSteps.class.getClassLoader());
            return false;
        } catch (ClassNotFoundException expected) {
            return true;
        }
    }
}
