package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.kierat.drlshell.definitions.DiagnosticMapper;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactHandleRegistry;
import dev.kierat.drlshell.memory.QueryRunner;
import dev.kierat.drlshell.memory.ValueText;

/**
 * {@code /delete <pattern>}, {@code /update <pattern> <value>}: decides what a pattern's match
 * set *means* - zero, one, or many, {@code --all} or not - so {@link DeleteCommand} and
 * {@link UpdateCommand} each only ever branch on that decision, never re-derive it. What
 * happens *after* resolution (retract vs. replace) is unaffected - that code already exists,
 * in each command, for the {@code $N} case.
 *
 * <p>The {@code memory} package's own layering keeps {@link QueryRunner} unaware of
 * {@link FactHandleRegistry} and the live session; this class is where the two meet. It
 * never touches {@link Outcome} either - the wording a caller gives {@link Resolution.Invalid}
 * is that caller's own choice, the same manufactured-diagnostic discipline {@code
 * InsertCommand} already applies to a shape it refuses before ever reaching the compiler.
 */
public final class PatternAddress {

    private PatternAddress() {
    }

    /**
     * Reconciles {@code registry} against {@code session} first - the same discipline
     * {@code FactsCommand}/{@code Shell.retractFactsOfType} already apply before reading - so
     * a fact a rule's own consequence inserted (never through {@link FactHandleRegistry#assign})
     * is addressable too, not silently missed.
     *
     * <p>{@code argumentLabel} names the caller's own argument for the constraint-slot guard
     * below - {@code "/delete's argument"}, {@code "/update's pattern argument"}, {@code
     * "/facts's argument"} - so a located message can say which command's argument was
     * malformed. The session is {@code ruleBase}'s own, resolved fresh here rather than taken
     * as a parameter - naming its type would be the last {@code org.kie} import in this class.
     */
    public static Resolution resolve(RuleBase ruleBase,
            Supplier<RuleBase.Preamble> preambleSupplier, FactHandleRegistry registry,
            String pattern, boolean all, String argumentLabel) {
        var session = ruleBase.session();
        Optional<String> assignmentInConstraint = ValueText.callShapeBody(pattern)
                .flatMap(ValueText::firstAssignmentSegment)
                .map(mismatch -> assignmentInConstraintMessage(argumentLabel, mismatch));
        if (assignmentInConstraint.isPresent()) {
            // Refused before QueryRunner.matchFacts ever builds a synthetic resource - the
            // leak (a line, a column, the word "query") is closed by never reaching the
            // compiler, not by improving how DiagnosticMapper reports it.
            return new Resolution.Invalid(assignmentInConstraint.get());
        }

        registry.reconcile(session.getFactHandles());

        QueryRunner.MatchOutcome outcome =
                QueryRunner.matchFacts(ruleBase, preambleSupplier.get(), pattern);

        return switch (outcome) {
            case QueryRunner.MatchOutcome.NotAddressable ignored -> new Resolution.Invalid(
                    "'" + pattern + "' is not a single pattern - pattern addressing supports "
                            + "exactly one pattern, with no and/or/not/exists");
            case QueryRunner.MatchOutcome.Rejected(var failures, var preambleLineCount) ->
                    new Resolution.Invalid(firstFailureMessage(failures, preambleLineCount, pattern));
            case QueryRunner.MatchOutcome.Matched(var facts) -> resolved(pattern, facts, fact -> {
                // Not a separate method: entryOf's own KieSession/FactHandle parameter types
                // would be the last org.kie import in this class. Inlined here, `handle`'s type
                // is inferred rather than named, the same "var/inline chaining" discipline every
                // other command flipped to the SPI already uses.
                var handle = session.getFactHandle(fact);
                OptionalInt id = handle == null ? OptionalInt.empty() : registry.idOf(handle);
                return id.isEmpty()
                        ? Optional.<FactHandleRegistry.Entry>empty()
                        : Optional.of(new FactHandleRegistry.Entry(id.getAsInt(), handle));
            }, all);
        };
    }

    /**
     * @param pattern the user's own pattern text, quoted back only in the {@code from}-sourced
     *         refusal below - every other branch already has its own wording
     * @param entryLookup resolves one matched fact to its registry entry - a closure over the
     *         session and registry {@link #resolve} already holds, so this method itself never
     *         needs to name either type
     */
    private static Resolution resolved(String pattern, List<Object> facts,
            Function<Object, Optional<FactHandleRegistry.Entry>> entryLookup, boolean all) {
        if (facts.isEmpty()) {
            return new Resolution.NoMatches();
        }
        List<FactHandleRegistry.Entry> entries = new ArrayList<>(facts.size());
        for (Object fact : facts) {
            Optional<FactHandleRegistry.Entry> entry = entryLookup.apply(fact);
            if (entry.isEmpty()) {
                // A base pattern sourced via `from` or `accumulate` is exactly one pattern, so
                // the rewrite accepts it - but what it matches is never a genuine working-memory
                // fact, so the session answers no handle for it and there is no id to resolve it
                // to. Not a bug in this class. An earlier version threw here, arguing the case
                // unreachable for a match that came from working memory, which this one
                // deliberately does not.
                return new Resolution.Invalid("'" + pattern + "' does not address a fact in "
                        + "working memory - a pattern sourced via 'from' has no working-memory "
                        + "handle for this command to act on");
            }
            entries.add(entry.get());
        }
        if (entries.size() > 1 && !all) {
            return new Resolution.Ambiguous(entries.stream().map(FactHandleRegistry.Entry::id).toList());
        }
        return new Resolution.Resolved(entries);
    }

    /** {@code "$1, $2, $3"} - shared by {@code DeleteCommand} and {@code UpdateCommand}'s own ambiguous wording. */
    public static String idsText(List<Integer> ids) {
        return ids.stream().map(id -> "$" + id).reduce((a, b) -> a + ", " + b).orElse("");
    }

    /**
     * {@code =} assigns, {@code ==} matches - {@code argumentLabel}'s own text (e.g.
     * {@code "/delete's argument"}) names which command's argument is a constraint pattern, and
     * {@code mismatch.corrected()} is always present here (unlike the value-slot direction):
     * turning {@code =} into {@code ==} is always a clean, single-character fix.
     */
    private static String assignmentInConstraintMessage(String argumentLabel, ValueText.OperatorMismatch mismatch) {
        return "'" + mismatch.segment() + "' uses '=' to assign; " + argumentLabel
                + " is a constraint pattern, which matches with '==' - did you mean '"
                + mismatch.corrected() + "'?";
    }

    private static String firstFailureMessage(
            List<RuleBase.BuildFailure> failures, int preambleLineCount, String pattern) {
        return failures.stream()
                .findFirst()
                .map(failure -> DiagnosticMapper.mapSyntheticQuery(
                        failure, preambleLineCount, pattern).message())
                .orElse("'" + pattern + "' was rejected");
    }

    /** What {@link #resolve} decided a pattern's match set means. */
    public sealed interface Resolution {

        /** One or more entries to act on - {@code all} was given, or exactly one fact matched. */
        record Resolved(List<FactHandleRegistry.Entry> entries) implements Resolution {
        }

        /** More than one fact matched and {@code all} was not given - nothing acted on. */
        record Ambiguous(List<Integer> matchingIds) implements Resolution {
        }

        /** The pattern matched nothing - a warning shape, not an error. */
        record NoMatches() implements Resolution {
        }

        /** The pattern itself was refused - not a single pattern, or the real compiler rejected it. */
        record Invalid(String message) implements Resolution {
        }
    }
}
