package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * US-31 task T2. Pure bookkeeping: {@link HistoryStore} never decides what is worth recording
 * (that is {@code Shell.execute}'s own job, task T3) — every test here just proves the ordering
 * and lookup contract a caller that has already decided can rely on.
 */
class HistoryStoreTest {

    @Test
    @DisplayName("T2's own first failing test: entries are 1-based, monotonic, and in "
            + "recording order")
    void entriesAreOneBasedMonotonicAndInOrder() {
        HistoryStore store = new HistoryStore();

        store.record("declare Person");
        store.record("/insert Person(name = \"Ann\")");
        store.record("/fire");

        assertThat(store.entries()).extracting(HistoryStore.Entry::sequenceNumber)
                .containsExactly(1, 2, 3);
        assertThat(store.entries()).extracting(HistoryStore.Entry::text)
                .containsExactly("declare Person", "/insert Person(name = \"Ann\")", "/fire");
    }

    @Test
    @DisplayName("get(n) returns the nth entry's text")
    void getReturnsTheNthEntry() {
        HistoryStore store = new HistoryStore();
        store.record("first");
        store.record("second");

        assertThat(store.get(2)).contains("second");
    }

    @Test
    @DisplayName("get(n) is empty for an id never assigned, or no longer in range")
    void getIsEmptyForAnOutOfRangeId() {
        HistoryStore store = new HistoryStore();
        store.record("only");

        assertThat(store.get(0)).isEmpty();
        assertThat(store.get(2)).isEmpty();
        assertThat(store.get(99)).isEmpty();
    }

    @Test
    @DisplayName("a fresh store has no entries")
    void aFreshStoreHasNoEntries() {
        assertThat(new HistoryStore().entries()).isEmpty();
    }
}
