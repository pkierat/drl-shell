package dev.kierat.drlshell.jdi;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.kierat.drlshell.spi.EngineRefusedException;

/**
 * {@code T-10} of {@code docs/tasks/M20/jdi-machinery.adoc}: the author's value text is
 * constructed target-side, which this machinery can do only for a constructor call with literal
 * arguments - {@code Type(field = literal, field = literal, ...)}, where a literal is a quoted
 * string, {@code true}/{@code false}, {@code null}, or a number. Anything else - a nested
 * constructor, a method call, an MVEL expression - is refused here, naming the limit, rather than
 * half-parsed: this module depends on nothing that could evaluate an arbitrary expression
 * (no {@code drools-mvel}, no compiler), so there is no fallback to reach for.
 */
final class LiteralExpression {

    private static final Pattern CALL_SHAPE = Pattern.compile("^([A-Za-z_]\\w*)\\s*\\((.*)\\)$", Pattern.DOTALL);
    private static final Pattern INTEGRAL = Pattern.compile("[+-]?\\d+");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?\\d+\\.\\d+");

    private LiteralExpression() {
    }

    record Parsed(String typeName, List<FieldAssignment> fields) {}

    record FieldAssignment(String name, LiteralValue value) {}

    sealed interface LiteralValue {
        record StringLiteral(String value) implements LiteralValue {}

        record LongLiteral(long value) implements LiteralValue {}

        record DoubleLiteral(double value) implements LiteralValue {}

        record BooleanLiteral(boolean value) implements LiteralValue {}

        record NullLiteral() implements LiteralValue {}
    }

    static Parsed parse(String expression) {
        Matcher shape = CALL_SHAPE.matcher(expression.strip());
        if (!shape.matches()) {
            throw new EngineRefusedException("not a constructor call with literal arguments "
                    + "(Type(field = value, ...)): " + expression);
        }
        String typeName = shape.group(1);
        String body = shape.group(2).strip();
        List<FieldAssignment> fields = new ArrayList<>();
        if (!body.isEmpty()) {
            for (String segment : splitTopLevel(body)) {
                fields.add(parseAssignment(segment.strip(), expression));
            }
        }
        return new Parsed(typeName, fields);
    }

    static LiteralValue parseBareLiteral(String expression) {
        return parseLiteral(expression.strip(), expression);
    }

    private static FieldAssignment parseAssignment(String segment, String wholeExpression) {
        int eq = segment.indexOf('=');
        if (eq < 0) {
            throw new EngineRefusedException(
                    "expected field = literal in '" + segment + "' of: " + wholeExpression);
        }
        String field = segment.substring(0, eq).strip();
        String valueText = segment.substring(eq + 1).strip();
        return new FieldAssignment(field, parseLiteral(valueText, wholeExpression));
    }

    private static LiteralValue parseLiteral(String text, String wholeExpression) {
        if ("null".equals(text)) {
            return new LiteralValue.NullLiteral();
        }
        if ("true".equals(text)) {
            return new LiteralValue.BooleanLiteral(true);
        }
        if ("false".equals(text)) {
            return new LiteralValue.BooleanLiteral(false);
        }
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            return new LiteralValue.StringLiteral(unescape(text.substring(1, text.length() - 1)));
        }
        if (DECIMAL.matcher(text).matches()) {
            return new LiteralValue.DoubleLiteral(Double.parseDouble(text));
        }
        if (INTEGRAL.matcher(text).matches()) {
            return new LiteralValue.LongLiteral(Long.parseLong(text));
        }
        throw new EngineRefusedException("only a literal value is supported here (a quoted string, a number, "
                + "true/false, or null) - not '" + text + "' in: " + wholeExpression);
    }

    private static String unescape(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(++i);
                sb.append(switch (next) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case '"' -> '"';
                    case '\\' -> '\\';
                    default -> next;
                });
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Splits {@code body} on top-level commas - quote-aware, so a comma inside a string survives. */
    private static List<String> splitTopLevel(String body) {
        List<String> parts = new ArrayList<>();
        boolean inQuotes = false;
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '"' && (i == 0 || body.charAt(i - 1) != '\\')) {
                inQuotes = !inQuotes;
            } else if (!inQuotes && c == ',') {
                parts.add(body.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(body.substring(start));
        return parts;
    }
}
