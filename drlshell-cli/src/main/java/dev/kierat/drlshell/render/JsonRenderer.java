package dev.kierat.drlshell.render;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.kierat.drlshell.Outcome;

/**
 * {@code --format json}: one compact JSON object per {@code Outcome}, one line per call -
 * NDJSON, the standard shape for a stream a downstream tool consumes incrementally rather than
 * one giant array closed only at the very end (which script mode, an unbounded sequence of
 * lines, cannot produce until it is already over).
 *
 * <p><b>A small, versioned envelope with a documented core and a generic tail - not one shape
 * per {@code Outcome} variant.</b> Freezing a public shape for every one of {@code Outcome}'s
 * many variants would be a cost with no caller asking for it. Every {@code Outcome} gets
 * {@code v}/{@code ok}/{@code kind}/{@code message} - {@code message} is the identical text
 * {@link TextRenderer} would print, rendered with color off and {@code quiet} off so it is
 * never suppressed (a JSON consumer wants one object per line, deterministically, and
 * {@code --quiet} is a text-formatting nicety with nothing to say about structured output);
 * an outcome {@link TextRenderer} renders as nothing for some other reason carries an empty
 * {@code message} rather than failing the line - see {@link #renderedMessage}. A
 * documented, stated subset carries real structured fields on top: {@link Outcome.QueryResult},
 * every {@code /fire}-shaped outcome (the other primary machine-actionable signal - {@link
 * Outcome.RulesFired}, {@link Outcome.FireFailed}, {@link Outcome.AgendaGroupFired}, {@link
 * Outcome.AgendaGroupFireFailed}), and {@link Outcome.Rejected} (the primary failure diagnostic
 * a CI pipeline needs a line/column from). Every other variant - including the two outcomes
 * that wrap another one, {@link Outcome.WorkingMemoryRefreshed} and {@link Outcome.EditSubmitted} -
 * is deliberately, not silently, left to the generic envelope. {@link Outcome.SessionReset}
 * (US-50) is one of them: its dropped-classpath-entries list is not given its own field, since
 * no story asks a CI pipeline to consume it structurally and the plain text {@link
 * #renderedMessage} already carries every dropped entry and why - revisit if a story asks.
 * {@link Outcome.EditAbandoned} (US-51) is another: {@code kind} already tells an abandoned edit
 * apart from an unchanged one, which is the distinction a consumer would act on, and the exit
 * status itself is in {@code message}. A structured {@code exitStatus} field would be a shape
 * frozen for nobody - revisit if a story asks. {@link Outcome.ClasspathRemoved} and
 * {@link Outcome.ClasspathRemovalRefused} (US-52) are two more: {@code ok} already separates a
 * completed removal from a refused one, and the retracted facts, the lost global values and the
 * dependent snippets are all in {@code message} - the same standing {@code ClasspathExtended}
 * and {@code ClasspathRejected} have had since US-04.
 *
 * <p>Hand-written, not Jackson: the value tree this class ever produces is a fixed set of JDK
 * types (an ordered map, a list, a string, a boolean, an integer, or {@code null}), so a
 * ~40-line recursive writer covers it with no reflection and no transitive dependency.
 */
public final class JsonRenderer {

    private JsonRenderer() {
    }

    /** No source/line context - interactive mode, or a startup-option outcome. */
    public static String render(Outcome outcome) {
        return write(envelope(outcome));
    }

    /** {@code ScriptDriver}'s own form: the file or {@code <stdin>} name and the 1-indexed line the unit began on. */
    public static String render(Outcome outcome, String source, int line) {
        Map<String, Object> fields = envelope(outcome);
        fields.put("source", source);
        fields.put("line", line);
        return write(fields);
    }

    private static Map<String, Object> envelope(Outcome outcome) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("v", 1);
        fields.put("ok", !outcome.isFailure());
        fields.put("kind", outcome.getClass().getSimpleName());
        fields.put("message", renderedMessage(outcome));

        switch (outcome) {
            case Outcome.QueryResult result -> {
                fields.put("columns", result.columns());
                fields.put("rows", result.rows().stream()
                        .map(row -> row.cells().stream().map(Outcome.FieldValue::value).toList())
                        .toList());
            }
            case Outcome.RulesFired fired -> {
                fields.put("total", fired.total());
                fields.put("byRule", byRuleList(fired.byRule()));
                fields.put("limitReached", fired.limitReached());
                fields.put("consequenceOutput", fired.consequenceOutput());
            }
            case Outcome.FireFailed failed -> {
                fields.put("firedBeforeFailure", failed.firedBeforeFailure());
                fields.put("byRule", byRuleList(failed.byRule()));
                fields.put("ruleName", failed.ruleName());
                fields.put("exception", failed.message());
                fields.put("consequenceOutput", failed.consequenceOutput());
            }
            case Outcome.AgendaGroupFired fired -> {
                fields.put("group", fired.group());
                fields.put("total", fired.total());
                fields.put("byRule", byRuleList(fired.byRule()));
                fields.put("limitReached", fired.limitReached());
                fields.put("consequenceOutput", fired.consequenceOutput());
            }
            case Outcome.AgendaGroupFireFailed failed -> {
                fields.put("group", failed.group());
                fields.put("firedBeforeFailure", failed.firedBeforeFailure());
                fields.put("byRule", byRuleList(failed.byRule()));
                fields.put("ruleName", failed.ruleName());
                fields.put("exception", failed.message());
                fields.put("consequenceOutput", failed.consequenceOutput());
            }
            case Outcome.Rejected rejected -> fields.put("diagnostics", diagnosticList(rejected.diagnostics()));
            default -> {
                // The generic tail (class Javadoc above) - v/ok/kind/message is the whole of
                // what this variant gets, deliberately.
            }
        }
        return fields;
    }

    /**
     * Rendered with color off, since JSON carries no ANSI, and with quiet off, so the one
     * suppression path gated on quiet is unreachable from here.
     *
     * <p><b>That is not the same as "the render is always present", which an earlier version of
     * this Javadoc claimed while calling {@code orElseThrow} on the strength of it.</b> The text
     * renderer has a second empty-returning path with nothing to do with quiet: an edit
     * submission whose inner results all render empty yields nothing at all. No caller builds
     * that shape today, but this class runs <em>after</em> {@code Shell.execute} has returned,
     * where the backstop cannot catch a throw, and the whole session would go with it. Degraded
     * to an empty message instead: a renderer's job is to render, not to assert an invariant
     * three classes away.
     */
    private static String renderedMessage(Outcome outcome) {
        TextRenderer.Options options = new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);
        return TextRenderer.render(outcome, options).orElse("");
    }

    private static List<Map<String, Object>> byRuleList(List<Outcome.RuleFiring> byRule) {
        return byRule.stream().map(firing -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rule", firing.ruleName());
            row.put("count", firing.count());
            return row;
        }).toList();
    }

    private static List<Map<String, Object>> diagnosticList(List<Outcome.Diagnostic> diagnostics) {
        return diagnostics.stream().map(diagnostic -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("message", diagnostic.message());
            row.put("line", diagnostic.line());
            row.put("column", diagnostic.column());
            row.put("sourceLine", diagnostic.sourceLine());
            return row;
        }).toList();
    }

    // ------------------------------------------------------------------------------- the writer

    private static String write(Map<String, Object> fields) {
        StringBuilder sb = new StringBuilder();
        writeValue(sb, fields);
        return sb.toString();
    }

    private static void writeValue(StringBuilder sb, Object value) {
        switch (value) {
            case null -> sb.append("null");
            case String s -> writeString(sb, s);
            case Boolean b -> sb.append(b);
            case Integer i -> sb.append((int) i);
            case Map<?, ?> map -> writeObject(sb, map);
            case List<?> list -> writeArray(sb, list);
            default -> throw new IllegalStateException("unsupported JSON value type: " + value.getClass());
        }
    }

    private static void writeObject(StringBuilder sb, Map<?, ?> fields) {
        sb.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : fields.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            writeString(sb, String.valueOf(entry.getKey()));
            sb.append(':');
            writeValue(sb, entry.getValue());
        }
        sb.append('}');
    }

    private static void writeArray(StringBuilder sb, List<?> items) {
        sb.append('[');
        boolean first = true;
        for (Object item : items) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            writeValue(sb, item);
        }
        sb.append(']');
    }

    private static void writeString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
