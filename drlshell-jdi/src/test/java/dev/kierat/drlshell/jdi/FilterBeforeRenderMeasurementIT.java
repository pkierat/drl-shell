package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.Field;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.Value;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * What a narrowed listing costs, and how much of that cost is paid for facts it throws away.
 *
 * <p>{@code JdiEngine.readFacts} snapshots every fact and <em>then</em> compares
 * {@code snapshot.typeName()} against the type the author named. But a fact's type is
 * {@code simpleNameOf(fact.referenceType().name())} - JDI metadata, resolved locally once the
 * class is known, costing no round trip at all - while the snapshot costs one {@code getValues}
 * for the fields plus a {@code toString()} <b>invocation</b> per object-valued field. The
 * expensive half runs for every fact and the free half then decides whether it was needed.
 *
 * <p>Identical code, identical park, only the position of the type check differs. Two cases
 * bracket the answer rather than one guessing at a middle: every fact matching (where the
 * ordering can save nothing and must not cost anything either) and none matching (where it saves
 * everything). Real narrowing sits between them, and the assertion that makes that interpolation
 * legitimate is the snapshot count, which is exact in both.
 *
 * <p><b>Why there is no second fact type here.</b> The obvious setup - insert a few
 * {@code java.lang.String} facts as the rare type - cannot run: {@code ValueRendering.render}
 * reaches an array-valued field ({@code String.value} is a {@code byte[]}) through its
 * {@code ObjectReference} branch and invokes {@code toString()} on it, which {@code ArrayType}
 * does not answer. See {@code ArrayFieldRenderingIT}.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class FilterBeforeRenderMeasurementIT {

    private static final int PERSONS = 200;

    @Test
    void filteringOnTheLocalTypeNameBeforeRenderingSavesMostOfTheRead() throws Exception {
        long periodMillis = 2;
        long activeForMillis = PERSONS * periodMillis + 800;

        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(periodMillis, PERSONS, activeForMillis, true)) {
            JdiAttachment attachment = attach(handle);
            try {
                // Past the active window the store stops changing, so the counts below are exact.
                Thread.sleep(activeForMillis + 1500);

                // Warm up: the first read of a class resolves metadata JDI then caches.
                measure(attachment, "Person", false);
                measure(attachment, "Person", true);

                Reading everythingMatches = average(attachment, "Person", 5);
                Reading nothingMatches = average(attachment, "Order", 5);

                System.out.println("=== cost of a listing, by where the type check sits ===");
                System.out.println("  fixture holds " + PERSONS + " Person facts, 5 fields each");
                report("/facts Person  (all match)", everythingMatches);
                report("/facts Order   (none match)", nothingMatches);

                // Every fact matches: the ordering saves nothing, and must not cost anything.
                assertThat(everythingMatches.snapshotsSnapshotFirst()).isEqualTo(PERSONS);
                assertThat(everythingMatches.snapshotsFilterFirst()).isEqualTo(PERSONS);

                // Nothing matches: every snapshot was wasted work, and filtering first skips it.
                assertThat(nothingMatches.snapshotsSnapshotFirst()).isEqualTo(PERSONS);
                assertThat(nothingMatches.snapshotsFilterFirst()).isZero();

                // The hold on somebody else's service thread - what the read budget exists to protect.
                assertThat(nothingMatches.filterFirstMillis()).isLessThan(nothingMatches.snapshotFirstMillis() / 5);
            } finally {
                attachment.close();
            }
        }
    }

    private void report(String label, Reading reading) {
        System.out.printf("  %-28s snapshot-then-filter %7.2f ms (%3d snapshots) | "
                        + "filter-then-snapshot %7.2f ms (%3d snapshots)%n",
                label, reading.snapshotFirstMillis(), reading.snapshotsSnapshotFirst(),
                reading.filterFirstMillis(), reading.snapshotsFilterFirst());
    }

    private record Reading(double snapshotFirstMillis, int snapshotsSnapshotFirst,
            double filterFirstMillis, int snapshotsFilterFirst) {
    }

    private Reading average(JdiAttachment attachment, String typeName, int rounds) {
        long snapshotFirstNanos = 0;
        long filterFirstNanos = 0;
        int snapshotFirstCount = 0;
        int filterFirstCount = 0;

        for (int round = 0; round < rounds; round++) {
            Pass snapshotFirst = measure(attachment, typeName, false);
            Pass filterFirst = measure(attachment, typeName, true);
            snapshotFirstNanos += snapshotFirst.heldNanos();
            filterFirstNanos += filterFirst.heldNanos();
            snapshotFirstCount = snapshotFirst.snapshots();
            filterFirstCount = filterFirst.snapshots();
            assertThat(filterFirst.matched()).isEqualTo(snapshotFirst.matched());
        }
        return new Reading(snapshotFirstNanos / rounds / 1_000_000.0, snapshotFirstCount,
                filterFirstNanos / rounds / 1_000_000.0, filterFirstCount);
    }

    private record Pass(long heldNanos, int snapshots, int matched) {
    }

    /**
     * The snapshot work is {@code JdiEngine.toSnapshot}'s own - {@code readAllFields} plus
     * {@code ValueRendering.render} per field value, which is where the per-object
     * {@code toString()} invocation happens.
     */
    private Pass measure(JdiAttachment attachment, String typeName, boolean filterFirst) {
        return attachment.park(Duration.ofSeconds(20), thread -> {
            long startedAt = System.nanoTime();
            List<ObjectReference> facts = WorkingMemoryReader.readAllFactReferences(
                    attachment.sessionInstance(), attachment.sessionType(), thread, 10_000);

            int snapshots = 0;
            int matched = 0;
            for (ObjectReference fact : facts) {
                String factType = simpleNameOf(fact.referenceType().name());
                if (filterFirst && !factType.equals(typeName)) {
                    continue;
                }
                Map<Field, Value> fields = WorkingMemoryReader.readAllFields(fact);
                for (Value value : fields.values()) {
                    ValueRendering.render(value, thread);
                }
                snapshots++;
                if (factType.equals(typeName)) {
                    matched++;
                }
            }
            return new Pass(System.nanoTime() - startedAt, snapshots, matched);
        });
    }

    private static String simpleNameOf(String binaryName) {
        int lastDot = binaryName.lastIndexOf('.');
        return lastDot < 0 ? binaryName : binaryName.substring(lastDot + 1);
    }

    private JdiAttachment attach(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        return ((AttachOutcome.Attached) outcome).attachment();
    }
}
