package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.command.CommandAvailability;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.Primitive;

/** Steps for {@code features/confirm-every-write.feature} - {@code US-57}. */
public class ConfirmEveryWriteSteps {

    private final SessionRouterFixture fixture;
    private final AttachmentFixture service;
    public ConfirmEveryWriteSteps(SessionRouterFixture fixture, AttachmentFixture service) {
        this.fixture = fixture;
        this.service = service;
    }

    @Given("a service I am attached to")
    public void aServiceIAmAttachedTo() {
        service.engine().addFact("Ann");
        fixture.registerConnector(FakeConnector.attaching("fake", service.engine()));
        fixture.submit("/connect service:1 --mode read-write --alias api");
        fixture.submit("/session api");
    }

    @Given("the service declares a global {string}")
    public void theServiceDeclaresAGlobal(String name) {
        service.engine().declareGlobal(name);
    }

    @Given("the confirmation policy is {string}")
    public void theConfirmationPolicyIs(String policy) {
        fixture.submit("/set ask " + policy);
    }

    @Given("I switch to the local session and declare a type")
    public void iSwitchToTheLocalSessionAndDeclareAType() {
        fixture.submit("/session 1");
        fixture.submit("declare Person\n    name : String\nend");
    }

    @When("I insert a fact")
    public void iInsertAFact() {
        fixture.submit("/insert Person(name = \"Bo\")");
    }

    @When("I insert a fact with {string}")
    public void iInsertAFactWith(String flag) {
        fixture.submit("/insert " + flag + " Person(name = \"Bo\")");
    }

    @When("I fire the rules")
    public void iFireTheRules() {
        fixture.submit("/fire");
    }

    @When("I assign {string} to the global {string}")
    public void iAssignToTheGlobal(String value, String name) {
        fixture.submit("/global " + name + " = " + value);
    }

    @When("I answer the question with {string}")
    public void iAnswerTheQuestionWith(String answer) {
        fixture.submit(answer);
    }

    @When("I run {string} against the attachment")
    public void iRunAgainstTheAttachment(String line) {
        fixture.submit(line);
    }

    @Then("I am asked to confirm, and the question names the value")
    public void iAmAskedAndTheQuestionNamesTheValue() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                confirmation -> assertThat(confirmation.action()).contains("Person(name = \"Bo\")"));
    }

    @Then("I am asked to confirm, and the question says the effect cannot be previewed")
    public void iAmAskedAndTheQuestionSaysTheEffectCannotBePreviewed() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                confirmation -> {
                    assertThat(confirmation.action()).contains("this engine's own rules do");
                    assertThat(confirmation.affectedFacts()).isEmpty();
                });
    }

    @Then("I am asked to confirm, and the question names the global and the value")
    public void iAmAskedAndTheQuestionNamesTheGlobal() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                confirmation -> assertThat(confirmation.action()).contains("tax").contains("0.2"));
    }

    @Then("nothing has been inserted until I answer")
    public void nothingHasBeenInsertedUntilIAnswer() {
        assertThat(service.engine().factCount()).isEqualTo(1);
    }

    @Then("nothing has fired until I answer")
    public void nothingHasFiredUntilIAnswer() {
        assertThat(service.engine().fires()).isZero();
    }

    @Then("the global still holds its previous value")
    public void theGlobalStillHoldsItsPreviousValue() {
        assertThat(service.engine().globalValue("tax")).isEqualTo("null");
    }

    @Then("the fact is in the service's working memory")
    public void theFactIsInTheServicesWorkingMemory() {
        assertThat(service.engine().factCount()).isEqualTo(2);
    }

    @Then("nothing is asked")
    public void nothingIsAsked() {
        assertThat(fixture.lastOutcome()).isNotInstanceOf(Outcome.ConfirmationRequired.class);
    }

    @Then("the write happens without a question")
    public void theWriteHappensWithoutAQuestion() {
        assertThat(fixture.lastOutcome())
                .isNotInstanceOf(Outcome.ConfirmationRequired.class)
                .isInstanceOf(Outcome.Inserted.class);
    }

    @When("I run every command that declares one of the engine's write primitives")
    public void iRunEveryMutatingCommand() {
        // One representative invocation per mutating command, keyed by name. A command added to
        // the registry with a write primitive and no line here fails the assertion below by name.
        Map<String, String> invocations = new LinkedHashMap<>();
        invocations.put("insert", "/insert Person(name = \"Cy\")");
        invocations.put("update", "/update $1 Person(name = \"Cy\")");
        invocations.put("delete", "/delete $1");
        invocations.put("fire", "/fire");
        invocations.put("global", "/global tax = 0.2");

        fixture.submit("/set ask all");
        service.engine().declareGlobal("tax");
        Set<String> mutating = new LinkedHashSet<>();
        for (ShellCommand command : fixture.registry().currentShell().commandRegistry().all()) {
            Set<Primitive> writes = new LinkedHashSet<>(command.requires());
            writes.retainAll(CommandAvailability.WRITE_PRIMITIVES);
            if (!writes.isEmpty()) {
                mutating.add(command.name());
            }
        }
        assertThat(mutating)
                .as("every mutating command has a representative invocation in this step")
                .isEqualTo(invocations.keySet());

        unasked.clear();
        for (Map.Entry<String, String> invocation : invocations.entrySet()) {
            fixture.submit(invocation.getValue());
            if (!(fixture.lastOutcome() instanceof Outcome.ConfirmationRequired)) {
                unasked.add(invocation.getKey());
            } else {
                fixture.submit("no");
            }
        }
    }

    private final List<String> unasked = new ArrayList<>();

    @Then("each one of them asked before it changed anything")
    public void eachOneOfThemAsked() {
        assertThat(unasked).as("mutating commands that did not ask").isEmpty();
        assertThat(service.engine().factCount()).as("and nothing was changed, since each was declined").isEqualTo(1);
        assertThat(service.engine().fires()).isZero();
        assertThat(service.engine().globalValue("tax")).isEqualTo("null");
    }
}
