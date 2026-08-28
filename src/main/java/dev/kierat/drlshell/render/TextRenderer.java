package dev.kierat.drlshell.render;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * Turns an {@link Outcome} into the text a terminal shows, and nothing else: no stream is
 * written here (solution-design.adoc D-7 — {@code Shell.execute} returns data, never text).
 * Matched by an exhaustive {@code switch} over the sealed {@link Outcome} hierarchy (P-12),
 * so a later outcome case cannot be added without this renderer being revisited.
 *
 * <p>{@link Options#colorEnabled} and {@link Options#quiet} are passed in rather than read
 * from the environment — deciding whether a stream is a terminal, or whether {@code NO_COLOR}
 * is set, is the {@code io} layer's job (US-36), not this pure layer's.
 *
 * <p>Returns {@link Optional#empty()} for a confirmation suppressed by {@code --quiet}
 * (P-7). A {@code Rejected} outcome is never suppressed — P-7 requires {@code --quiet} to
 * leave errors alone.
 */
public final class TextRenderer {

    private static final String RED = "[31m";
    private static final String RESET = "[0m";

    private TextRenderer() {
    }

    public static Optional<String> render(Outcome outcome, Options options) {
        return switch (outcome) {
            case Outcome.Defined defined -> confirmation(options, defined(defined));
            case Outcome.Replaced replaced -> confirmation(options, replaced(replaced));
            case Outcome.Rejected rejected -> Optional.of(rejected(rejected, options));
            case Outcome.NoOp noOp -> confirmation(options, noOp.explanation());
            case Outcome.Inserted inserted -> confirmation(options, inserted(inserted));
            case Outcome.InsertedMany many -> confirmation(options, many.inserted().stream()
                    .map(TextRenderer::inserted)
                    .collect(Collectors.joining("\n")));
        };
    }

    /**
     * {@code $1  Person(name="Ann", age=30)} (US-16 task T7/T8) — the transcript's own
     * spacing exactly: two spaces after the handle id, no space around each field's {@code =}.
     * Field values come from {@code FactCodec.fieldsOf} (via {@code Outcome.Inserted}), never
     * a second reflective read here (P-14).
     */
    private static String inserted(Outcome.Inserted inserted) {
        return "$" + inserted.handleId() + "  " + inserted.typeName() + fieldValueList(inserted.fields());
    }

    private static String fieldValueList(List<Outcome.FieldValue> fields) {
        return fields.stream()
                .map(f -> f.name() + "=" + f.value())
                .collect(Collectors.joining(", ", "(", ")"));
    }

    /**
     * Follows each story's own transcript literally, brackets and all, rather than forcing
     * the two kinds to agree (US-08's task plan, "A Problem With the Story As Written"):
     * US-07's {@code Defined} carries no snippet id, US-08's does. An anonymous rule's name
     * (task T3) renders exactly like any other rule's — the point of giving it a real name is
     * that nothing downstream, including this method, needs to know it was generated.
     */
    private static String defined(Outcome.Defined defined) {
        return switch (defined.kind()) {
            case DECLARE -> "Declared type " + defined.name() + fieldList(defined.fields());
            case RULE -> "Defined rule \"" + defined.name() + "\"  [snippet " + defined.snippetId() + "]";
            default -> throw new IllegalArgumentException("no confirmation wording for " + defined.kind() + " yet");
        };
    }

    /** The existing {@code [snippet N, was snippet M]} wording (US-07), now shared by kind. */
    private static String replaced(Outcome.Replaced replaced) {
        String suffix = "  [snippet " + replaced.snippetId() + ", was snippet "
                + replaced.previousSnippetId() + "]";
        return switch (replaced.kind()) {
            case DECLARE -> "Replaced type " + replaced.name() + suffix;
            case RULE -> "Replaced rule \"" + replaced.name() + "\"" + suffix;
            default -> throw new IllegalArgumentException("no confirmation wording for " + replaced.kind() + " yet");
        };
    }

    private static Optional<String> confirmation(Options options, String text) {
        return options.quiet() ? Optional.empty() : Optional.of(text);
    }

    private static String fieldList(List<Outcome.FieldSpec> fields) {
        return fields.stream()
                .map(f -> f.name() + ": " + f.type())
                .collect(Collectors.joining(", ", "(", ")"));
    }

    private static String rejected(Outcome.Rejected rejected, Options options) {
        StringBuilder text = new StringBuilder();
        for (Outcome.Diagnostic diagnostic : rejected.diagnostics()) {
            text.append(diagnosticBlock(diagnostic, options)).append('\n');
        }
        text.append("Snippet rejected. Rule base and working memory unchanged.");
        return text.toString();
    }

    private static String diagnosticBlock(Outcome.Diagnostic diagnostic, Options options) {
        String header = "Error: " + diagnostic.message();
        StringBuilder block = new StringBuilder(colorize(header, options));

        // A missing sourceLine is DiagnosticMapper's own signal that the mapped line could
        // not be located in the snippet's own text — printing "at line N" here would be
        // exactly the invented position P-10 rules out, so the message stands alone. A
        // genuinely blank offending line (the rare case both are simultaneously true) shares
        // this fallback; accepted as a minor, documented simplification.
        if (!diagnostic.sourceLine().isEmpty()) {
            block.append('\n').append("  at line ").append(diagnostic.line());
            block.append('\n').append("      ").append(diagnostic.sourceLine());
            if (diagnostic.column().isPresent()) {
                block.append('\n').append("      ")
                        .append(" ".repeat(diagnostic.column().getAsInt() - 1)).append('^');
            }
        }
        return block.toString();
    }

    private static String colorize(String text, Options options) {
        return options.colorEnabled() ? RED + text + RESET : text;
    }

    public record Options(boolean colorEnabled, boolean quiet) {
    }
}
