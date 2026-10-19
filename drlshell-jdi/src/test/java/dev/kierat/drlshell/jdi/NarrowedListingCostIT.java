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
import dev.kierat.drlshell.spi.Primitive;

/**
 * What a narrowed listing costs through {@link JdiEngine#facts} itself, the code that ships, as
 * opposed to {@code FilterBeforeRenderMeasurementIT}, which measured two orderings of its own loop
 * before either was chosen.
 *
 * <p>Only the parked read is timed. Against an idle service {@code facts} first spends its bounded
 * park attempt before reading frozen, and that wait would swamp the difference; both paths list
 * through {@code JdiEngine.listing}, whose order {@code ListingTest} pins.
 *
 * <p>A parked listing costs the park itself, the reference gather, and one snapshot per fact it
 * renders; only the last depends on the order. So the park is timed empty as well, and the bound
 * is asserted on what each listing costs above it. It is deliberately loose - a fifth - so that a
 * slow machine does not fail it. The numbers measured are printed and recorded in the story's
 * notes.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class NarrowedListingCostIT {

    private static final int PERSONS = 200;
    private static final int ROUNDS = 5;

    @Test
    void aListingNarrowedToATypeWithNoLiveFactsCostsAFractionOfAFullOne() throws Exception {
        long periodMillis = 2;
        long activeForMillis = PERSONS * periodMillis + 800;

        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(periodMillis, PERSONS, activeForMillis, true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                Engine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_ONLY);
                // Past the active window the store stops changing, so every listing below is exact.
                Thread.sleep(activeForMillis + 1500);
                engine.facts(null); // warm up: JDI resolves and caches class metadata on first read

                double emptyPark = averageParkMillis(attachment);
                double everyFact = averageMillis(engine, null, PERSONS);
                double noFact = averageMillis(engine, "Order", 0);

                System.out.println("=== a listing through JdiEngine.facts, " + PERSONS + " Person facts ===");
                System.out.printf("  an empty park %7.2f ms%n", emptyPark);
                System.out.printf("  /facts        %7.2f ms%n", everyFact);
                System.out.printf("  /facts Order  %7.2f ms%n", noFact);

                assertThat(noFact - emptyPark).isLessThan((everyFact - emptyPark) / 5);
            } finally {
                attachment.close();
            }
        }
    }

    private static double averageParkMillis(JdiAttachment attachment) {
        long totalNanos = 0;
        for (int round = 0; round < ROUNDS; round++) {
            long startedAt = System.nanoTime();
            attachment.park(Duration.ofSeconds(5), thread -> thread);
            totalNanos += System.nanoTime() - startedAt;
        }
        return totalNanos / (double) ROUNDS / 1_000_000;
    }

    private static double averageMillis(Engine engine, String typeName, int expectedFacts) {
        long totalNanos = 0;
        for (int round = 0; round < ROUNDS; round++) {
            long startedAt = System.nanoTime();
            List<FactSnapshot> facts = engine.facts(typeName);
            totalNanos += System.nanoTime() - startedAt;
            assertThat(facts).hasSize(expectedFacts);
        }
        return totalNanos / (double) ROUNDS / 1_000_000;
    }
}
