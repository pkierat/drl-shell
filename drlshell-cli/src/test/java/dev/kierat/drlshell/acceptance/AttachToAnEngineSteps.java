package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.Connector;

/** Steps for {@code features/attach-to-an-engine.feature} - {@code US-42} (post-M19 review, {@code Y9}). */
public class AttachToAnEngineSteps {

    private final SessionRouterFixture fixture;
    private final AttachmentFixture service;
    private Connector connector;
    private int factsBefore;

    public AttachToAnEngineSteps(SessionRouterFixture fixture, AttachmentFixture service) {
        this.fixture = fixture;
        this.service = service;
    }

    @Given("a service holding a fact {string}")
    public void aServiceHoldingAFact(String name) {
        service.engine().addFact(name);
        connector = FakeConnector.attaching("fake", service.engine());
    }

    @Given("the connector refuses with {string}")
    public void theConnectorRefusesWith(String reason) {
        connector = FakeConnector.refusing("fake", reason);
    }

    @Given("a connector that offers read-only alone")
    public void aConnectorThatOffersReadOnlyAlone() {
        connector = FakeConnector.readOnlyOnly("fake", service.engine());
    }

    @Given("the service is read-only")
    public void theServiceIsReadOnly() {
        service.engine().beReadOnly();
    }

    @Given("the service is doing no work at all")
    public void theServiceIsDoingNoWorkAtAll() {
        service.engine().fail(AttachmentFixture.Fault.IDLE);
    }

    @Given("the service becomes unreachable")
    public void theServiceBecomesUnreachable() {
        service.engine().fail(AttachmentFixture.Fault.UNREACHABLE);
    }

    @Given("a local session holding a declared type and a fact")
    public void aLocalSessionHoldingADeclaredTypeAndAFact() {
        fixture.submit("/session rename 1 scratch");
        fixture.submit("declare Person\n    name : String\nend");
        fixture.submit("/insert --force Person(name = \"local\")");
    }

    @When("I attach to the service")
    public void iAttachToTheService() {
        attach("read-write", "");
    }

    @When("I attach to the service in {string} mode")
    public void iAttachToTheServiceInMode(String mode) {
        attach(mode, "");
    }

    @When("I attach to the service with the alias {string}")
    public void iAttachToTheServiceWithTheAlias(String alias) {
        attach("read-write", " --alias " + alias);
    }

    private void attach(String mode, String aliasClause) {
        fixture.registerConnector(connector);
        factsBefore = service.engine().factCount();
        // The identical line DrlShell's own startup composition builds for --connect.
        fixture.submit("/connect service:1 --mode " + mode + aliasClause);
    }

    @When("the shell composes its startup attachment")
    public void theShellComposesItsStartupAttachment() {
        // Byte for byte the line DrlShell.applyStartupOptions builds for --connect/--mode.
        attach("read-write", "");
    }

    @Then("two sessions are live, and the attachment is one of them")
    public void twoSessionsAreLive() {
        assertThat(fixture.registry().size()).isEqualTo(2);
        fixture.submit("/facts --session 2");
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactsListed.class);
    }

    @When("the service restarts")
    public void theServiceRestarts() {
        service.engine().restart();
    }

    @When("I type {string} at the attachment")
    public void iTypeAtTheAttachment(String line) {
        fixture.submit("/session remote");
        if (fixture.lastOutcome() instanceof Outcome.UnknownSession) {
            // No alias was given by this scenario - the attachment is the newest session.
            fixture.submit("/session 2");
        }
        fixture.submit(line);
    }

    @Then("the attachment is reported, naming the connector, the address and the mode")
    public void theAttachmentIsReported() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Attached.class, attached -> {
            assertThat(attached.connectorName()).isEqualTo("fake");
            assertThat(attached.address()).isEqualTo("service:1");
            assertThat(attached.mode()).isNotNull();
        });
    }

    @Then("the reported mode is {string}")
    public void theReportedModeIs(String mode) {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.Attached.class,
                attached -> assertThat(attached.mode()).isEqualTo(mode.equals("read-only")
                        ? Connector.Mode.READ_ONLY : Connector.Mode.READ_WRITE));
    }

    @Then("the local session is still live, keeps its definitions and its facts, and can still be "
            + "addressed by name")
    public void theLocalSessionIsStillLive() {
        fixture.submit("/facts --session scratch");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).hasSize(1));
        fixture.submit("/types --session scratch");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.TypesListed.class,
                listed -> assertThat(listed.types()).isNotEmpty());
    }

    @Then("commands can be addressed at {string} from then on")
    public void commandsCanBeAddressedAt(String alias) {
        fixture.submit("/facts --session " + alias);
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.FactsListed.class);
    }

    @Then("{string} appears where the sessions are listed")
    public void theAliasAppearsWhereSessionsAreListed(String alias) {
        fixture.submit("/session");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionsListed.class,
                listed -> assertThat(listed.sessions().stream()
                        .map(Outcome.SessionRow::alias).filter(java.util.Objects::nonNull).toList())
                        .contains(alias));
    }

    @Then("the attachment is refused, naming what is wrong with the alias")
    public void theAttachmentIsRefusedNamingTheAlias() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionAliasRefused.class,
                refused -> assertThat(refused.reason()).isNotBlank());
    }

    @Then("the attachment is refused, saying why")
    public void theAttachmentIsRefusedSayingWhy() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ConnectRefused.class,
                refused -> assertThat(refused.reason()).isNotBlank());
    }

    @Then("no connection was opened")
    public void noConnectionWasOpened() {
        assertThat(fixture.registry().size())
                .as("no session was minted, so nothing is addressing a connection")
                .isEqualTo(1);
    }

    @Then("it is refused for being read-only, naming the mode that would permit it")
    public void itIsRefusedForBeingReadOnly() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandUnavailable.class,
                unavailable -> assertThat(unavailable.reason())
                        .contains("read-only").contains("read-write"));
    }

    @Then("nothing on the service changed")
    public void nothingOnTheServiceChanged() {
        assertThat(service.engine().factCount()).isEqualTo(factsBefore);
    }

    @Then("the shell reports that the service is idle, within a stated bound")
    public void theShellReportsTheServiceIsIdle() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.EngineIdle.class,
                idle -> assertThat(idle.message()).containsIgnoringCase("ms"));
    }

    @Then("the failure is reported as the engine being unreachable")
    public void theFailureIsReportedAsUnreachable() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.EngineUnavailable.class);
    }

    @Then("no local state claims a change that did not happen")
    public void noLocalStateClaimsAChange() {
        assertThat(fixture.lastOutcome().isFailure())
                .as("the command reported failure rather than a success it did not have")
                .isTrue();
    }

    @Then("it is reported as belonging to a session that no longer exists, never as a retracted fact")
    public void itIsReportedAsStale() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.StaleReference.class,
                stale -> assertThat(stale.message()).contains("no longer exists"));
    }
}
