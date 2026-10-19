package dev.kierat.drlshell.jdi.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;

/** Steps for the listing features: a service, a shell attached to it, and what a listing says. */
public class ListingSteps {

    private final ListingFixture fixture;

    public ListingSteps(ListingFixture fixture) {
        this.fixture = fixture;
    }

    @After
    public void close() {
        fixture.close();
    }

    @Given("a working service holding {int} Person facts")
    public void aWorkingServiceHolding(int facts) throws Exception {
        fixture.startService(facts, true, null);
    }

    @Given("a quiet service holding {int} Person facts")
    public void aQuietServiceHolding(int facts) throws Exception {
        fixture.startService(facts, false, null);
    }

    @Given("a working service holding {int} Person facts and the String fact {string}")
    public void aWorkingServiceHoldingAndAString(int facts, String value) throws Exception {
        fixture.startService(facts, true, value);
    }

    @Given("a quiet service holding {int} Person facts and the String fact {string}")
    public void aQuietServiceHoldingAndAString(int facts, String value) throws Exception {
        fixture.startService(facts, false, value);
    }

    @Given("the shell is attached to it")
    public void theShellIsAttached() throws InterruptedException {
        fixture.attach();
    }

    /** How an author reaches a quiet service's frozen read: wait briefly, rather than for it to work. */
    @Given("the shell waits at most {string} for the service")
    public void theShellWaitsAtMost(String duration) {
        fixture.submit("/set wait " + duration);
    }

    @Given("a local session holding {int} facts of type {string}")
    public void aLocalSessionHolding(int facts, String type) {
        fixture.submit("declare " + type + "\n    total : int\nend");
        for (int i = 0; i < facts; i++) {
            fixture.submit("/insert " + type + "(total = " + i + ")");
        }
    }

    @When("I type {string}")
    public void iType(String line) {
        fixture.submit(line);
    }

    @Then("{int} fact(s) of type {string} is/are listed")
    public void factsAreListed(int count, String type) {
        List<Outcome.FactRow> rows = listedRows();
        assertThat(rows).as(fixture.rendered()).hasSize(count);
        assertThat(rows).extracting(Outcome.FactRow::typeName).containsOnly(type);
    }

    @Then("no facts are listed")
    public void noFactsAreListed() {
        assertThat(listedRows()).as(fixture.rendered()).isEmpty();
    }

    /**
     * An engine mints a {@code $N} for each fact it reads, from 1 on a fresh attachment, so a
     * listing that read facts it did not list leaves an id above the number it listed. Holds only
     * for the first read after attaching.
     */
    @Then("no fact it did not list was read")
    public void noFactItDidNotListWasRead() {
        List<Outcome.FactRow> rows = listedRows();
        assertThat(rows).extracting(Outcome.FactRow::handleId).allMatch(id -> id <= rows.size());
    }

    @Then("it is refused with {string}")
    public void itIsRefusedWith(String text) {
        assertThat(fixture.lastOutcome().isFailure()).as(fixture.rendered()).isTrue();
        assertThat(fixture.rendered()).contains(text);
    }

    @Then("the answer says {string}")
    public void theAnswerSays(String text) {
        assertThat(fixture.rendered()).contains(text);
    }

    @Then("the answer does not say {string}")
    public void theAnswerDoesNotSay(String text) {
        assertThat(fixture.rendered()).doesNotContain(text);
    }

    private List<Outcome.FactRow> listedRows() {
        Outcome outcome = fixture.lastOutcome();
        assertThat(outcome).as(fixture.rendered()).isInstanceOf(Outcome.FactsListed.class);
        return ((Outcome.FactsListed) outcome).rows();
    }
}
