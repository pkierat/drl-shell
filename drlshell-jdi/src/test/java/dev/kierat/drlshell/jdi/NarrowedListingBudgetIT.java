package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.StringReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * A listing narrowed to a type is bounded by that type's own count, not by the session's, on both
 * read paths. Each fixture holds more {@code Person} facts than the listing budget of 2000, so an
 * unnarrowed listing is refused and the question is what a narrowed one does.
 *
 * <p>The parked path also holds one {@code java.lang.String}, inserted through the transport's own
 * park once the fixture's active window has closed: past it the fixture only calls
 * {@code fireAllRules()}, so it still offers a park but never re-checks its own fact count, which
 * the extra fact would otherwise break. The frozen path needs a fixture that has gone silent, which
 * offers no park to insert through, so it holds {@code Person} facts alone.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class NarrowedListingBudgetIT {

    private static final int PERSONS = WorkingMemoryReader.DEFAULT_MAX_FACTS_PER_READ + 10;
    private static final long PERIOD_MILLIS = 1;
    private static final long ACTIVE_FOR_MILLIS = PERSONS * PERIOD_MILLIS + 1000;

    private static final String UNNARROWED_REFUSAL = "listing " + (PERSONS + 1) + " facts exceeds this machinery's "
            + "own per-park budget of 2000 round trips - refused rather than holding the service thread for it";

    @Test
    void atAParkANarrowedListingIsBoundedByItsOwnType() throws Exception {
        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(PERIOD_MILLIS, PERSONS, ACTIVE_FOR_MILLIS, true)) {
            JdiAttachment attachment = attach(handle);
            try {
                Engine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
                Thread.sleep(ACTIVE_FOR_MILLIS + 1500);
                insertString(attachment, "the one String");

                List<FactSnapshot> strings = engine.facts("String");
                assertThat(strings).extracting(FactSnapshot::typeName).containsExactly("String");

                assertThat(engine.facts("Order")).isEmpty();

                assertThatThrownBy(() -> engine.facts("Person"))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessage("listing " + PERSONS + " Person facts exceeds this machinery's own per-park "
                                + "budget of 2000 round trips - refused rather than holding the service thread for it");

                assertThatThrownBy(() -> engine.facts(null))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessage(UNNARROWED_REFUSAL);
            } finally {
                attachment.close();
            }
        }
    }

    @Test
    void onAFrozenServiceANarrowedListingIsBoundedByItsOwnType() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, PERSONS, ACTIVE_FOR_MILLIS)) {
            JdiAttachment attachment = attach(handle);
            try {
                Engine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_ONLY);
                Thread.sleep(ACTIVE_FOR_MILLIS + 1500);

                assertThat(engine.facts("Order")).isEmpty();

                assertThatThrownBy(() -> engine.facts("Person"))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessage("listing " + PERSONS + " Person facts exceeds this machinery's own per-park "
                                + "budget of 2000 round trips - refused rather than holding the service thread for it");

                assertThatThrownBy(() -> engine.facts(null))
                        .isInstanceOf(EngineRefusedException.class)
                        .hasMessage("listing " + PERSONS + " facts exceeds this machinery's own per-park budget "
                                + "of 2000 round trips - refused rather than holding the service thread for it");
            } finally {
                attachment.close();
            }
        }
    }

    private static void insertString(JdiAttachment attachment, String value) {
        attachment.park(Duration.ofSeconds(10), thread -> {
            StringReference string = attachment.sessionInstance().virtualMachine().mirrorOf(value);
            string.disableCollection();
            JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.INSERT_METHOD, 1, List.of(string));
            return null;
        });
    }

    private static JdiAttachment attach(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        return ((AttachOutcome.Attached) outcome).attachment();
    }
}
