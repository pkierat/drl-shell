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
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.ParsedLine;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.ShellCompleter;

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
        ParsedLine parsedLine = new DefaultParser().parse(line, line.length());
        List<Candidate> collected = new ArrayList<>();
        long start = System.nanoTime();
        completer.complete(reader, parsedLine, collected);
        elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        this.candidates = collected;
    }

    @Then("{string} is offered")
    public void isOffered(String expected) {
        assertThat(candidates.stream().map(Candidate::value))
                .as("candidates offered for the typed prefix")
                .contains(expected);
    }

    @Then("{string} is not offered")
    public void isNotOffered(String unexpected) {
        assertThat(candidates.stream().map(Candidate::value)).doesNotContain(unexpected);
    }

    @Then("a path ending with {string} is offered")
    public void aPathEndingWithIsOffered(String suffix) {
        assertThat(candidates.stream().map(Candidate::value))
                .as("candidates: %s", candidates)
                .anyMatch(value -> value.endsWith(suffix));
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
