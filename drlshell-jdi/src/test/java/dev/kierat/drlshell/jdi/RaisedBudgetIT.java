package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.ReadBudget;

/**
 * A listing reads up to the ambient {@link ReadBudget} when the shell has set one, and up to its
 * own default otherwise, on both read paths. The shell sets and clears the budget around one
 * command; this test sets it directly, the way the shell does.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class RaisedBudgetIT {

    private static final int PERSONS = WorkingMemoryReader.DEFAULT_MAX_FACTS_PER_READ + 10;
    private static final long PERIOD_MILLIS = 1;
    private static final long ACTIVE_FOR_MILLIS = PERSONS * PERIOD_MILLIS + 1000;

    @AfterEach
    void clearBudget() {
        ReadBudget.clear();
    }

    @Test
    void atAParkAListingReadsUpToTheBudgetItWasGiven() throws Exception {
        readsUpToTheBudget(true);
    }

    @Test
    void onAFrozenServiceAListingReadsUpToTheBudgetItWasGiven() throws Exception {
        readsUpToTheBudget(false);
    }

    private static void readsUpToTheBudget(boolean tickWhenQuiescent) throws Exception {
        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(PERIOD_MILLIS, PERSONS, ACTIVE_FOR_MILLIS, tickWhenQuiescent)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                Engine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_ONLY);
                Thread.sleep(ACTIVE_FOR_MILLIS + 1500);

                ReadBudget.set(PERSONS + 500);
                assertThat(engine.facts(null)).hasSize(PERSONS);
                assertThat(engine.facts("Person")).hasSize(PERSONS);

                ReadBudget.set(PERSONS - 5);
                assertThatThrownBy(() -> engine.facts(null))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessageStartingWith("listing " + PERSONS + " facts exceeds this machinery's own per-park "
                                + "budget of " + (PERSONS - 5) + " round trips");
                assertThatThrownBy(() -> engine.facts("Person"))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessageStartingWith("listing " + PERSONS + " Person facts exceeds this machinery's own "
                                + "per-park budget of " + (PERSONS - 5) + " round trips");

                ReadBudget.clear();
                assertThatThrownBy(() -> engine.facts(null))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessageContaining("budget of 2000 round trips");
            } finally {
                attachment.close();
            }
        }
    }
}
