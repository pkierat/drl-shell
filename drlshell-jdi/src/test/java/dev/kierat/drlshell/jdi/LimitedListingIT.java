package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.LimitedFacts;
import dev.kierat.drlshell.spi.Primitive;

/**
 * A limited listing reads at most its limit, and so is not refused on a session holding more
 * facts than a listing may read. On both read paths, unnarrowed and narrowed to a type.
 *
 * <p>"At most its limit" is checked by the ids, not by the length of the answer: an engine mints
 * a {@code $N} for each fact it snapshots, starting at 1 on a fresh attachment, so a listing that
 * read more facts than it returned would leave ids above the limit.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class LimitedListingIT {

    private static final int PERSONS = WorkingMemoryReader.DEFAULT_MAX_FACTS_PER_READ + 10;
    private static final long PERIOD_MILLIS = 1;
    private static final long ACTIVE_FOR_MILLIS = PERSONS * PERIOD_MILLIS + 1000;
    private static final int LIMIT = 20;

    @Test
    void atAParkALimitedListingReadsOnlyItsLimit() throws Exception {
        readsOnlyTheLimit(true, null);
    }

    @Test
    void atAParkALimitedListingOfOneTypeReadsOnlyItsLimit() throws Exception {
        readsOnlyTheLimit(true, "Person");
    }

    @Test
    void onAFrozenServiceALimitedListingReadsOnlyItsLimit() throws Exception {
        readsOnlyTheLimit(false, null);
    }

    @Test
    void onAFrozenServiceALimitedListingOfOneTypeReadsOnlyItsLimit() throws Exception {
        readsOnlyTheLimit(false, "Person");
    }

    private static void readsOnlyTheLimit(boolean tickWhenQuiescent, String typeName) throws Exception {
        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(PERIOD_MILLIS, PERSONS, ACTIVE_FOR_MILLIS, tickWhenQuiescent)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                Engine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_ONLY);
                Thread.sleep(ACTIVE_FOR_MILLIS + 1500);

                LimitedFacts limited = engine.facts(typeName, LIMIT);
                List<FactSnapshot> listed = limited.facts();
                assertThat(limited.notListed()).as("left out, counted by the same read").isEqualTo(PERSONS - LIMIT);

                assertThat(listed).hasSize(LIMIT);
                assertThat(listed).extracting(FactSnapshot::typeName).containsOnly("Person");
                assertThat(listed).extracting(fact -> fact.ref().id()).allMatch(id -> id <= LIMIT);
            } finally {
                attachment.close();
            }
        }
    }
}
