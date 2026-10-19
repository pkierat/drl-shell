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
 * Updating or deleting one fact by its {@code $N} is not a listing, so it is not refused because the
 * session around it holds more facts than a listing may read - the write counterpart of
 * {@link ReferenceReadBudgetIT}, set up the same way: ids minted while the session is small, then
 * written to once it has grown past the budget and fallen quiet. Writes take a park only, so the
 * fixture keeps offering one after its active window.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class ReferenceWriteBudgetIT {

    private static final int INSERTS = WorkingMemoryReader.DEFAULT_MAX_FACTS_PER_READ + 300;
    private static final long PERIOD_MILLIS = 2;
    private static final long ACTIVE_FOR_MILLIS = INSERTS * PERIOD_MILLIS;
    private static final int WINDOW = INSERTS * 2;

    @Test
    void aFactIsUpdatedAndDeletedByReferenceOnASessionOverTheBudget() throws Exception {
        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(PERIOD_MILLIS, WINDOW, ACTIVE_FOR_MILLIS, true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                Engine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
                List<FactSnapshot> early = engine.facts("Person");
                assertThat(early).as("listed while the session was still small").hasSizeGreaterThan(1);
                FactSnapshot toUpdate = early.get(0);
                FactSnapshot toDelete = early.get(1);

                Thread.sleep(ACTIVE_FOR_MILLIS + 1500);
                assertThatThrownBy(() -> engine.facts(null))
                        .as("the session has grown past the listing budget")
                        .isInstanceOf(EngineRefusedException.class);

                Optional<FactSnapshot> updated = engine.update(toUpdate.ref(), "Person(name = \"Zoe\", age = 41)");
                assertThat(updated).isPresent();
                assertThat(updated.get().fields()).anySatisfy(field -> {
                    assertThat(field.name()).isEqualTo("name");
                    assertThat(field.renderedValue()).isEqualTo("\"Zoe\"");
                });

                assertThat(engine.delete(toDelete.ref())).isTrue();
                assertThat(engine.fact(toDelete.ref())).isEmpty();
            } finally {
                attachment.close();
            }
        }
    }
}
