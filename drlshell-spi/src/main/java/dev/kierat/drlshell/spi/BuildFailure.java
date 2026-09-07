package dev.kierat.drlshell.spi;

import org.jspecify.annotations.Nullable;

/**
 * One compile diagnostic, naming the snippet it belongs to - never a resource path. Today's
 * {@code RuleBase.BuildFailure} names a resource path because that is how the local engine reports
 * a failure, and {@code DiagnosticMapper} inverts that path back to a snippet id through {@code
 * ResourceNamer.idFor}; across this boundary there is no path to invert, since a remote engine
 * never had this shell's generated resource names ({@code T-7} of the M16 plan). An
 * implementation therefore performs that inversion itself, before the failure ever crosses here.
 *
 * <p>{@code snippetId} is a raw, nullable id rather than the typed {@code SnippetId} deliberately
 * - the same reason {@code Outcome} itself uses a raw {@code int}: {@code SnippetId} lives in
 * {@code definitions}, which belongs to {@code cli} in the module layout Epic G obliges, and this
 * package must not depend on it. {@code null} when a failure cannot be attributed to any one
 * snippet (a whole-project rebuild failure, for instance) - {@code DiagnosticMapper}'s own
 * {@code Optional<SnippetId>} gap, carried across unchanged rather than closed.
 *
 * <p>{@code line} and {@code column} are already offset against the snippet's own source, not the
 * engine's generated preamble ({@code C-4}'s arithmetic is an implementation's own business now,
 * per {@code T-7}).
 */
public record BuildFailure(@Nullable Integer snippetId, String message, int line,
        @Nullable Integer column) {}
