package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.kierat.drlshell.memory.ValueText;
import dev.kierat.drlshell.spi.FactSnapshot;

/**
 * {@code Q-3}'s own decision for {@code /facts <pattern>} against a session with no local rule
 * base: the connector supplies primitives - enumerate by type, read a fact's fields - and this
 * class is the one shell-owned filter over the results, so "supported or not" stays a question
 * about primitives, answerable, rather than about semantics, which is not
 * ({@code docs/epic-g-engines-the-shell-does-not-own.adoc}'s own wording).
 *
 * <p><b>Deliberately not DRL.</b> One type, comma-separated field constraints, six comparison
 * operators, {@code its own coercion} - numeric where both sides parse as numbers, exact text
 * otherwise. No joins across types, no {@code eval}, no MVEL, no bound variables. A pattern this
 * class cannot parse is reported {@link Parsed.Invalid}, never silently matched against nothing.
 */
final class ReducedPatternFilter {

    // Mirrors ValueText.BARE_CALL_SHAPE exactly (that field is package-private to memory,
    // and re-deriving the identical shape here costs nothing since only the type name, group
    // 1, is needed on top of what ValueText.callShapeBody already extracts as group 2).
    private static final Pattern TYPE_NAME = Pattern.compile("^([A-Za-z_]\\w*)\\s*\\(.*\\)$", Pattern.DOTALL);

    // Order matters: a two-character operator must be tried before the one-character prefix
    // it starts with (<= before <, >= before >), or "age<=18" would parse as "<" applied to
    // the literal "=18". No bare "=" alternative - a constraint that used one is an assignment,
    // Person(name = "Ann"), which PatternAddress's own preflight already refuses for the
    // full-DRL path, and this reduced parser refuses identically by finding no operator at all.
    private static final Pattern CONSTRAINT =
            Pattern.compile("^\\s*([A-Za-z_]\\w*)\\s*(==|!=|<=|>=|<|>)\\s*(.+?)\\s*$", Pattern.DOTALL);

    private ReducedPatternFilter() {
    }

    sealed interface Parsed {
        record Ok(String typeName, List<Constraint> constraints) implements Parsed {}

        record Invalid(String message) implements Parsed {}
    }

    record Constraint(String field, Operator operator, String literal) {}

    enum Operator { EQ, NE, LT, LE, GT, GE }

    /** {@code pattern} is already known to contain {@code "("} - the caller's own dispatch decision. */
    static Parsed parse(String pattern) {
        String stripped = pattern.strip();
        // Structural, not merely "starts with Ident( and ends with )": TYPE_NAME's own ".*"
        // is greedy and would otherwise happily match "Person(age > 18) and Order()" as one
        // call shape, treating "age > 18) and Order(" as the body. leadingCallShapeEnd is the
        // paren/quote-depth-aware scanner that actually knows where the outermost "(" closes,
        // so a second pattern joined by "and" - valid, single-pattern-only DRL the full local
        // path rejects via the compiler - is rejected here too, structurally.
        if (ValueText.leadingCallShapeEnd(stripped) != stripped.length()) {
            return new Parsed.Invalid("'" + pattern + "' is not a single pattern - pattern addressing "
                    + "supports exactly one type with a parenthesized constraint list");
        }
        Matcher typeMatch = TYPE_NAME.matcher(stripped);
        if (!typeMatch.matches()) {
            return new Parsed.Invalid("'" + pattern + "' is not a single pattern - pattern addressing "
                    + "supports exactly one type with a parenthesized constraint list");
        }
        String typeName = typeMatch.group(1);
        Optional<String> body = ValueText.callShapeBody(stripped);
        if (body.isEmpty()) {
            return new Parsed.Invalid("'" + pattern + "' is not a single pattern - pattern addressing "
                    + "supports exactly one type with a parenthesized constraint list");
        }
        List<Constraint> constraints = new ArrayList<>();
        for (String segment : ValueText.splitTopLevel(body.get(), ',')) {
            if (segment.isBlank()) {
                continue;
            }
            Matcher constraintMatch = CONSTRAINT.matcher(segment);
            if (!constraintMatch.matches()) {
                return new Parsed.Invalid("'" + segment.strip() + "' is not a field constraint this "
                        + "session can filter without its own rule base - expected "
                        + "<field> ==|!=|<|<=|>|>= <value>");
            }
            constraints.add(new Constraint(constraintMatch.group(1),
                    operatorOf(constraintMatch.group(2)), constraintMatch.group(3)));
        }
        return new Parsed.Ok(typeName, constraints);
    }

    /** Every constraint holds against {@code snapshot}'s own rendered fields - {@code AND}, never anything richer. */
    static boolean matches(FactSnapshot snapshot, List<Constraint> constraints) {
        for (Constraint constraint : constraints) {
            String rendered = fieldValue(snapshot, constraint.field());
            if (rendered == null || !holds(rendered, constraint.operator(), constraint.literal())) {
                return false;
            }
        }
        return true;
    }

    private static String fieldValue(FactSnapshot snapshot, String fieldName) {
        for (FactSnapshot.Field field : snapshot.fields()) {
            if (field.name().equals(fieldName)) {
                return field.renderedValue();
            }
        }
        return null;
    }

    private static boolean holds(String rendered, Operator operator, String literal) {
        String literalTrimmed = literal.strip();
        return switch (operator) {
            case EQ -> rendered.equals(literalTrimmed);
            case NE -> !rendered.equals(literalTrimmed);
            case LT, LE, GT, GE -> ordered(rendered, operator, literalTrimmed);
        };
    }

    /**
     * {@code its own coercion}: numeric when both sides parse as a number, exact text order
     * otherwise - never DRL's own type-aware comparison, which this class has no declared field
     * type to consult in the first place ({@link FactSnapshot} carries only a rendered string).
     */
    private static boolean ordered(String rendered, Operator operator, String literal) {
        int comparison;
        try {
            comparison = Double.compare(Double.parseDouble(rendered), Double.parseDouble(literal));
        } catch (NumberFormatException e) {
            comparison = rendered.compareTo(literal);
        }
        return switch (operator) {
            case LT -> comparison < 0;
            case LE -> comparison <= 0;
            case GT -> comparison > 0;
            case GE -> comparison >= 0;
            default -> throw new IllegalStateException("EQ/NE never reach ordered() - unreachable");
        };
    }

    private static Operator operatorOf(String symbol) {
        return switch (symbol) {
            case "==" -> Operator.EQ;
            case "!=" -> Operator.NE;
            case "<" -> Operator.LT;
            case "<=" -> Operator.LE;
            case ">" -> Operator.GT;
            case ">=" -> Operator.GE;
            default -> throw new IllegalStateException("CONSTRAINT's own alternation - unreachable: " + symbol);
        };
    }
}
