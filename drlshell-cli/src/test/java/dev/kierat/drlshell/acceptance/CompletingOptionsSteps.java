package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
import org.jline.reader.Parser;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;

import dev.kierat.drlshell.SessionAwareCompleter;
import dev.kierat.drlshell.ShellCompleter;
import dev.kierat.drlshell.fixtures.FakeConnector;

/**
 * Steps for {@code features/complete-command-options.feature} (US-63),
 * {@code features/complete-option-values.feature} (US-64),
 * {@code features/complete-settings.feature} (US-65) and
 * {@code features/complete-command-arguments.feature} (US-66) - {@code M25 T-8}.
 *
 * <p>Always completes through {@link SessionAwareCompleter} over {@link SessionRouterFixture}'s
 * own registry, never a bare {@code ShellCompleter} over a second, unrelated {@link
 * ShellFixture} - one session's worth of state, addressable, attachable and readable from every
 * step here, which is what lets the same class cover a plain local scenario and an attached one.
 * {@code SessionRouterFixture}/{@code AttachmentFixture} are the identical shared fixtures
 * {@code attach-to-an-engine.feature} already uses, reused rather than reinvented - {@code
 * "I attach to the service"} is that feature's own step, still valid here since both point at the
 * same fixture types.
 */
public class CompletingOptionsSteps {

    private final SessionRouterFixture fixture;
    private final AttachmentFixture service;
    private final Terminal terminal;
    private final LineReader reader;
    private List<Candidate> candidates = List.of();

    public CompletingOptionsSteps(SessionRouterFixture fixture, AttachmentFixture service) throws IOException {
        this.fixture = fixture;
        this.service = service;
        this.terminal = TerminalBuilder.builder()
                .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                .system(false)
                .dumb(true)
                .build();
        this.reader = LineReaderBuilder.builder().terminal(terminal).build();
    }

    @After
    public void closeTerminal() throws IOException {
        terminal.close();
    }

    @Given("the session holds:")
    public void theSessionHolds(String definition) {
        fixture.submit(definition);
    }

    @Given("a connector named {string} is registered")
    public void aConnectorNamedIsRegistered(String name) {
        fixture.registerConnector(FakeConnector.attaching(name, service.engine()));
    }

    @When("I switch to session {string}")
    public void iSwitchToSession(String target) {
        fixture.submit("/session " + target);
    }

    @When("I complete {string}")
    public void iComplete(String typedSoFar) {
        SessionAwareCompleter completer = new SessionAwareCompleter(fixture.registry());
        // Parsed as a Tab press parses it, then filtered as JLine filters it: by the word before the
        // cursor, which a candidate aligned to that word (ShellCompleter.alignedWithWord) survives.
        ParsedLine parsedLine = ShellCompleter.parser()
                .parse(typedSoFar, typedSoFar.length(), Parser.ParseContext.COMPLETE);
        List<Candidate> collected = new ArrayList<>();
        completer.complete(reader, parsedLine, collected);
        String wordBeforeCursor = parsedLine.word().substring(0, parsedLine.wordCursor());
        this.candidates = collected.stream()
                .filter(candidate -> candidate.value().startsWith(wordBeforeCursor))
                .toList();
    }

    @Then("{string} is among the candidates")
    public void isAmongTheCandidates(String expected) {
        assertThat(candidates.stream().map(Candidate::displ))
                .as("candidates: %s", candidates)
                .contains(expected);
    }

    @Then("{string} is not among the candidates")
    public void isNotAmongTheCandidates(String unexpected) {
        assertThat(candidates.stream().map(Candidate::displ)).doesNotContain(unexpected);
    }

    @Then("no candidates are offered")
    public void noCandidatesAreOffered() {
        assertThat(candidates).isEmpty();
    }
}
