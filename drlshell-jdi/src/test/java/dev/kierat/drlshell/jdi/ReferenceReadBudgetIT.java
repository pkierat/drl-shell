package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * Reading one fact back by its {@code $N} is not a listing, so it is not refused because the
 * session around it holds more facts than a listing may read. It reads one fact; the listing
 * budget bounds how many facts a listing reads.
 *
 * <p>The ids have to be minted while a listing is still allowed, so each fixture's window is larger
 * than everything it will insert - nothing is ever retracted - and the test lists while the session
 * is still small, then waits for the fixture to grow past the budget and fall quiet. The size is
 * checked rather than assumed: an unnarrowed listing must be refused before the read means anything.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class ReferenceReadBudgetIT {

    private static final int INSERTS = WorkingMemoryReader.DEFAULT_MAX_FACTS_PER_READ + 300;
    private static final long PERIOD_MILLIS = 2;
    private static final long ACTIVE_FOR_MILLIS = INSERTS * PERIOD_MILLIS;
    private static final int WINDOW = INSERTS * 2;

    @Test
    void aFactIsReadBackByReferenceAtAParkOnASessionOverTheBudget() throws Exception {
        readsBackOneFactOverTheBudget(true);
    }

    @Test
    void aFactIsReadBackByReferenceOnAFrozenSessionOverTheBudget() throws Exception {
        readsBackOneFactOverTheBudget(false);
    }

    private static void readsBackOneFactOverTheBudget(boolean tickWhenQuiescent) throws Exception {
        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW, ACTIVE_FOR_MILLIS, tickWhenQuiescent)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                Engine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_ONLY);
                List<FactSnapshot> early = engine.facts("Person");
                assertThat(early).as("listed while the session was still small").isNotEmpty();
                FactSnapshot first = early.get(0);

                Thread.sleep(ACTIVE_FOR_MILLIS + 1500);
                assertThatThrownBy(() -> engine.facts(null))
                        .as("the session has grown past the listing budget")
                        .isInstanceOf(EngineRefusedException.class);

                Optional<FactSnapshot> readBack = engine.fact(first.ref());

                assertThat(readBack).isPresent();
                assertThat(readBack.get().ref()).isEqualTo(first.ref());
                assertThat(readBack.get().typeName()).isEqualTo("Person");
                // The name only: the listing above ran at a park and a frozen read renders an
                // object-valued field structurally instead of through its toString().
                assertThat(nameOf(readBack.get())).isEqualTo(nameOf(first));
            } finally {
                attachment.close();
            }
        }
    }

    private static String nameOf(FactSnapshot fact) {
        return fact.fields().stream().filter(field -> field.name().equals("name"))
                .findFirst().orElseThrow().renderedValue();
    }
}
