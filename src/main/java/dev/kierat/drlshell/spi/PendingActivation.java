package dev.kierat.drlshell.spi;

import java.util.List;

/**
 * One activation on the agenda, not yet fired: the rule it would fire, that activation's own
 * salience, and every fact it matched, each already rendered to text - the same rendered-not-live
 * discipline every read primitive in this package follows ({@code Q-4}). {@code /agenda} groups
 * these by agenda group and orders them within a group by salience descending; both are the
 * command layer's own concern, not this record's.
 *
 * <p>{@code salience} is the activation's own, not looked up from {@link RuleDescriptor} by rule
 * name: the engine allows a salience <em>expression</em>, evaluated per match, so two activations
 * of the same rule are not guaranteed to share one salience value. Carrying it here rather than
 * requiring a second lookup is what keeps that case correct.
 */
public record PendingActivation(String ruleName, int salience, List<String> matchedFacts) {

    public PendingActivation {
        matchedFacts = List.copyOf(matchedFacts);
    }
}
