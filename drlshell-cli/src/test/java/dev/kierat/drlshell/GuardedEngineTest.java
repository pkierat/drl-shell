package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.IncompatibleEngineException;
import dev.kierat.drlshell.spi.LimitedFacts;
import dev.kierat.drlshell.spi.OperationBoundary;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * The guarded call site: a connector built against a stale shape of {@link Engine}
 * fails a primitive call with a raw {@link AbstractMethodError} or {@link NoSuchMethodError} -
 * simulated here directly, since provoking the JVM into actually raising either from a real
 * classloader mismatch is not something a unit test can stage - and {@link GuardedEngine} must
 * turn either into {@link IncompatibleEngineException} rather than let it escape as itself.
 */
class GuardedEngineTest {

    @Test
    void anAbstractMethodErrorFromThePrimitiveBecomesIncompatibleEngineException() {
        Engine delegate = new Engine() {
            @Override
            public List<TypeDescriptor> types() {
                throw new AbstractMethodError("Engine.types()Ljava/util/List; not found");
            }
        };
        Engine guarded = new GuardedEngine(delegate);

        assertThatThrownBy(guarded::types)
                .isInstanceOf(IncompatibleEngineException.class)
                .hasMessageContaining("types")
                .hasCauseInstanceOf(AbstractMethodError.class);
    }

    @Test
    void aNoSuchMethodErrorFromThePrimitiveBecomesIncompatibleEngineException() {
        Engine delegate = new Engine() {
            @Override
            public boolean supports(Primitive primitive) {
                throw new NoSuchMethodError("Engine.supports(...)Z not found");
            }
        };
        Engine guarded = new GuardedEngine(delegate);

        assertThatThrownBy(() -> guarded.supports(Primitive.TYPES))
                .isInstanceOf(IncompatibleEngineException.class)
                .hasMessageContaining("supports")
                .hasCauseInstanceOf(NoSuchMethodError.class);
    }

    @Test
    void aPrimitiveThatWorksIsUnaffectedByTheGuard() {
        Engine delegate = new Engine() {
            @Override
            public Optional<Description> describe() {
                return Optional.of(new Description("fake", 7L));
            }
        };
        Engine guarded = new GuardedEngine(delegate);

        assertThat(guarded.describe()).contains(new Engine.Description("fake", 7L));
    }

    /**
     * {@code M24 T-4}: {@code await}/{@code resume} must be added to this class's own delegation
     * table, not merely inherited from {@link Engine}'s no-op default the way {@code cancel()}
     * briefly was in {@code M24 T-2} - found there by exactly this shape of test, seen red first.
     */
    @Test
    void awaitAndResumeDelegateRatherThanFallingToTheInterfacesOwnDefault() {
        boolean[] resumed = {false};
        Engine delegate = new Engine() {
            @Override
            public AwaitResult await(OperationBoundary trigger, Duration deadline) {
                return AwaitResult.TRIGGERED;
            }

            @Override
            public void resume() {
                resumed[0] = true;
            }
        };
        Engine guarded = new GuardedEngine(delegate);

        assertThat(guarded.await(new OperationBoundary(OperationBoundary.OperationType.FIRE,
                OperationBoundary.Phase.AFTER), Duration.ofSeconds(1))).isEqualTo(AwaitResult.TRIGGERED);
        guarded.resume();
        assertThat(resumed[0]).isTrue();
    }

    /**
     * A limited listing reaches the delegate's own limited read. Falling to the interface's default
     * instead would read every fact and keep a few - and a transport over its listing budget would
     * refuse a listing the limit exists to allow.
     */
    @Test
    void aLimitedListingDelegatesRatherThanFallingToTheInterfacesOwnDefault() {
        FactSnapshot limited = new FactSnapshot(new FactRef(1, 0), "Person", List.of());
        Engine delegate = new Engine() {
            @Override
            public List<FactSnapshot> facts(String typeName) {
                throw new AssertionError("an unlimited read for a limited listing");
            }

            @Override
            public LimitedFacts facts(String typeName, int limit) {
                return new LimitedFacts(List.of(limited), 1);
            }
        };
        Engine guarded = new GuardedEngine(delegate);

        assertThat(guarded.facts("Person", 3).facts()).containsExactly(limited);
    }
}
