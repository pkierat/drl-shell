package dev.kierat.drlshell.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.fixtures.FakeConnector;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/** Steps for {@code features/confirm-a-mutation.feature} - {@code US-56}. */
public class ConfirmAMutationSteps {

    private final SessionRouterFixture fixture;
    private MutableEngine attachedEngine;
    private int factId;

    public ConfirmAMutationSteps(SessionRouterFixture fixture) {
        this.fixture = fixture;
    }

    /** A minimal, mutable, in-memory attached engine - {@code Q-14}'s own fixture reused for facts. */
    private static final class MutableEngine implements Engine {
        private final Map<Integer, FactSnapshot> facts = new LinkedHashMap<>();
        private final boolean readOnly;
        private int nextId = 1;

        MutableEngine(boolean readOnly) {
            this.readOnly = readOnly;
        }

        public int addFact(String name) {
            int id = nextId++;
            facts.put(id, new FactSnapshot(new FactRef(id, 0), "Person",
                    List.of(new FactSnapshot.Field("name", "String", "\"" + name + "\""))));
            return id;
        }

        boolean hasFact(int id) {
            return facts.containsKey(id);
        }

        @Override public boolean supports(Primitive primitive) {
            if (readOnly) {
                return primitive == Primitive.FACT || primitive == Primitive.FACTS;
            }
            return primitive == Primitive.FACT || primitive == Primitive.FACTS || primitive == Primitive.DELETE;
        }

        @Override public OptionalLong engineGeneration() {
            return OptionalLong.of(0);
        }

        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            return Optional.ofNullable(facts.get(ref.id()));
        }

        @Override public boolean delete(FactRef ref) {
            return facts.remove(ref.id()) != null;
        }
    }

    @Given("the session I am addressing is {string}")
    public void theSessionIAmAddressingIs(String kind) {
        switch (kind) {
            case "local" -> { /* the session a fresh SessionRouterFixture already starts in */ }
            case "attached, read-write" -> attach(false);
            case "attached, read-only" -> attach(true);
            default -> throw new IllegalArgumentException("unknown kind: " + kind);
        }
    }

    private void attach(boolean readOnly) {
        attachedEngine = new MutableEngine(readOnly);
        FakeConnector connector = readOnly
                ? FakeConnector.readOnlyOnly("fake", attachedEngine)
                : FakeConnector.attaching("fake", attachedEngine);
        fixture.registerConnector(connector);
        fixture.submit("/connect host:1 --mode " + (readOnly ? "read-only" : "read-write") + " --alias remote");
        fixture.submit("/session remote");
    }

    @Given("a fact is live in it")
    // --force on both setup inserts (US-57): /insert now answers to the same standing policy
    // these scenarios set, and a Given that stopped to ask would be proving the wrong command.
    public void aFactIsLiveInIt() {
        if (attachedEngine != null) {
            factId = attachedEngine.addFact("Ann");
        } else {
            fixture.submit("declare Person\n    name : String\nend");
            fixture.submit("/insert --force Person(name = \"Ann\")");
            factId = 1;
        }
    }

    @Given("a shell started with {string}")
    public void aShellStartedWith(String option) {
        assertThat(option).startsWith("--ask=");
        fixture.submit("/set ask " + option.substring("--ask=".length()));
    }

    @When("I delete it")
    public void iDeleteIt() {
        fixture.submit("/delete $" + factId);
    }

    @When("I try to delete it")
    public void iTryToDeleteIt() {
        fixture.submit("/delete $" + factId);
    }

    @When("I delete it with {string}")
    public void iDeleteItWith(String flag) {
        fixture.submit("/delete " + flag + " $" + factId);
    }

    @Given("I have asked to delete it")
    public void iHaveAskedToDeleteIt() {
        fixture.submit("/delete $" + factId);
    }

    @When("I respond {string}")
    public void iRespond(String answer) {
        fixture.submit(answer);
    }

    @When("I set the confirmation policy to {string}")
    public void iSetTheConfirmationPolicyTo(String value) {
        fixture.submit("/set ask " + value);
    }

    @When("I try to set the confirmation policy to {string}")
    public void iTryToSetTheConfirmationPolicyTo(String value) {
        fixture.submit("/set ask " + value);
    }

    @Given("a type with a live fact exists")
    public void aTypeWithALiveFactExists() {
        fixture.submit("declare Person\n    name : String\nend");
        fixture.submit("/insert --force Person(name = \"Ann\")");
    }

    @When("I drop the type")
    public void iDropTheType() {
        fixture.submit("/drop type \"Person\"");
    }

    @Then("I am asked to confirm")
    public void iAmAskedToConfirm() {
        assertThat(fixture.lastOutcome()).isInstanceOf(Outcome.ConfirmationRequired.class);
    }

    @Then("I am not asked to confirm")
    public void iAmNotAskedToConfirm() {
        assertThat(fixture.lastOutcome()).isNotInstanceOf(Outcome.ConfirmationRequired.class);
    }

    @Then("nothing has changed yet")
    public void nothingHasChangedYet() {
        assertThat(attachedEngine.hasFact(factId)).isTrue();
    }

    @Then("the fact is still live")
    public void theFactIsStillLive() {
        assertThat(attachedEngine.hasFact(factId)).isTrue();
    }

    @Then("it happens immediately")
    public void itHappensImmediately() {
        assertThat(fixture.lastOutcome())
                .isNotInstanceOf(Outcome.ConfirmationRequired.class)
                .isInstanceOf(Outcome.Retracted.class);
    }

    @Then("it happens without a question")
    public void itHappensWithoutAQuestion() {
        assertThat(fixture.lastOutcome())
                .isNotInstanceOf(Outcome.ConfirmationRequired.class)
                .isInstanceOf(Outcome.Retracted.class);
        assertThat(attachedEngine.hasFact(factId)).isFalse();
    }

    @Then("it is refused, naming the four recognised values")
    public void itIsRefusedNamingTheFourRecognisedValues() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation())
                        .contains("none").contains("local").contains("remote").contains("all"));
    }

    @Then("I am asked once, and the question names both what is dropped and what is retracted")
    public void iAmAskedOnceAndTheQuestionNamesBothWhatIsDroppedAndWhatIsRetracted() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.ConfirmationRequired.class,
                confirmation -> {
                    assertThat(confirmation.action()).contains("Person");
                    assertThat(confirmation.affectedFacts()).hasSize(1);
                });
    }

    @Then("it is refused for being read-only")
    public void itIsRefusedForBeingReadOnly() {
        assertThat(fixture.lastOutcome()).isInstanceOfSatisfying(Outcome.CommandUnavailable.class,
                unavailable -> assertThat(unavailable.reason()).contains("read-only"));
    }

    @Then("no confirmation was ever asked")
    public void noConfirmationWasEverAsked() {
        assertThat(fixture.lastOutcome()).isNotInstanceOf(Outcome.ConfirmationRequired.class);
        assertThat(attachedEngine.hasFact(factId)).isTrue();
    }
}
