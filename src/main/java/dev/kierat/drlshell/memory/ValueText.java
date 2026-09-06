package dev.kierat.drlshell.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

/**
 * The half of what {@link FactCodec} used to be that touches no declared type, no classloader,
 * and no MVEL: rendering a value to the notation this shell always shows it in, and the
 * structural, quote-aware scanning several commands need to make sense of call-shaped value and
 * pattern text - {@code Type(field = value, …)} - before any of it reaches the compiler or the
 * engine (T-6 of the M16 plan). Every method here is a pure function of the text or value handed
 * to it; nothing here resolves a type or reads a fact's fields, which is why this class, unlike
 * {@link FactCodec}, imports no Drools type at all.
 *
 * <p>Split out rather than duplicated: {@link FactCodec#fieldsOf}/{@link FactCodec#fieldDetailsOf}
 * still need {@link #renderValue}, and {@link FactCodec#construct} still needs every scanner
 * here, so both classes stay in this package and call across freely - the same package, never a
 * copy of the other's logic.
 */
public final class ValueText {

    // A single non-dotted identifier followed by a parenthesized argument list spanning to
    // the end of the (stripped) input - the shape shared by an assignment list and a bare,
    // "new"-less constructor call. "new Person(...)" never matches: the space after "new"
    // breaks the identifier immediately before the required "(". Nor does "Coord.of(...)" or
    // "Invoice.builder()....build()": a dot, or trailing content after the first matching
    // ")", breaks the match - both correctly fall through to the Java-expression path.
    static final Pattern BARE_CALL_SHAPE = Pattern.compile("^([A-Za-z_]\\w*)\\s*\\((.*)\\)$", Pattern.DOTALL);

    private ValueText() {
    }

    /**
     * The same quoting/{@code null} rule a fact's own fields are rendered with, exposed for a
     * caller that has a bound value of unknown shape and no fact of its own to read fields from
     * - {@code QueryRunner}'s own scalar query-result cells, which are not necessarily a
     * declared type's field at all.
     */
    public static String renderValue(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String s) {
            return "\"" + escape(s) + "\"";
        }
        return String.valueOf(value);
    }

    /**
     * Escapes every control character, not only the backslash and the quote. A literal newline
     * broke both this method's pasteable-into-{@code /insert} promise and the {@code /facts}
     * table layout, since a row's own newline breaks out of its columns.
     *
     * <p>Deliberately a second, independent copy of the JSON writer's identical escaping rather
     * than a shared helper across a package boundary this project keeps decoupled on purpose.
     */
    private static String escape(String value) {
        StringBuilder sb = new StringBuilder(value.length());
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
        return sb.toString();
    }

    /**
     * Splits on {@code separator} outside quotes and outside nested parens/brackets/braces.
     * Package-private-in-spirit but {@code public}: {@code InsertCommand} reuses it verbatim to
     * split {@code /insert}'s own argument list on top-level {@code ;} - the identical
     * scanning discipline, not a second, independently-maintained copy of it.
     */
    public static List<String> splitTopLevel(String content, char separator) {
        if (content.isBlank()) {
            return List.of();
        }
        List<String> parts = new ArrayList<>();
        int start = 0;
        LiteralAwareCursor cursor = new LiteralAwareCursor(content);
        while (cursor.advance()) {
            if (cursor.current() == separator && cursor.depth() == 0) {
                parts.add(content.substring(start, cursor.index()));
                start = cursor.index() + 1;
            }
        }
        parts.add(content.substring(start));
        return parts;
    }

    /**
     * The index immediately after {@code text}'s leading {@code Ident(...)}-shaped chunk's own
     * closing paren - the boundary between a pattern and whatever follows it, for
     * {@code /update <pattern> <value>}, where both are call-shaped and sit back to back with
     * only whitespace between them: {@code Person(name == "Ann") Person(name = "Ann", age =
     * 31)}. {@code -1} if {@code text} never returns to paren-depth zero having gone positive
     * - malformed input, reported by the caller rather than indexed into.
     *
     * <p>Driven by the same {@link LiteralAwareCursor} {@link #splitTopLevel} scans with,
     * stopping at the <em>first</em> boundary rather than splitting on every occurrence of a
     * separator - a different question asked of one scanner, not a second, independently
     * maintained one.
     */
    public static int leadingCallShapeEnd(String text) {
        boolean sawOpenParen = false;
        LiteralAwareCursor cursor = new LiteralAwareCursor(text);
        while (cursor.advance()) {
            char c = cursor.current();
            if (c == '(') {
                sawOpenParen = true;
            } else if (c == ')' && sawOpenParen && cursor.depth() == 0) {
                return cursor.index() + 1;
            }
        }
        return -1;
    }

    // -------------------------------------------------------------------- which slot takes which operator

    /**
     * A field-constraint or field-assignment segment that used the wrong operator for its
     * slot, and - where there is a clean, unambiguous fix - the corrected segment.
     * {@code corrected} is {@code null} for {@code !=}/{@code <=}/{@code >=} found in a value
     * slot: none of the three has a single-character assignment equivalent the way {@code ==}
     * does, so no suggestion is offered rather than a wrong one.
     */
    public record OperatorMismatch(String segment, @Nullable String corrected) {}

    /**
     * {@code Ident(...)} spanning the whole of {@code text}, body only - the same shape
     * {@link #BARE_CALL_SHAPE} already recognizes inside {@code FactCodec.construct} and
     * {@code FactCodec.parseAssignmentList}, extracted so a caller outside this class ({@code
     * PatternAddress}) can ask the identical shape question about a <em>pattern</em> rather
     * than a value, the same way it already reuses {@link #splitTopLevel}/
     * {@link #leadingCallShapeEnd} for a different shape question.
     */
    public static Optional<String> callShapeBody(String text) {
        Matcher shape = BARE_CALL_SHAPE.matcher(text.strip());
        return shape.matches() ? Optional.of(shape.group(2)) : Optional.empty();
    }

    /**
     * The first top-level segment of a value slot's call-shape body that uses a relational
     * operator (a comparison) instead of an assignment - {@code Person(name == "Ann")}'s
     * {@code "name == \"Ann\""}. {@link Optional#empty()} if every segment is a plain
     * assignment or the body has no segments at all (in which case {@code FactCodec.construct}
     * is looking at a genuine missing-{@code new} typo, not this defect).
     */
    public static Optional<OperatorMismatch> firstRelationalSegment(String callShapeBody) {
        for (String segment : splitTopLevel(callShapeBody, ',')) {
            int operatorStart = relationalOperatorIndex(segment);
            if (operatorStart >= 0) {
                String operator = segment.substring(operatorStart, operatorStart + 2);
                String corrected = "==".equals(operator)
                        ? (segment.substring(0, operatorStart) + "=" + segment.substring(operatorStart + 2)).strip()
                        : null;
                return Optional.of(new OperatorMismatch(segment.strip(), corrected));
            }
        }
        return Optional.empty();
    }

    /**
     * The mirror image of {@link #firstRelationalSegment} - the first top-level segment of a
     * <em>constraint</em> slot's call-shape body that uses a bare {@code =} (an assignment)
     * instead of a comparison - {@code Person(name = "Ann")}'s {@code "name = \"Ann\""},
     * addressed by {@code /delete}/{@code /update}/{@code /facts}. Unlike the value-slot
     * direction, the fix is always a clean, single-character insertion - {@code =} becomes
     * {@code ==} - so {@code corrected} is never {@code null} here.
     */
    public static Optional<OperatorMismatch> firstAssignmentSegment(String callShapeBody) {
        for (String segment : splitTopLevel(callShapeBody, ',')) {
            int eq = bareEqualsIndex(segment);
            if (eq >= 0) {
                String corrected = (segment.substring(0, eq) + "==" + segment.substring(eq + 1)).strip();
                return Optional.of(new OperatorMismatch(segment.strip(), corrected));
            }
        }
        return Optional.empty();
    }

    /**
     * The index of the first character of a relational operator ({@code ==}/{@code !=}/
     * {@code <=}/{@code >=}) in {@code segment}, quote-aware; {@code -1} if none. The mirror
     * image of {@link #bareEqualsIndex}: that method finds a bare {@code =} and explicitly
     * excludes these four; this one finds exactly these four.
     */
    private static int relationalOperatorIndex(String segment) {
        LiteralAwareCursor cursor = new LiteralAwareCursor(segment);
        while (cursor.advance()) {
            int i = cursor.index();
            if (cursor.current() == '=' && i > 0) {
                char prev = segment.charAt(i - 1);
                if (prev == '=' || prev == '!' || prev == '<' || prev == '>') {
                    return i - 1;
                }
            }
        }
        return -1;
    }

    /**
     * The index of a bare {@code =} in {@code segment} - never part of {@code ==}/{@code !=}/
     * {@code <=}/{@code >=}. Package-visible rather than private: {@code
     * FactCodec.parseAssignmentList} needs the identical scan for its own, unrelated reason
     * (splitting a field name from its value expression), and this is the one copy of it.
     */
    static int bareEqualsIndex(String segment) {
        LiteralAwareCursor cursor = new LiteralAwareCursor(segment);
        while (cursor.advance()) {
            int i = cursor.index();
            if (cursor.current() == '=') {
                char prev = i > 0 ? segment.charAt(i - 1) : '\0';
                char next = i + 1 < segment.length() ? segment.charAt(i + 1) : '\0';
                boolean partOfRelational = next == '=' || prev == '=' || prev == '!' || prev == '<' || prev == '>';
                if (!partOfRelational) {
                    return i;
                }
            }
        }
        return -1;
    }
}
