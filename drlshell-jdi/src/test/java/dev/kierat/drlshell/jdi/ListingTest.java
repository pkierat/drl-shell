package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;

/**
 * Which facts a listing takes a snapshot of, counted rather than timed. A snapshot is the
 * expensive half of a read - one {@code getValues} round trip, and an invocation per object-valued
 * field - while a fact's type is JDI metadata the shell already holds, so a listing narrowed to a
 * type must decide on the type before it pays for a snapshot. The saving this buys is measured
 * against a real service in {@code FilterBeforeRenderMeasurementIT}; this pins the order.
 *
 * <p>A fact here is just its type name, which is all the decision needs.
 */
class ListingTest {

    private final List<String> snapshotted = new ArrayList<>();

    private final Function<String, FactSnapshot> snapshot = type -> {
        snapshotted.add(type);
        return new FactSnapshot(new FactRef(snapshotted.size(), 1), type, List.of());
    };

    @Test
    void aListingNarrowedToATypeWithNoLiveFactsSnapshotsNothing() {
        List<FactSnapshot> listed = JdiEngine.listing(List.of("Person", "Person", "Person"), "Order",
                Function.identity(), snapshot);

        assertThat(listed).isEmpty();
        assertThat(snapshotted).isEmpty();
    }

    @Test
    void aNarrowedListingSnapshotsOnlyTheFactsOfTheTypeItNames() {
        List<FactSnapshot> listed = JdiEngine.listing(List.of("Person", "Order", "Person", "Order", "Person"),
                "Order", Function.identity(), snapshot);

        assertThat(listed).extracting(FactSnapshot::typeName).containsExactly("Order", "Order");
        assertThat(snapshotted).containsExactly("Order", "Order");
    }

    @Test
    void anUnnarrowedListingSnapshotsEveryFactInOrder() {
        List<FactSnapshot> listed = JdiEngine.listing(List.of("Person", "Order", "Person"), null,
                Function.identity(), snapshot);

        assertThat(listed).extracting(FactSnapshot::typeName).containsExactly("Person", "Order", "Person");
        assertThat(snapshotted).containsExactly("Person", "Order", "Person");
    }
}
