package dev.kierat.drlshell.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Proves the two claims {@link Engine}'s own class Javadoc makes: a class implementing nothing
 * but the interface compiles, answers "unsupported" for everything, and throws nothing (T-3 of
 * the M16 plan); and a connector can be written by overriding only the primitives it actually
 * offers, leaving every other one declining on its own.
 */
class EngineDefaultsTest {

    /** Implements nothing but {@link Engine} - every method is the interface's own default. */
    private static final class EmptyEngine implements Engine {}

    /** Overrides exactly one read and {@code supports} - every other primitive stays declined. */
    private static final class PartialEngine implements Engine {

        @Override
        public boolean supports(Primitive primitive) {
            return primitive == Primitive.TYPES;
        }

        @Override
        public List<TypeDescriptor> types() {
            return List.of(new TypeDescriptor("Person", List.of()));
        }
    }

    @Test
    void everyDefaultDeclinesWithoutThrowing() {
        Engine engine = new EmptyEngine();

        assertThatCode(() -> {
            for (Primitive primitive : Primitive.values()) {
                assertThat(engine.supports(primitive)).isFalse();
            }
            assertThat(engine.describe()).isEmpty();
            assertThat(engine.engineGeneration()).isEmpty();
            assertThat(engine.types()).isEmpty();
            assertThat(engine.facts(null)).isEmpty();
            assertThat(engine.facts("Person")).isEmpty();
            assertThat(engine.fact(new FactRef(1, 0))).isEmpty();
            assertThat(engine.rules()).isEmpty();
            assertThat(engine.queries()).isEmpty();
            assertThat(engine.globals()).isEmpty();
            assertThat(engine.runQuery("q", List.of())).isEmpty();
            assertThat(engine.pendingActivations()).isEmpty();
            assertThat(engine.sourceOf(1)).isEmpty();
            assertThat(engine.insert("Person(name=\"Ann\")")).isEmpty();
            assertThat(engine.update(new FactRef(1, 0), "Person(name=\"Ann\")")).isEmpty();
            assertThat(engine.delete(new FactRef(1, 0))).isFalse();
            assertThat(engine.fire(-1)).isEmpty();
            assertThat(engine.fireAgendaGroup("g")).isEmpty();
            assertThat(engine.install(1, "rule \"r\" when then end")).isEmpty();
            assertThat(engine.remove(1)).isEmpty();
            assertThat(engine.setGlobal("g", "1")).isEmpty();
            engine.cancel();
            assertThat(engine.await(new OperationBoundary(OperationBoundary.OperationType.FIRE,
                    OperationBoundary.Phase.AFTER), Duration.ofSeconds(1))).isEqualTo(AwaitResult.NOT_TRIGGERED);
            engine.resume();
        }).doesNotThrowAnyException();
    }

    @Test
    void aConnectorCanOverrideOnlyWhatItOffers() {
        Engine engine = new PartialEngine();

        assertThat(engine.supports(Primitive.TYPES)).isTrue();
        assertThat(engine.supports(Primitive.RULES)).isFalse();
        assertThat(engine.types()).containsExactly(new TypeDescriptor("Person", List.of()));
        assertThat(engine.rules()).isEmpty();
        assertThat(engine.insert("Person()")).isEmpty();
    }
}
