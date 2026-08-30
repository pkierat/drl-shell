package dev.kierat.drlshell.definitions;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.memory.FactCodec;

/**
 * A named query's own parameter list, recovered from its {@code verbatimSource} — never from
 * the {@code KieBase}: {@code QueryImpl.getParameters()} reports every declared type as
 * {@code Object} (`US-10`'s own finding,
 * `docs/tasks/M5/milestone-a-complete-rule-language.adoc`'s {@code <<query-columns>>}).
 * {@code Shell.submitQuery} reads a signature once, at definition time, for its own
 * confirmation; `US-23`'s named-query invocation path is this class's second real caller,
 * reading the same signature again at invocation time to check arity and to render an
 * "expected signature" rejection message — the reuse `P-4` asks for on a second real caller,
 * not before.
 */
public record QuerySignature(String definedName, List<Outcome.FieldSpec> parameters) {

    // Moved from Shell (US-10) unchanged. Quoted form only — RULE_NAME's own precedent (a bare,
    // unquoted query name is valid DRL, measured, but no story scenario exercises one). The
    // parameter list is optional because DRL itself accepts a query with no parens at all
    // (`query "everyone" $p : Person() end`, measured) — group 2 is null in that case.
    private static final Pattern QUERY_HEADER =
            Pattern.compile("\\bquery\\s+\"([^\"]*)\"\\s*(?:\\(([^)]*)\\))?");

    public static Optional<QuerySignature> parse(String verbatimSource) {
        Matcher matcher = QUERY_HEADER.matcher(verbatimSource);
        if (!matcher.find()) {
            return Optional.empty();
        }
        return Optional.of(new QuerySignature(matcher.group(1), parseParameterList(matcher.group(2))));
    }

    /**
     * {@code "(" + "type name, ..." + ")"} — the story's own transcript shape (raw
     * {@code type name} pairs, no colons), not {@code TextRenderer.fieldList}'s {@code "name:
     * type"} shape. Kept here rather than in {@code render} (a different package, a different
     * concern): this renders a signature for a rejection message, not a confirmation.
     */
    public String parameterListText() {
        StringBuilder text = new StringBuilder("(");
        for (int i = 0; i < parameters.size(); i++) {
            if (i > 0) {
                text.append(", ");
            }
            Outcome.FieldSpec parameter = parameters.get(i);
            text.append(parameter.type()).append(' ').append(parameter.name());
        }
        return text.append(')').toString();
    }

    /**
     * {@code <params>} split on top-level commas ({@link FactCodec#splitTopLevel}), each
     * segment split on its last run of whitespace into a {@code (type, name)} pair. Moved from
     * {@code Shell} unchanged (US-09, US-10): shared by a function's parameter list and a
     * query's — the identical DRL shape. {@code rawParameters} is {@code null} for a query with
     * no parens at all ({@link #QUERY_HEADER}'s own optional group) — treated as an empty
     * parameter list, never a {@code NullPointerException}.
     */
    public static List<Outcome.FieldSpec> parseParameterList(@Nullable String rawParameters) {
        if (rawParameters == null || rawParameters.isBlank()) {
            return List.of();
        }
        List<Outcome.FieldSpec> parameters = new ArrayList<>();
        for (String segment : FactCodec.splitTopLevel(rawParameters, ',')) {
            String trimmed = segment.strip();
            int lastWhitespace = lastWhitespaceIndex(trimmed);
            if (lastWhitespace < 0) {
                continue;
            }
            String type = trimmed.substring(0, lastWhitespace).strip();
            String name = trimmed.substring(lastWhitespace + 1).strip();
            parameters.add(new Outcome.FieldSpec(name, type));
        }
        return parameters;
    }

    private static int lastWhitespaceIndex(String text) {
        for (int i = text.length() - 1; i >= 0; i--) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }
}
