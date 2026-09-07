package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.SessionId;
import dev.kierat.drlshell.Shell;

/** Steps for {@code features/many-sessions.feature} - {@code US-55}'s {@code T-3} subset. */
public class ManySessionsSteps {

    private final SessionFixture fixture;
    private SessionId otherId;

    public ManySessionsSteps(SessionFixture fixture) {
        this.fixture = fixture;
    }

    @When("I list the live sessions")
    public void iListTheLiveSessions() {
        fixture.submit("/session");
    }

    @Then("exactly one session is listed")
    public void exactlyOneSessionIsListed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionsListed.class,
                listed -> assertThat(listed.sessions()).hasSize(1));
    }

    @Then("it is the one addressed")
    public void itIsTheOneAddressed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionsListed.class,
                listed -> assertThat(listed.sessions().get(0).current()).isTrue());
    }

    @Given("a fact is already live in the addressed session")
    public void aFactIsAlreadyLiveInTheAddressedSession() {
        fixture.registry().currentShell().ruleBase().session().insert("in-first-session");
    }

    @When("I ask for a new local session")
    public void iAskForANewLocalSession() {
        fixture.submit("/session new");
    }

    @Then("the new session holds no facts of its own")
    public void theNewSessionHoldsNoFactsOfItsOwn() {
        SessionId id = ((Outcome.SessionCreated) fixture.lastOutcome()).id();
        Shell newShell = fixture.registry().shellOf(id).orElseThrow();
        assertThat(newShell.ruleBase().session().getFactCount()).isZero();
    }

    @Then("the session I was in still holds its own fact")
    public void theSessionIWasInStillHoldsItsOwnFact() {
        assertThat(fixture.registry().currentShell().ruleBase().session().getFactCount()).isEqualTo(1);
    }

    @Then("the session I was in is still the one addressed")
    public void theSessionIWasInIsStillTheOneAddressed() {
        assertThat(fixture.registry().current()).isEqualTo(new SessionId(1));
    }

    @Given("a second local session exists")
    public void aSecondLocalSessionExists() {
        fixture.submit("/session new");
        otherId = ((Outcome.SessionCreated) fixture.lastOutcome()).id();
    }

    @When("I switch the address to the other session")
    public void iSwitchTheAddressToTheOtherSession() {
        fixture.submit("/session " + otherId.value());
    }

    @Then("the switch is reported, naming the session now addressed")
    public void theSwitchIsReportedNamingTheSessionNowAddressed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionSwitched.class,
                switched -> assertThat(switched.id()).isEqualTo(otherId));
    }

    @Then("the newly addressed session is the one now current")
    public void theNewlyAddressedSessionIsTheOneNowCurrent() {
        assertThat(fixture.registry().current()).isEqualTo(otherId);
    }

    @When("I try to address a session that is not live")
    public void iTryToAddressASessionThatIsNotLive() {
        fixture.submit("/session 999");
    }

    @Then("it is refused, naming every session that is live")
    public void itIsRefusedNamingEverySessionThatIsLive() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.UnknownSession.class,
                unknown -> assertThat(unknown.live()).isNotEmpty());
    }

    @Then("the address does not change")
    public void theAddressDoesNotChange() {
        assertThat(fixture.registry().current()).isEqualTo(new SessionId(1));
    }

    @When("I create a new session aliased {string}")
    public void iCreateANewSessionAliased(String alias) {
        fixture.submit("/session new --alias " + alias);
    }

    @Then("its alias may be used to address it")
    public void itsAliasMayBeUsedToAddressIt() {
        Outcome.SessionCreated created = (Outcome.SessionCreated) fixture.lastOutcome();
        fixture.submit("/session " + created.alias().orElseThrow());
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionSwitched.class,
                switched -> assertThat(switched.id()).isEqualTo(created.id()));
    }

    @Then("the session listing shows both its id and its alias")
    public void theSessionListingShowsBothItsIdAndItsAlias() {
        fixture.submit("/session");
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionsListed.class,
                listed -> assertThat(listed.sessions()).anySatisfy(row -> assertThat(row.alias()).contains("api")));
    }

    @When("I try to create a new session aliased {string}")
    public void iTryToCreateANewSessionAliased(String alias) {
        fixture.submit("/session new --alias " + alias);
    }

    @Then("it is refused, naming what is wrong with it")
    public void itIsRefusedNamingWhatIsWrongWithIt() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionAliasRefused.class,
                refused -> assertThat(refused.reason()).isNotBlank());
    }

    @Then("no session was created")
    public void noSessionWasCreated() {
        assertThat(fixture.registry().size()).isEqualTo(1);
    }

    @When("I rename it to {string}")
    public void iRenameItTo(String alias) {
        fixture.submit("/session rename " + otherId.value() + " " + alias);
    }

    @Then("the alias {string} may be used to address it")
    public void theAliasMayBeUsedToAddressIt(String alias) {
        fixture.submit("/session " + alias);
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionSwitched.class,
                switched -> assertThat(switched.id()).isEqualTo(otherId));
    }

    @When("I close the session I am not addressing")
    public void iCloseTheSessionIAmNotAddressing() {
        fixture.submit("/session close " + otherId.value());
    }

    @Then("it is no longer among the live sessions")
    public void itIsNoLongerAmongTheLiveSessions() {
        assertThat(fixture.registry().shellOf(otherId)).isEmpty();
    }

    @When("I close the session now addressed")
    public void iCloseTheSessionNowAddressed() {
        fixture.submit("/session close " + otherId.value());
    }

    @Then("the shell tells me which session is now addressed")
    public void theShellTellsMeWhichSessionIsNowAddressed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.SessionClosed.class,
                closed -> assertThat(closed.newCurrent()).contains(new SessionId(1)));
    }

    @When("I try to close the only live session")
    public void iTryToCloseTheOnlyLiveSession() {
        fixture.submit("/session close 1");
    }

    @Then("it is refused, saying a shell always has a session")
    public void itIsRefusedSayingAShellAlwaysHasASession() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.LastSessionCannotBeClosed.class);
    }

    @Then("it is still listed")
    public void itIsStillListed() {
        assertThat(fixture.registry().size()).isEqualTo(1);
    }
}
