package dev.kierat.drlshell.memory;

/**
 * What {@link FactCodec} produced from one value expression or assignment list. Deliberately
 * not an {@code Outcome} (P-14, layering): {@code memory} has no dependency on the {@code
 * shell} package, so a caller there — {@code InsertCommand}, US-16 task T7 — translates a
 * {@link Rejected} into a located {@code Outcome.Diagnostic}, the same way {@code RuleBase}'s
 * own {@code BuildFailure} is translated by {@code DiagnosticMapper} rather than constructing
 * an {@code Outcome} itself.
 */
public sealed interface FactConstructionResult {

    /** A fact was built and every field named in the input was set on it. */
    record Constructed(Object fact) implements FactConstructionResult {}

    /** Construction was refused; nothing was built. {@code message} names the type or field at fault. */
    record Rejected(String message) implements FactConstructionResult {}
}
