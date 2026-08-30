package dev.kierat.drlshell.definitions;

import java.util.List;

/**
 * Assembles the {@code package} declaration plus every active global that precedes a
 * resource's own content (solution-design.adoc D-3), forced by C-1: a rule cannot see a
 * global declared in a sibling resource — neither from its consequence nor from its
 * constraint — so every rule, query and function resource carries its own copy of the
 * globals in force.
 *
 * <p><b>Correction (C-1, amended 2026-08-30): this is a globals mechanism, not an imports
 * one.</b> C-1 originally included imports in the preamble "on the same reasoning rather
 * than on a distinction the engine does not document". Measured since, with controls, in
 * all four positions an import can occupy — pattern type, Java-dialect consequence, static
 * import in a constraint, and a declared type's field type — an import declared in <em>any</em>
 * resource is visible to <em>every</em> resource. The {@code imports} parameter below is
 * therefore expected to be empty, and is kept rather than deleted: it is the seam this
 * decision would need back if a later measurement ever narrows that correction, and a
 * deleted parameter would have to be reintroduced through every caller.
 *
 * <p>Stateless and kind-agnostic on purpose. This class does not know what a "declare
 * resource" is, and must not: D-13 requires a declare resource's preamble to carry the
 * package line and never any globals, but deciding <em>which</em> lists to
 * pass for a declare resource versus a rule resource is {@code Shell}'s policy (US-08 task
 * T4 — its own {@code declarePreamble}/{@code rulePreamble} call sites), not something baked
 * in here. Callers pass exactly the lines they want; this class only concatenates and counts
 * them.
 *
 * <p>The reported {@link Preamble#lineCount()} is measured from the assembled text, never a
 * separate calculation that could drift from it — {@code DiagnosticMapper} (task T6)
 * subtracts this count from the engine's line numbers to locate an error in what the user
 * actually typed (C-4), and that offset is not a constant: it grows with every active import
 * and global.
 */
public final class PreambleBuilder {

    private PreambleBuilder() {
    }

    /**
     * Each entry in {@code imports} and {@code globals} is assumed to be exactly one line of
     * DRL source — true for every import and global {@link dev.kierat.drlshell.InputClassifier}
     * recognizes, since both are single-line, semicolon-terminated constructs. Incidental
     * leading or trailing whitespace on an entry is trimmed so it cannot silently contribute
     * a second line to the count.
     */
    public static Preamble build(List<String> imports, List<String> globals) {
        StringBuilder text = new StringBuilder();
        text.append("package ").append(ResourceNamer.PACKAGE).append(";\n");
        for (String line : imports) {
            text.append(line.strip()).append('\n');
        }
        for (String line : globals) {
            text.append(line.strip()).append('\n');
        }

        String built = text.toString();
        return new Preamble(built, (int) built.lines().count());
    }

    /** The assembled preamble text, and exactly how many lines it occupies. */
    public record Preamble(String text, int lineCount) {
    }
}
