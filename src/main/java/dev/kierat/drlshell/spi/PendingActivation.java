package dev.kierat.drlshell.spi;

import java.util.List;

/**
 * One activation on the agenda, not yet fired: the rule it would fire, and every fact it matched,
 * each already rendered to text - the same rendered-not-live discipline every read primitive in
 * this package follows ({@code Q-4}). {@code /agenda} groups these by agenda group; grouping is
 * the command layer's own concern, not this record's.
 */
public record PendingActivation(String ruleName, List<String> matchedFacts) {

    public PendingActivation {
        matchedFacts = List.copyOf(matchedFacts);
    }
}
