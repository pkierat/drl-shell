package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Collectors;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.fixtures.FakeConnector;

/**
 * Steps for {@code features/know-what-an-attached-session-will-not-do.feature} - {@code US-43}
 * (post-M19 review, {@code Y9}).
 */
public class AttachedCapabilitySteps {

    private final SessionRouterFixture fixture;
    private final AttachmentFixture service;

    public AttachedCapabilitySteps(SessionRouterFixture fixture, AttachmentFixture service) {
        this.fixture = fixture;
        this.service = service;
    }

    @Given("a service holding facts {string} and {string}")
    public void aServiceHoldingFacts(String first, String second) {
        service.engine().addFact(first);
        service.engine().addFact(second);
    }

    @Given("I am addressing an attachment to it")
    public void iAmAddressingAnAttachmentToIt() {
        fixture.registerConnector(FakeConnector.attaching("fake", service.engine()));
        fixture.submit("/connect service:1 --mode read-write --alias api");
        fixture.submit("/session api");
        fixture.submit("/set ask none");
    }

    @Given("I switch back to the local session")
    public void iSwitchBackToTheLocalSession() {
        fixture.submit("/session 1");
    }

    @When("I run {string}, which needs content only a local session has")
    public void iRunACommandNeedingLocalContent(String line) {
        fixture.submit(line);
    }

    @When("I run {string}")
    public void iRun(String line) {
        fixture.submit(line);
    }

    @When("I ask for help")
    public void iAskForHelp() {
        fixture.submit("/help");
    }

    @When("I ask for help addressed at the attachment")
    public void iAskForHelpAddressedAtTheAttachment() {
        fixture.submit("/help --session api");
    }

    @Then("it reports why, and names commands that are available instead")
    public void itReportsWhyAndNamesWhatIsAvailable() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandUnavailable.class, unavailable -> {
            assertThat(unavailable.reason()).isNotBlank();
            assertThat(unavailable.availableInstead()).isNotEmpty();
        });
    }

    @Then("nothing about the session changed")
    public void nothingAboutTheSessionChanged() {
        assertThat(service.engine().factCount()).isEqualTo(2);
    }

    @Then("the facts are filtered by the shell rather than by the engine")
    public void theFactsAreFilteredByTheShell() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).hasSize(1));
    }

    @Then("the answer says so, naming what that filter cannot do")
    public void theAnswerNamesWhatTheFilterCannotDo() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.reducedNote().orElseThrow())
                        .contains("this shell").contains("no joins").contains("no eval"));
    }

    @Then("the fact is retracted, and the answer says the match was the shell's own")
    public void theFactIsRetractedAndTheAnswerSaysTheMatchWasTheShells() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Retracted.class,
                retracted -> assertThat(retracted.reducedNote().orElseThrow()).contains("this shell"));
    }

    @Then("the other fact is still live")
    public void theOtherFactIsStillLive() {
        assertThat(service.engine().factCount()).isEqualTo(1);
    }

    @Then("{string} is marked reduced, {string} is marked unavailable, and {string} is marked available")
    public void commandsAreMarked(String reduced, String unavailable, String available) {
        Map<String, Outcome.CommandAvailabilityMark> marks = marks();
        assertThat(marks).containsEntry(name(reduced), Outcome.CommandAvailabilityMark.REDUCED);
        assertThat(marks).containsEntry(name(unavailable), Outcome.CommandAvailabilityMark.UNAVAILABLE);
        assertThat(marks).containsEntry(name(available), Outcome.CommandAvailabilityMark.AVAILABLE);
    }

    @Then("{string} is marked unavailable, describing the attachment rather than the session I am in")
    public void theAddressedSessionsMarkingIsShown(String command) {
        assertThat(marks()).containsEntry(name(command), Outcome.CommandAvailabilityMark.UNAVAILABLE);
    }

    @Then("the answer names the session it came from")
    public void theAnswerNamesTheSessionItCameFrom() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandUnavailable.class,
                unavailable -> assertThat(unavailable.sessionAlias()).contains("api"));
    }

    @Then("every command is available, exactly as it is in a shell with no attachment at all")
    public void everyCommandIsAvailable() {
        // M24 T-7 / d-local: watch is the one deliberate exception even on a plain local
        // session (it needs Primitive.AWAIT, which LocalEngine alone among every primitive
        // declines) - "exactly as it is in a shell with no attachment at all" still holds,
        // since that baseline shell marks watch unavailable too.
        Map<String, Outcome.CommandAvailabilityMark> marks = new java.util.LinkedHashMap<>(marks());
        marks.remove("watch");
        assertThat(marks.values()).containsOnly(Outcome.CommandAvailabilityMark.AVAILABLE);
    }

    private Map<String, Outcome.CommandAvailabilityMark> marks() {
        Outcome outcome = fixture.lastOutcome();
        assertThat(outcome).isInstanceOf(Outcome.CommandsListed.class);
        return ((Outcome.CommandsListed) outcome).commands().stream()
                .collect(Collectors.toMap(Outcome.CommandSummary::name,
                        Outcome.CommandSummary::availability, (first, second) -> first));
    }

    private static String name(String slashed) {
        return slashed.startsWith("/") ? slashed.substring(1) : slashed;
    }
}
