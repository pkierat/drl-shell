package dev.kierat.drlshell.command;

import java.util.List;

import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactSnapshot;

/**
 * What {@code PatternAddress} is for a session that has a rule base, this is for one that does
 * not: it resolves {@code <pattern>} to the facts it addresses using {@link ReducedPatternFilter}
 * over {@link Engine#facts}'s own enumeration, and applies the identical single-addressable rule
 * {@code PatternAddress} applies - one match acts, several without {@code --all} are refused and
 * listed, none is reported as no matches.
 *
 * <p><b>Added by the post-M19 whole-tree review ({@code Y1}).</b> {@code /facts <pattern>} was
 * the one command degraded this way when {@code M18} shipped ({@code US-43}'s third state);
 * {@code /delete <pattern>}, {@code /delete --all}, and {@code /update <pattern>} were left
 * reaching {@code Shell.ruleBase()} through {@code PatternAddress} and so answered {@code
 * Outcome.InternalError} on every attachment. The rule they share is here, once, rather than
 * copied into each - the same reason {@code PatternAddress} itself is one class and not three.
 *
 * <p>{@link #NOTE} is the single wording for "this shell matched it, the engine did not", read by
 * every command that degrades. Two copies of that sentence would be two claims about the same
 * semantics, free to drift.
 */
final class ReducedPatternAddress {

    /** {@code US-43}'s second scenario: the answer names what the filter cannot do. */
    static final String NOTE = "matched here, by this shell, not by the engine - no joins, no eval, "
            + "no bound variables, and this shell's own coercion, never DRL's";

    private ReducedPatternAddress() {
    }

    /** Mirrors {@code PatternAddress.Resolution}, over snapshots rather than live handles. */
    sealed interface Resolution {
        /** Nothing the engine enumerates matches the pattern. */
        record NoMatches() implements Resolution {}

        /** The pattern is not one this shell can filter without a rule base of its own. */
        record Invalid(String message) implements Resolution {}

        /** More than one match, and the caller did not pass {@code --all}. */
        record Ambiguous(List<Integer> matchingIds) implements Resolution {}

        /** Every fact the pattern addresses, in the engine's own enumeration order. */
        record Resolved(List<FactSnapshot> matches) implements Resolution {}
    }

    /**
     * @param all whether the caller passed {@code --all}; when {@code false}, more than one match
     *            is {@link Resolution.Ambiguous} rather than an instruction to act on all of them
     */
    static Resolution resolve(Engine engine, String pattern, boolean all) {
        ReducedPatternFilter.Parsed parsed = ReducedPatternFilter.parse(pattern);
        if (parsed instanceof ReducedPatternFilter.Parsed.Invalid(var message)) {
            return new Resolution.Invalid(message);
        }
        ReducedPatternFilter.Parsed.Ok ok = (ReducedPatternFilter.Parsed.Ok) parsed;
        List<FactSnapshot> matches = engine.facts(ok.typeName()).stream()
                .filter(snapshot -> ReducedPatternFilter.matches(snapshot, ok.constraints()))
                .toList();
        if (matches.isEmpty()) {
            return new Resolution.NoMatches();
        }
        if (matches.size() > 1 && !all) {
            return new Resolution.Ambiguous(matches.stream().map(snapshot -> snapshot.ref().id()).toList());
        }
        return new Resolution.Resolved(matches);
    }
}
