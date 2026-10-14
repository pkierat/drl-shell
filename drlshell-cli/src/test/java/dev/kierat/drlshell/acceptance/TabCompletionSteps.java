package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.jline.reader.Candidate;
import org.jline.reader.CompletingParsedLine;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.ParsedLine;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.ShellCompleter;
import dev.kierat.drlshell.TypeNameIndex;
import dev.kierat.drlshell.engine.SessionClassLoader;
import dev.kierat.drlshell.fixtures.CompiledClasses;

/**
 * Steps for {@code features/tab-completion.feature}.
 *
 * <p>Every "press Tab" step calls {@link ShellCompleter#complete} directly rather than
 * simulating a keypress, for the reason the feature file's own header comment states - a
 * dumb/streams-backed {@code Terminal} cannot receive a real Tab key event, the identical
 * limitation {@code browse-command-history.feature} already recorded for arrow-key recall.
 */
public class TabCompletionSteps {

    private final ShellFixture fixture;
    private final Path sandboxDir;
    private final Terminal terminal;
    private final LineReader reader;
    private List<Candidate> candidates = List.of();
    private String typedLine = "";
    private ParsedLine parsedLine;
    private long elapsedMillis;

    public TabCompletionSteps(ShellFixture fixture) throws IOException {
        this.fixture = fixture;
        this.sandboxDir = Files.createTempDirectory("tab-completion");
        // A real (dumb) Terminal/LineReader pair, needed only because org.jline.builtins
        // .Completers.FileNameCompleter dereferences its own `reader` argument - this class
        // never reads a line through it, exactly as ShellCompleter itself never does either.
        // Empty streams, the same InteractiveDriverTest rig uses: nothing here ever calls
        // readLine(), so there is nothing to feed and nothing to capture.
        this.terminal = TerminalBuilder.builder()
                .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                .system(false)
                .dumb(true)
                .build();
        this.reader = LineReaderBuilder.builder().terminal(terminal).build();
    }

    @After
    public void cleanUp() throws IOException {
        terminal.close();
        try (var paths = Files.walk(sandboxDir)) {
            paths.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best effort only
                }
            });
        }
    }

    @Given("a file {string} exists in the completion sandbox directory")
    public void aFileExistsInTheCompletionSandboxDirectory(String fileName) throws IOException {
        Files.writeString(sandboxDir.resolve(fileName), "");
    }

    @Given("the completion sandbox directory is on the session classpath")
    public void theSandboxDirectoryIsOnTheSessionClasspath() {
        fixture.submit("/classpath add " + sandboxDir);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ClasspathExtended.class);
    }

    /**
     * {@code /classpath remove} completes from the entries the session actually carries, never
     * from the filesystem: an offer the command could only refuse is worse than no offer.
     */
    @Then("the sandbox directory is offered as a removable entry")
    public void theSandboxDirectoryIsOfferedAsARemovableEntry() {
        assertThat(candidates.stream().map(Candidate::value))
                .contains(sandboxDir.toAbsolutePath().normalize().toString());
    }

    @When("I press Tab after typing {string}")
    public void iPressTabAfterTyping(String typedSoFar) {
        String line = typedSoFar.replace("<dir>", sandboxDir.toString());
        ShellCompleter completer = new ShellCompleter(fixture.shell());
        // The parser the interactive reader is built with, so words split and escape as they do there.
        ParsedLine parsedLine = ShellCompleter.parser().parse(line, line.length());
        this.typedLine = line;
        this.parsedLine = parsedLine;
        List<Candidate> collected = new ArrayList<>();
        long start = System.nanoTime();
        completer.complete(reader, parsedLine, collected);
        elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        // What a real terminal shows, not what the completer returned: JLine keeps only the
        // candidates whose value starts with the word before the cursor, as its own parser splits
        // words. Calling the completer directly skips that filter, which is how field completion
        // after "Person(" passed here while a real terminal offered nothing (US-33, 1.3.0).
        String wordBeforeCursor = parsedLine.word().substring(0, parsedLine.wordCursor());
        this.candidates = collected.stream()
                .filter(candidate -> candidate.value().startsWith(wordBeforeCursor))
                .toList();
    }

    /** Matched on what the candidate list displays, which is what the author reads. */
    @Then("{string} is offered")
    public void isOffered(String expected) {
        assertThat(candidates.stream().map(Candidate::displ))
                .as("candidates a terminal would show for the typed prefix")
                .contains(expected);
    }

    /**
     * What choosing a candidate leaves on the line, computed the way JLine inserts it: the raw
     * word replaced by the parser's escaped value, and a space after a candidate marked complete.
     */
    @Then("choosing {string} leaves the line {string}")
    public void choosingLeavesTheLine(String displayed, String expectedLine) {
        Candidate chosen = candidates.stream().filter(candidate -> candidate.displ().equals(displayed))
                .findFirst().orElseThrow();
        CompletingParsedLine completing = (CompletingParsedLine) parsedLine;
        String inserted = completing.escape(chosen.value(), chosen.complete()) + (chosen.complete() ? " " : "");
        String kept = typedLine.substring(0, typedLine.length() - completing.rawWordCursor());
        assertThat(kept + inserted).isEqualTo(expectedLine);
    }

    @Then("{string} is not offered")
    public void isNotOffered(String unexpected) {
        assertThat(candidates.stream().map(Candidate::displ)).doesNotContain(unexpected);
    }

    @Then("a path ending with {string} is offered")
    public void aPathEndingWithIsOffered(String suffix) {
        assertThat(candidates.stream().map(Candidate::value))
                .as("candidates: %s", candidates)
                .anyMatch(value -> value.endsWith(suffix));
    }

    // ---------------------------------------------------------------- US-37: pending definitions

    @Given("a type {string} with a field {string} has been declared")
    public void aTypeWithAFieldHasBeenDeclared(String type, String field) {
        fixture.submit("declare " + type + "\n    " + field + " : int\n    note : String\nend");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.Defined.class);
    }

    @Given("a pending rule whose name has been typed and whose \"when\" has not")
    public void aPendingRuleBeforeWhen() {
        typePending("rule \"r\"");
    }

    @Given("a pending rule whose \"when\" has been typed")
    public void aPendingRuleAfterWhen() {
        typePending("rule \"r\"", "when");
    }

    @Given("a pending rule whose \"then\" has been typed")
    public void aPendingRuleAfterThen() {
        typePending("rule \"r\"", "when", "    $o : Order()", "then");
    }

    @Given("a pending {string} with one field typed")
    public void aPendingDeclarationWithOneField(String header) {
        typePending(header, "    id : int");
    }

    @Then("nothing is offered")
    public void nothingIsOffered() {
        assertThat(candidates).isEmpty();
    }

    /** Each line through Shell.execute, as typed, leaving the definition pending. */
    private void typePending(String... lines) {
        for (String line : lines) {
            fixture.shell().execute(line);
        }
        assertThat(fixture.shell().isPending()).as("the definition is still being typed").isTrue();
    }

    // ------------------------------------------------------- US-38: types the classpath carries

    private Path addedJar;

    @Given("a jar holding {string} has been added with {string}")
    public void aJarHoldingHasBeenAdded(String binaryName, String command) {
        String packageName = binaryName.substring(0, binaryName.lastIndexOf('.'));
        String simpleName = binaryName.substring(binaryName.lastIndexOf('.') + 1);
        addedJar = CompiledClasses.intoJar(sandboxDir, "types.jar", binaryName,
                "package " + packageName + "; public class " + simpleName + " { }");
        fixture.submit(command + " " + addedJar);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ClasspathExtended.class);
        indexIsUpToDate();
    }

    @Given("a class {string} whose static initializer leaves a mark is on the session classpath")
    public void aClassWhoseStaticInitializerLeavesAMark(String binaryName) {
        String packageName = binaryName.substring(0, binaryName.lastIndexOf('.'));
        String simpleName = binaryName.substring(binaryName.lastIndexOf('.') + 1);
        System.clearProperty(MARK);
        Path classes = CompiledClasses.intoDirectory(sandboxDir, binaryName, "package " + packageName
                + "; public class " + simpleName + " { static { System.setProperty(\"" + MARK + "\", \"ran\"); } }");
        fixture.submit("/classpath add " + classes);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ClasspathExtended.class);
        indexIsUpToDate();
    }

    @When("that jar is taken back with {string}")
    public void thatJarIsTakenBack(String command) {
        fixture.submit(command + " " + addedJar);
        assertThat(fixture.lastOutcome()).isNotInstanceOf(Outcome.Rejected.class);
        indexIsUpToDate();
    }

    @Then("{string} has not been loaded and its static initializer has not run")
    public void hasNotBeenLoaded(String binaryName) {
        assertThat(((SessionClassLoader) fixture.shell().sessionClassLoader()).hasLoaded(binaryName)).isFalse();
        assertThat(System.getProperty(MARK)).isNull();
    }

    private static final String MARK = "drlshell.us38.static-initializer";

    /**
     * What the interactive driver does after every line: tell the index the session's classpath,
     * and let it work. Waited for here only so a scenario is deterministic; the prompt never waits,
     * which TypeNameIndexTest proves.
     */
    private void indexIsUpToDate() {
        TypeNameIndex.shared().track(fixture.shell().classpathEntries());
        TypeNameIndex.shared().awaitIdle();
    }

    @Then("no path ending with {string} is offered")
    public void noPathEndingWithIsOffered(String suffix) {
        assertThat(candidates.stream().map(Candidate::value))
                .as("candidates: %s", candidates)
                .noneMatch(value -> value.endsWith(suffix));
    }

    @Then("the completion call returns promptly")
    public void theCompletionCallReturnsPromptly() {
        assertThat(elapsedMillis).isLessThan(200);
    }

    @Then("the session is unchanged by completion")
    public void theSessionIsUnchangedByCompletion() {
        Outcome after = fixture.shell().execute("/facts").orElseThrow();
        assertThat(after).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).hasSize(1));
    }
}
