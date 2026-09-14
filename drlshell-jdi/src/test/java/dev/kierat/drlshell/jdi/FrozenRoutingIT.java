package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code M21} / {@code d-order} / {@code d-nowrites} / {@code T-7}: the one place the choice
 * between a park and a frozen read is made. Reads fall back, park then frozen
 * ({@code facts}/{@code fact}); every write and {@code pendingActivations} do not, because
 * {@code Q-1}/{@code Q-20} both measured that invocation needs an event-suspended thread a fully
 * frozen target can never offer.
 *
 * <p><b>The routing test below is exhaustive by construction, not by enumeration.</b> {@link
 * #invoke} switches over every {@link Primitive} with no {@code default} branch - a future
 * primitive {@link JdiEngine} implements that this test is not updated for fails the
 * <em>build</em>, naming the missing constant, rather than silently passing a registry check that
 * forgot about it.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class FrozenRoutingIT {

    private static final int WINDOW_SIZE = 5;
    private static final long ACTIVE_FOR_MILLIS = WINDOW_SIZE * 2L + 500;

    private FixtureServiceHandle handle;
    private JdiAttachment attachment;
    private JdiEngine engine;

    @BeforeEach
    void attachToAFixtureThatWillGoIdle() throws Exception {
        handle = FixtureServiceHandle.start(2, WINDOW_SIZE, ACTIVE_FOR_MILLIS);
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        attachment = ((AttachOutcome.Attached) outcome).attachment();
        // Constructed while still active, so metadata caching (T-6) does not itself interfere.
        engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
        sleepUninterruptibly(Duration.ofMillis(ACTIVE_FOR_MILLIS + 1500));
    }

    @AfterEach
    void detach() {
        if (attachment != null) {
            attachment.close();
        }
        if (handle != null) {
            handle.close();
        }
    }

    @Test
    void factsFallsBackToTheFrozenReadOnceIdle() {
        List<FactSnapshot> facts = engine.facts(null);

        assertThat(facts).isNotEmpty();
        assertThat(facts).allSatisfy(fact -> assertThat(fact.typeName()).isEqualTo("Person"));
    }

    @Test
    void factFallsBackToTheFrozenReadOnceIdle() {
        // Populated by fact() itself on its first (frozen) success - $1 always exists once any
        // fact was ever seen, since FactIdRegistry mints ids monotonically from first sight.
        List<FactSnapshot> facts = engine.facts(null);
        FactRef ref = facts.get(0).ref();

        Optional<FactSnapshot> fact = engine.fact(ref);

        assertThat(fact).isPresent();
        assertThat(fact.get().typeName()).isEqualTo("Person");
    }

    @ParameterizedTest
    @EnumSource(value = Primitive.class, names = {"INSERT", "UPDATE", "DELETE", "FIRE", "FIRE_AGENDA_GROUP",
            "SET_GLOBAL", "PENDING_ACTIVATIONS"})
    void writesAndPendingActivationsNeverFallBackAndReportTheServiceIdleInstead(Primitive primitive) {
        assertThatThrownBy(() -> invoke(engine, attachment, primitive)).isInstanceOf(EngineIdleException.class);
    }

    /**
     * Every {@link Primitive}, explicitly - no {@code default}. A ninth write primitive added to
     * {@link JdiEngine} without a case here does not compile, which is the point: the compiler is
     * the registry, and it fails by name.
     */
    private static void invoke(JdiEngine engine, JdiAttachment attachment, Primitive primitive) {
        FactRef anyRef = new FactRef(999, attachment.generation());
        switch (primitive) {
            case INSERT -> engine.insert("Person(name = \"x\", age = 1)");
            case UPDATE -> engine.update(anyRef, "Person(name = \"x\", age = 1)");
            case DELETE -> engine.delete(anyRef);
            case FIRE -> engine.fire(-1);
            case FIRE_AGENDA_GROUP -> engine.fireAgendaGroup("reporting");
            case SET_GLOBAL -> engine.setGlobal("label", "\"y\"");
            case PENDING_ACTIVATIONS -> engine.pendingActivations();
            case DESCRIBE, TYPES, FACTS, FACT, RULES, QUERIES, GLOBALS, RUN_QUERY, SOURCE_OF, INSTALL, REMOVE ->
                    throw new IllegalArgumentException(
                            "not one of the write/pendingActivations primitives this test drives: " + primitive);
        }
    }

    private static void sleepUninterruptibly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
