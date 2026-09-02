package dev.kierat.drlshell.memory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.kie.api.definition.type.FactType;
import org.mvel2.MVEL;
import org.mvel2.ParserConfiguration;
import org.mvel2.ParserContext;

import dev.kierat.drlshell.definitions.ResourceNamer;

/**
 * The single reflection boundary: constructs a fact of a declared type from either input
 * notation and reads one back for rendering. Nothing else in the codebase may call
 * {@link FactType#set} or a generated declared type's getters/setters once this exists.
 *
 * <p>{@link #constructFromAssignments} realizes {@code Person(name = "Ann", age = 30)} in two
 * steps: {@link FactType#newInstance()} for the target class, then each <em>value</em>
 * expression evaluated through MVEL and assigned via {@link FactType#set}. Evaluating values
 * individually - rather than as one {@code with { … }} block - localizes a bad expression to
 * one field; a hand-written literal parser was rejected for the same reason: it would break at
 * the first {@code new BigDecimal("1.5")}.
 *
 * <p>{@link #constructFromExpression} realizes {@code new Person("Ann", 30)},
 * {@code Invoice.builder()....build()} or {@code Coord.of(7, 8)} - any expression yielding an
 * object - by handing the whole text to MVEL with a {@code ParserContext} built from the
 * engine's own classloader: the same one every declared type's generated class is loaded
 * through, which also resolves the user's classpath, so one {@code ParserContext} serves both.
 *
 * <p>{@link #construct} is the one entry point behind both parsers: it tells the two notations
 * apart by shape - {@code Type(field = value, …)} is not valid Java, and a Java expression
 * never takes that form, so there is no ambiguity to resolve - and rejects a bare,
 * non-{@code new} constructor call such as {@code Person("Ann", 30)} with the exact
 * correction, rather than guessing.
 *
 * <p>Every target reachable through this class is a {@code declare}d type - a POJO built via
 * a no-arg constructor and setters is out of scope until an import can resolve one.
 * {@code GeneratedDeclaredType}'s own characterization test confirms a declared type always
 * has a no-arg constructor, so {@link FactType#newInstance()} itself never fails - only
 * evaluating a value expression or assigning its result to the new instance can (a wrong-typed
 * value, e.g. {@code age = "thirty"}, throws a {@code ClassCastException} from the generated
 * accessor, not from evaluation), and both are guarded. The classloader and every declared
 * type's {@link Class} are resolved afresh on every call, never cached: redeclaring a type
 * replaces its generated {@code Class} underneath an unchanged {@code FactType}, and a cached
 * reference here would reproduce that defect one layer up.
 */
public final class FactCodec {

    // A single non-dotted identifier followed by a parenthesized argument list spanning to
    // the end of the (stripped) input - the shape shared by an assignment list and a bare,
    // "new"-less constructor call. "new Person(...)" never matches: the space after "new"
    // breaks the identifier immediately before the required "(". Nor does "Coord.of(...)" or
    // "Invoice.builder()....build()": a dot, or trailing content after the first matching
    // ")", breaks the match - both correctly fall through to the Java-expression path.
    private static final Pattern BARE_CALL_SHAPE = Pattern.compile("^([A-Za-z_]\\w*)\\s*\\((.*)\\)$", Pattern.DOTALL);
    private static final Pattern FIELD_NAME = Pattern.compile("^[A-Za-z_]\\w*$");

    // Every declared type is generated into this one DRL package (RuleBase, ResourceNamer):
    // FactType.getPackageName() reads "shell" for any declare, never configurable. MVEL does
    // not resolve a simple name through the classloader alone (it reports "could not resolve
    // class: Person" with the classloader correctly wired but no import); a package import is
    // what actually makes every declared type's simple name resolvable, with no need to
    // enumerate them one by one. R11 (post-M7 code review): reads ResourceNamer's own copy of
    // this literal rather than holding a second, independent one.
    private static final String DECLARED_TYPE_PACKAGE = ResourceNamer.PACKAGE;

    private final Function<String, Optional<FactType>> typeResolver;
    private final Supplier<ClassLoader> classLoaderSupplier;

    /**
     * @param typeResolver looks a declared (or, later, imported) type up by simple name
     * @param classLoaderSupplier the engine's own classloader - supplied lazily and re-fetched
     *         on every use, never cached, so a redeclaration's new generation is reachable
     *         immediately
     */
    public FactCodec(Function<String, Optional<FactType>> typeResolver, Supplier<ClassLoader> classLoaderSupplier) {
        this.typeResolver = typeResolver;
        this.classLoaderSupplier = classLoaderSupplier;
    }

    /**
     * The single entry point: dispatches {@code value} to {@link #constructFromAssignments}
     * or {@link #constructFromExpression} by shape, or rejects a bare constructor call with
     * the exact {@code new} correction.
     */
    public FactConstructionResult construct(String value) {
        Optional<ParsedAssignmentList> assignments = parseAssignmentList(value);
        if (assignments.isPresent()) {
            return constructFromAssignments(assignments.get().typeName(), assignments.get().fields());
        }
        Optional<String> bareBody = callShapeBody(value);
        if (bareBody.isPresent()) {
            Optional<OperatorMismatch> comparison = firstRelationalSegment(bareBody.get());
            return comparison.map(operatorMismatch -> new FactConstructionResult.Rejected(comparisonInValueSlotMessage(operatorMismatch)))
                    .orElseGet(() -> new FactConstructionResult.Rejected(
                            "'%1$s' is not a valid expression - did you mean 'new %1$s'?".formatted(value.strip())));
        }
        return constructFromExpression(value);
    }

    /**
     * A value slot ({@code /insert}'s and {@code /update}'s own value argument) given a
     * comparison - {@code Person(name == "Ann")} - used to fall straight into the generic "did
     * you mean 'new ...'" message {@link #construct} still gives a genuine missing-{@code new}
     * typo; that suggestion is not valid Java either, since {@code ==} has no meaning as a bare
     * constructor argument. This states the actual rule instead: a value position assigns,
     * with {@code =}; {@code ==} compares.
     */
    private static String comparisonInValueSlotMessage(OperatorMismatch mismatch) {
        String stated = "'" + mismatch.segment() + "' uses a comparison operator; a value position "
                + "assigns, with '='";
        return mismatch.corrected() == null
                ? stated + " - not a comparison"
                : stated + " - did you mean '" + mismatch.corrected() + "'?";
    }

    /**
     * {@code Type(field = value, …)}. Every field name is validated against the {@link
     * FactType}, every value expression evaluated, and every value assigned to the new
     * instance, before anything is handed back to a caller - a rejection at any of the three
     * points leaves nothing half-built. Assignment ({@code FactType.set}) can itself fail - a
     * value of the wrong type (e.g. {@code age = "thirty"} against an {@code int} field)
     * surfaces from the generated accessor as a {@code ClassCastException} - so it is guarded
     * exactly like evaluation, one field at a time, rather than left to throw out of
     * {@code Shell.execute}.
     */
    public FactConstructionResult constructFromAssignments(String typeName, Map<String, String> assignments) {
        Optional<FactType> resolved = typeResolver.apply(typeName);
        if (resolved.isEmpty()) {
            return new FactConstructionResult.Rejected("unknown type '" + typeName + "'");
        }
        FactType factType = resolved.get();
        ClassLoader classLoader = classLoaderSupplier.get();

        Map<String, Object> evaluated = new LinkedHashMap<>();
        for (Map.Entry<String, String> assignment : assignments.entrySet()) {
            String field = assignment.getKey();
            if (factType.getField(field) == null) {
                return new FactConstructionResult.Rejected("type '%s' has no field '%s'".formatted(typeName, field));
            }
            Object value;
            try {
                value = evaluate(assignment.getValue(), classLoader);
            } catch (RuntimeException e) {
                return new FactConstructionResult.Rejected("field '%s': %s".formatted(field, e.getMessage()));
            }
            evaluated.put(field, value);
        }

        Object instance = newInstance(factType);
        for (Map.Entry<String, Object> assignment : evaluated.entrySet()) {
            try {
                factType.set(instance, assignment.getKey(), assignment.getValue());
            } catch (RuntimeException e) {
                return new FactConstructionResult.Rejected("field '%s': %s".formatted(assignment.getKey(), e.getMessage()));
            }
        }
        return new FactConstructionResult.Constructed(instance);
    }

    /**
     * The reverse direction of {@link #construct}: every field of {@code fact}, in declaration
     * order, rendered in the assignment notation a user could paste back into {@code /insert}
     * - {@code TextRenderer} must never itself call a getter or {@link FactType#get}, so this
     * is the only place that reads a fact's fields for display anywhere in the shell.
     *
     * <p>{@code fact}'s declared type is found by its runtime class's simple name - the same
     * name {@link FactType#getSimpleName()} reports for every declared type - so no caller
     * needs to state it separately.
     *
     * <p>{@code construct}/{@code constructFromExpression} can hand back <em>any</em> object a
     * Java expression evaluates to, declared type or not - {@code java.util.List.of(...)} is
     * exactly as constructible as {@code new Person(...)}. A fact with no matching declared
     * type has no fields this class can honestly read, so it reports none, rather than
     * throwing: {@code Shell.execute} promises never to throw for user input, and a fact
     * {@code /insert} just accepted is exactly that.
     */
    public List<FieldValue> fieldsOf(Object fact) {
        return matchingFactType(fact)
                .map(factType -> factType.getFields().stream()
                        .map(field -> new FieldValue(field.getName(), render(factType.get(fact, field.getName()))))
                        .toList())
                .orElseGet(List::of);
    }

    /**
     * The richer read {@code /facts $N} needs: every field of {@code fact}, in declaration
     * order, paired with both its declared type and its rendered value. Shares
     * {@link #fieldsOf}'s reflection boundary and its "no matching declared type reports no
     * fields" fallback - the same class, read two ways for two callers.
     */
    public List<FieldDetail> fieldDetailsOf(Object fact) {
        return matchingFactType(fact)
                .map(factType -> factType.getFields().stream()
                        .map(field -> new FieldDetail(field.getName(), field.getType().getSimpleName(),
                                render(factType.get(fact, field.getName()))))
                        .toList())
                .orElseGet(List::of);
    }

    /**
     * The readable bean properties of an <em>imported</em> type, by name - name paired with
     * its type's simple name, no values, because there is no instance here to read values
     * from. What {@code /types} shows for a type resolved from the session classpath, beside
     * what {@code RuleBaseInspector} already shows for a declared one.
     *
     * <p>Lives here because the whole reflection boundary belongs in this class, and this is
     * the first read of a {@code Class} rather than of an instance. A getter is the definition
     * of a property used throughout this shell - {@code FactCodec}'s own construction path
     * writes through setters - so this reads getters, not fields: a private field with no
     * accessor is not something a rule could match on either. {@code getClass()} is excluded
     * for the obvious reason.
     *
     * <p>Sorted by name. Unlike a {@code declare} block, a compiled class carries no
     * declaration order that reflection can recover - {@code getMethods()}' order is
     * unspecified - so imposing the one deterministic order a listing needs is honest, where
     * pretending to preserve an order would not be (the same reasoning
     * {@code RuleBaseInspector.types()} already applies to {@code getFactTypes()}).
     *
     * <p><b>The classloader is the caller's to choose, and it is not this class's own.</b>
     * {@link #classLoaderSupplier} resolves <em>declared</em> types, through the engine's
     * {@code DefaultInternalTypesClassLoader}. An imported type comes from the <em>session</em>
     * classpath and must be resolved through {@code RuleBase.classLoader()} - two different
     * classloaders that must not be confused. Passing it in keeps the choice with the caller,
     * which is the only place that knows where the type came from; the reflection itself stays
     * here. With no declared type in the session, the declared-type supplier falls back to a
     * classloader that cannot see the session classpath at all, and every imported type would
     * list its fields as empty if resolved that way instead.
     *
     * <p>An unresolvable name reports no fields rather than throwing: nothing re-validates an
     * import after it installs, and {@code /types} must stay readable regardless.
     */
    public List<FieldDetail> propertiesOf(String fullyQualifiedName, ClassLoader classLoader) {
        Class<?> type;
        try {
            type = Class.forName(fullyQualifiedName, false, classLoader);
        } catch (ClassNotFoundException | LinkageError e) {
            return List.of();
        }
        return java.util.Arrays.stream(type.getMethods())
                .filter(method -> method.getParameterCount() == 0)
                .filter(method -> !method.getDeclaringClass().equals(Object.class))
                .map(FactCodec::propertyNameOf)
                .flatMap(Optional::stream)
                .distinct()
                .sorted(java.util.Comparator.comparing(PropertyName::name))
                .map(property -> new FieldDetail(property.name(), property.type(), ""))
                .toList();
    }

    private static Optional<PropertyName> propertyNameOf(java.lang.reflect.Method method) {
        String name = method.getName();
        if (name.startsWith("get") && name.length() > 3) {
            return Optional.of(new PropertyName(decapitalize(name.substring(3)),
                    method.getReturnType().getSimpleName()));
        }
        if (name.startsWith("is") && name.length() > 2
                && (method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class)) {
            return Optional.of(new PropertyName(decapitalize(name.substring(2)),
                    method.getReturnType().getSimpleName()));
        }
        return Optional.empty();
    }

    private static String decapitalize(String name) {
        return name.isEmpty() ? name : Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    /** One bean property of an imported type: its name and its type's simple name. */
    private record PropertyName(String name, String type) {
    }

    /**
     * The {@link FactType} for {@code fact}'s simple name, but only if {@code fact} is
     * actually an instance of that type's <em>current</em> generated class. A {@code declare}
     * redefinition regenerates the class under an unchanged type name; a fact built against
     * the previous generation still carries that old name, and {@code FactType.get} against
     * the new generation's {@code ClassDefinition} throws {@code ClassCastException} for it -
     * a hazard only visible once something reads a fact back some time after it was built,
     * rather than in the same call that just constructed it. Falling through to
     * {@link #fieldsOf}'s existing "no matching declared type" path is the same fallback, not
     * a second one.
     */
    private Optional<FactType> matchingFactType(Object fact) {
        return typeResolver.apply(fact.getClass().getSimpleName())
                .filter(factType -> factType.getFactClass().isInstance(fact));
    }

    /**
     * The same quoting/{@code null} rule {@link #fieldsOf}/{@link #fieldDetailsOf} already
     * apply to a fact's own fields, exposed for a caller that has a bound value of unknown
     * shape and no fact of its own to read fields from - {@code QueryRunner}'s own scalar
     * query-result cells, which are not necessarily a declared type's field at all.
     */
    public static String renderValue(Object value) {
        return render(value);
    }

    /**
     * Whether {@code fact} is an instance of a currently-resolvable declared type - the same
     * check {@link #matchingFactType} makes internally, exposed for a caller ({@code
     * QueryCommand}) that needs to tell a whole-fact binding apart from a scalar without
     * reading its fields itself. {@code fieldsOf(fact).isEmpty()} alone cannot make that
     * distinction: a declared type with zero fields (e.g. a marker type used only for
     * {@code insertLogical}) reports no fields for the same reason a genuine scalar does, yet
     * the two must render differently - {@code Type()}, not the scalar fallback (without this
     * check, {@code /query} on a zero-field type would render the engine's own generated
     * {@code toString()} instead of the shell's assignment notation).
     */
    public boolean isDeclaredType(Object fact) {
        return matchingFactType(fact).isPresent();
    }

    /**
     * Renders any value the way this shell always does: a declared-type fact as its full
     * literal ({@code Type(field=value, ...)}), everything else through {@link #renderValue}.
     * Shared by {@code /query}'s bound cells and {@code /eval}'s result rather than
     * duplicated between the two.
     */
    public String renderAny(Object value) {
        if (value == null) {
            return renderValue(null);
        }
        if (!isDeclaredType(value)) {
            return renderValue(value);
        }
        List<FieldValue> fields = fieldsOf(value);
        String fieldList = fields.stream()
                .map(f -> f.name() + "=" + f.renderedValue())
                .reduce((a, b) -> a + ", " + b)
                .map(joined -> "(" + joined + ")")
                .orElse("()");
        return value.getClass().getSimpleName() + fieldList;
    }

    /**
     * {@code /update}'s no-op comparison. Not {@code Object.equals} uniformly - a declared
     * type's generated class has no meaningful {@code equals} of its own, so two structurally
     * identical instances would otherwise always compare unequal and no update could ever be a
     * no-op. Not {@link #fieldsOf}-based uniformly either - it returns {@code List.of()} for
     * anything outside this class's declared-type reflection boundary, so two
     * <em>different</em> non-declared values (a record, say) would otherwise always compare
     * equal.
     *
     * <p>{@code a} and {@code b} are assumed to share a runtime {@link Class} - the caller's
     * own type-change guard runs first - so {@link #isDeclaredType(Object)} agreeing for both
     * is not re-checked here.
     */
    public boolean fieldsEqual(Object a, Object b) {
        return isDeclaredType(a) ? fieldsOf(a).equals(fieldsOf(b)) : Objects.equals(a, b);
    }

    private static String render(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String s) {
            return "\"" + escape(s) + "\"";
        }
        return String.valueOf(value);
    }

    /**
     * R4 (post-M7 code review): {@code \}/{@code "} alone left every other control character -
     * a {@code \n}, most visibly - printed literally, which broke both this method's own
     * pasteable-into-{@code /insert} promise and {@code /facts}' table layout (a row's own
     * newline breaks out of its columns). Deliberately a second, independent copy of {@code
     * JsonRenderer.writeString}'s identical escaping rather than a shared helper across the
     * {@code memory}/{@code render} package boundary - {@code US-36} made the identical call for
     * the console-capture block, keeping the two components deliberately decoupled (D-6).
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
     * Any Java expression yielding an object - {@code new Person("Ann", 30)},
     * {@code Invoice.builder()....build()}, {@code Coord.of(7, 8)} - evaluated through MVEL
     * with a {@code ParserContext} built from the engine's own classloader, exactly the recipe
     * {@code FactValueContractTest.JavaExpression} pins.
     *
     * <p>An expression evaluating to {@code null} - the bare literal {@code null}, or one that
     * merely computes to it - is rejected rather than handed back as a "constructed" fact:
     * nothing downstream expects a null fact, and inserting one anyway is not merely wrong, it
     * is unrecoverable - {@code FactHandleRegistry} would register a handle Drools itself
     * returns as {@code null} for a null insert, and every later {@code session.getObject} on
     * that handle throws for the rest of the session.
     */
    public FactConstructionResult constructFromExpression(String expression) {
        Object value;
        try {
            value = evaluate(expression, classLoaderSupplier.get());
        } catch (RuntimeException e) {
            return new FactConstructionResult.Rejected("'%s': %s".formatted(expression.strip(), e.getMessage()));
        }
        if (value == null) {
            // Worded without naming an operation (post-M11 review V3). This method is the value
            // slot for /insert *and* /update alike - UpdateCommand calls construct() on this
            // exact path three times - so "nothing to insert" misreported what the author had
            // actually typed whenever /update was the caller. The same reason PatternAddress
            // takes an argumentLabel (US-11b): a shared diagnostic must not name one caller's
            // own verb.
            return new FactConstructionResult.Rejected(
                    "'%s' evaluates to null - there is no fact here to store".formatted(expression.strip()));
        }
        return new FactConstructionResult.Constructed(value);
    }

    /**
     * One MVEL evaluation of a single expression - {@code constructFromExpression}'s own
     * machinery, reused, but without that method's "a {@code null} result is rejected" framing:
     * that framing belongs to <em>fact construction</em> (nothing downstream expects a null
     * fact), not to a query argument, which is a value to match against and for which
     * {@code null} is exactly as valid as any other value. A thrown {@code RuntimeException}
     * (a syntax error, an unresolved name) is propagated to the caller - {@code
     * QueryRunner.runNamed} is what turns that into a located rejection, not this class: this
     * class evaluates, it does not report.
     */
    public Object evaluateExpression(String expression) {
        return evaluate(expression, classLoaderSupplier.get());
    }

    private static Object newInstance(FactType factType) {
        try {
            return factType.newInstance();
        } catch (InstantiationException | IllegalAccessException e) {
            // A declared type always has a no-arg constructor (GeneratedDeclaredType's own
            // characterization test) - reaching here means that guarantee broke. A project
            // bug, not user input, so it is not translated into a FactConstructionResult.
            throw new IllegalStateException("declared type '%s' has no no-arg constructor".formatted(factType.getName()), e);
        }
    }

    private static Object evaluate(String expression, ClassLoader classLoader) {
        ParserConfiguration configuration = new ParserConfiguration();
        configuration.setClassLoader(classLoader);
        configuration.addPackageImport(DECLARED_TYPE_PACKAGE);
        ParserContext context = new ParserContext(configuration);
        return MVEL.executeExpression(MVEL.compileExpression(expression, context), new LinkedHashMap<>());
    }

    // -------------------------------------------------------------------- assignment-list shape

    private record ParsedAssignmentList(String typeName, Map<String, String> fields) {}

    /**
     * Recognises {@code Type(field = value, …)}: {@link #BARE_CALL_SHAPE} for the outer
     * shape, then every top-level comma-separated segment must itself be
     * {@code identifier = expression} (a bare {@code =}, never {@code ==}/{@code !=}/
     * {@code <=}/{@code >=}). Any segment that fails either check means this is not an
     * assignment list at all - not a partial one - so {@link #construct} falls through to the
     * bare-call check next.
     */
    private static Optional<ParsedAssignmentList> parseAssignmentList(String value) {
        Matcher shape = BARE_CALL_SHAPE.matcher(value.strip());
        if (!shape.matches()) {
            return Optional.empty();
        }
        String typeName = shape.group(1);
        String body = shape.group(2);

        Map<String, String> fields = new LinkedHashMap<>();
        for (String segment : splitTopLevel(body, ',')) {
            int eq = bareEqualsIndex(segment);
            if (eq < 0) {
                return Optional.empty();
            }
            String field = segment.substring(0, eq).strip();
            if (!FIELD_NAME.matcher(field).matches()) {
                return Optional.empty();
            }
            fields.put(field, segment.substring(eq + 1).strip());
        }
        return Optional.of(new ParsedAssignmentList(typeName, fields));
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
        int depth = 0;
        boolean inString = false;
        char quote = 0;
        int start = 0;
        int i = 0;
        while (i < content.length()) {
            char c = content.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i += 2;
                    continue;
                }
                if (c == quote) {
                    inString = false;
                }
                i++;
                continue;
            }
            if (c == '"' || c == '\'') {
                inString = true;
                quote = c;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == separator && depth == 0) {
                parts.add(content.substring(start, i));
                start = i + 1;
            }
            i++;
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
     * <p>The same quote-aware, nesting-aware character scan {@link #splitTopLevel} already
     * uses, stopping at the <em>first</em> boundary rather than splitting on every occurrence
     * of a separator - a different question, not a second, independently-maintained scanner.
     */
    public static int leadingCallShapeEnd(String text) {
        int depth = 0;
        boolean sawOpenParen = false;
        boolean inString = false;
        char quote = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i += 2;
                    continue;
                }
                if (c == quote) {
                    inString = false;
                }
                i++;
                continue;
            }
            if (c == '"' || c == '\'') {
                inString = true;
                quote = c;
            } else if (c == '(') {
                depth++;
                sawOpenParen = true;
            } else if (c == ')') {
                depth--;
                if (sawOpenParen && depth == 0) {
                    return i + 1;
                }
            }
            i++;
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
     * {@link #BARE_CALL_SHAPE} already recognises inside {@link #construct} and
     * {@link #parseAssignmentList}, extracted so a caller outside this class ({@code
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
     * assignment or the body has no segments at all (in which case {@link #construct} is
     * looking at a genuine missing-{@code new} typo, not this defect).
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
        boolean inString = false;
        char quote = 0;
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == quote) {
                    inString = false;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                inString = true;
                quote = c;
                continue;
            }
            if (c == '=' && i > 0) {
                char prev = segment.charAt(i - 1);
                if (prev == '=' || prev == '!' || prev == '<' || prev == '>') {
                    return i - 1;
                }
            }
        }
        return -1;
    }

    /** The index of a bare {@code =} in {@code segment} - never part of {@code ==}/{@code !=}/{@code <=}/{@code >=}. */
    private static int bareEqualsIndex(String segment) {
        boolean inString = false;
        char quote = 0;
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == quote) {
                    inString = false;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                inString = true;
                quote = c;
                continue;
            }
            if (c == '=') {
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
