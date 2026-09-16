package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceExtension;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.PendingActivation;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.QueryDescriptor;
import dev.kierat.drlshell.spi.RuleDescriptor;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@code T-6}: per-primitive tests against the real fixture, which is the oracle for every value
 * asserted here - it declared the {@code Person} type, the {@code "grownups"} rule, the {@code
 * "adults"} query and the {@code label} global that make every one of these non-empty.
 */
@ExtendWith(FixtureServiceExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class JdiEngineIT {

    private JdiAttachment attachment;
    private Engine engine;

    @BeforeEach
    void attach(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        attachment = ((AttachOutcome.Attached) outcome).attachment();
        engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
    }

    @AfterEach
    void detach() {
        if (attachment != null) {
            attachment.close();
        }
    }

    @Test
    void describeNamesTheEngineAndAGeneration() {
        Optional<Engine.Description> description = engine.describe();

        assertThat(description).isPresent();
        assertThat(description.get().engineName()).isEqualTo("Drools (attached)");
        OptionalLong generation = engine.engineGeneration();
        assertThat(generation).isPresent();
        assertThat(generation.getAsLong()).isEqualTo(description.get().engineGeneration());
    }

    @Test
    void typesListsTheDeclaredPersonType() {
        List<TypeDescriptor> types = engine.types();

        assertThat(types).extracting(TypeDescriptor::name).contains("Person");
        TypeDescriptor person = types.stream().filter(t -> "Person".equals(t.name())).findFirst().orElseThrow();
        assertThat(person.fields()).extracting("name")
                .containsExactlyInAnyOrder("name", "age", "score", "day", "id");
    }

    @Test
    void factsListsLivePersonFacts() {
        List<FactSnapshot> facts = engine.facts(null);

        assertThat(facts).isNotEmpty();
        assertThat(facts).allSatisfy(fact -> {
            assertThat(fact.typeName()).isEqualTo("Person");
            assertThat(fact.fields()).extracting("name")
                    .containsExactlyInAnyOrder("name", "age", "score", "day", "id");
        });
    }

    @Test
    void rulesListsGrownupsButNeverTheAdultsQuery() {
        List<RuleDescriptor> rules = engine.rules();

        assertThat(rules).extracting(RuleDescriptor::name).contains("grownups");
        assertThat(rules).extracting(RuleDescriptor::name).doesNotContain("adults");
        RuleDescriptor grownups = rules.stream().filter(r -> "grownups".equals(r.name())).findFirst().orElseThrow();
        assertThat(grownups.salience()).isEqualTo(5);
        assertThat(grownups.noLoop()).isTrue();
        assertThat(grownups.agendaGroup()).isEqualTo("reporting");
    }

    @Test
    void queriesListsAdults() {
        List<QueryDescriptor> queries = engine.queries();

        assertThat(queries).extracting(QueryDescriptor::name).contains("adults");
    }

    @Test
    void globalsListsLabelWithItsCurrentValue() {
        List<GlobalDescriptor> globals = engine.globals();

        assertThat(globals).anySatisfy(global -> {
            assertThat(global.name()).isEqualTo("label");
            assertThat(global.renderedValue()).isEqualTo("\"fixture\"");
        });
    }

    @Test
    void pendingActivationsSeesGrownupsWithoutEverFiringIt() throws Exception {
        // "reporting" is never given focus, so grownups matches every adult Person the fixture's
        // own sliding window happens to hold right now, and stays pending forever.
        List<PendingActivation> pending = waitForNonEmptyPendingActivations();

        assertThat(pending).anySatisfy(activation -> {
            assertThat(activation.ruleName()).isEqualTo("grownups");
            assertThat(activation.salience()).isEqualTo(5);
            assertThat(activation.matchedFacts()).isNotEmpty();
        });
    }

    @Test
    void factReadsBackOneOfTheFactsJustListed() {
        // The default fixture keeps churning (a fact can be evicted between the listing and the
        // read-back below), so this retries a fresh pick a few times rather than asserting a
        // single, possibly-already-evicted ref - flakiness in the fixture's own timing, not in
        // the primitive under test.
        for (int attempt = 0; attempt < 10; attempt++) {
            List<FactSnapshot> facts = engine.facts(null);
            if (facts.isEmpty()) {
                continue;
            }
            FactRef ref = facts.get(0).ref();
            Optional<FactSnapshot> readBack = engine.fact(ref);
            if (readBack.isPresent()) {
                assertThat(readBack.get().ref()).isEqualTo(ref);
                assertThat(readBack.get().typeName()).isEqualTo("Person");
                return;
            }
        }
        throw new AssertionError("never managed a stable fact()-after-facts() read-back in 10 attempts");
    }

    @Test
    void factAnswersEmptyForAnIdNeverMinted() {
        assertThat(engine.fact(new FactRef(Integer.MAX_VALUE, engine.engineGeneration().orElseThrow()))).isEmpty();
    }

    private List<PendingActivation> waitForNonEmptyPendingActivations() throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            List<PendingActivation> pending = engine.pendingActivations();
            if (!pending.isEmpty()) {
                return pending;
            }
            Thread.sleep(100);
        }
        return engine.pendingActivations();
    }
}
