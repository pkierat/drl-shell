package dev.kierat.drlshell.spi;

import java.util.List;

/**
 * A limited listing: the facts read, and how many facts it could have listed - every live fact,
 * or every live fact of the type it was narrowed to - counted by the same read, so the two agree
 * on a service that is changing underneath them.
 */
public record LimitedFacts(List<FactSnapshot> facts, int live) {

    public LimitedFacts {
        facts = List.copyOf(facts);
    }

    /** How many live facts the listing left out; never negative. */
    public int notListed() {
        return Math.max(0, live - facts.size());
    }
}
