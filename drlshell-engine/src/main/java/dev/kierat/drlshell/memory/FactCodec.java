package dev.kierat.drlshell.memory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.kie.api.definition.type.FactType;
import org.mvel2.MVEL;
import org.mvel2.ParserConfiguration;
import org.mvel2.ParserContext;

import dev.kierat.drlshell.engine.ResourceNamer;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.SessionClassLoader;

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
 * <p>Both notations see the session's own imports, besides the generated {@code shell} package:
 * a value names an imported class by its simple name exactly as a rule does. An assignment list
 * whose type is not declared is built from an imported class instead, through its public no-arg
 * constructor and one setter per field. A declared type of the same simple name wins.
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

    private static final Pattern FIELD_NAME = Pattern.compile("^[A-Za-z_]\\w*$");

    // Every declared type is generated into this one DRL package, never configurable. MVEL does
    // not resolve a simple name through the classloader alone - it reports "could not resolve
    // class: Person" with the classloader correctly wired but no import - so a package import is
    // what makes every declared type's simple name resolvable, without enumerating them one by
    // one. Read from the one place that owns the literal rather than copied.
    private static final String DECLARED_TYPE_PACKAGE = ResourceNamer.PACKAGE;

    private final Function<String, Optional<FactType>> typeResolver;
    private final Supplier<ClassLoader> classLoaderSupplier;
    private final Supplier<List<String>> importSupplier;

    /** A codec that sees no import but the generated {@code shell} package. */
    public FactCodec(Function<String, Optional<FactType>> typeResolver, Supplier<ClassLoader> classLoaderSupplier) {
        this(typeResolver, classLoaderSupplier, List::of);
    }

    /**
     * @param typeResolver looks a declared type up by simple name
     * @param classLoaderSupplier the engine's own classloader - supplied lazily and re-fetched
     *         on every use, never cached, so a redeclaration's new generation is reachable
     *         immediately
     * @param importSupplier the fully-qualified names of the session's active non-static imports,
     *         {@code com.acme.Order} or {@code com.acme.*} - re-read on every use, like the
     *         classloader, so an import is in scope from the next value on
     */
    public FactCodec(Function<String, Optional<FactType>> typeResolver, Supplier<ClassLoader> classLoaderSupplier,
            Supplier<List<String>> importSupplier) {
        this.typeResolver = typeResolver;
        this.classLoaderSupplier = classLoaderSupplier;
        this.importSupplier = importSupplier;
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
        Optional<String> bareBody = ValueText.callShapeBody(value);
        if (bareBody.isPresent()) {
            Optional<ValueText.OperatorMismatch> comparison = ValueText.firstRelationalSegment(bareBody.get());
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
    private static String comparisonInValueSlotMessage(ValueText.OperatorMismatch mismatch) {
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
            return constructImported(typeName, assignments);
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
     * {@code Type(field = value, …)} for a class that is not declared but imported: built through
     * its public no-arg constructor, then one public single-argument {@code setX} per field. Every
     * field is resolved and every value evaluated before the instance exists, as for a declared
     * type, so a rejection leaves nothing half-built.
     */
    private FactConstructionResult constructImported(String typeName, Map<String, String> assignments) {
        if (importSupplier.get().isEmpty()) {
            return new FactConstructionResult.Rejected("unknown type '" + typeName + "'");
        }
        ClassLoader classLoader = classLoaderSupplier.get();
        Set<Class<?>> candidates;
        try {
            candidates = importedClassesNamed(typeName, classLoader);
        } catch (LinkageError e) {
            return new FactConstructionResult.Rejected(RuleBase.linkageFailureMessage(e));
        }
        if (candidates.isEmpty()) {
            return new FactConstructionResult.Rejected("unknown type '" + typeName + "'");
        }
        if (candidates.size() > 1) {
            return new FactConstructionResult.Rejected("'%s' is ambiguous: %s".formatted(typeName,
                    candidates.stream().map(Class::getName).sorted().collect(java.util.stream.Collectors.joining(", "))));
        }
        Class<?> type = candidates.iterator().next();

        Map<Method, Object> evaluated = new LinkedHashMap<>();
        for (Map.Entry<String, String> assignment : assignments.entrySet()) {
            String field = assignment.getKey();
            List<Method> setters = settersOf(type, field);
            if (setters.isEmpty()) {
                return new FactConstructionResult.Rejected("type '%s' has no field '%s' with a setter".formatted(typeName, field));
            }
            Object value;
            try {
                value = evaluate(assignment.getValue(), classLoader);
            } catch (RuntimeException e) {
                return new FactConstructionResult.Rejected("field '%s': %s".formatted(field, e.getMessage()));
            }
            evaluated.put(setterFor(setters, value), value);
        }

        Object instance;
        try {
            instance = type.getConstructor().newInstance();
        } catch (NoSuchMethodException e) {
            return new FactConstructionResult.Rejected(
                    "type '%s' has no public no-argument constructor - use new %s(...)".formatted(typeName, typeName));
        } catch (InvocationTargetException e) {
            return new FactConstructionResult.Rejected("'%s': %s".formatted(typeName, messageOf(e.getCause())));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return new FactConstructionResult.Rejected("'%s': %s".formatted(typeName, messageOf(e)));
        }
        for (Map.Entry<Method, Object> assignment : evaluated.entrySet()) {
            String field = decapitalize(assignment.getKey().getName().substring(3));
            try {
                assignment.getKey().invoke(instance, assignment.getValue());
            } catch (InvocationTargetException e) {
                return new FactConstructionResult.Rejected("field '%s': %s".formatted(field, messageOf(e.getCause())));
            } catch (ReflectiveOperationException | RuntimeException e) {
                return new FactConstructionResult.Rejected("field '%s': %s".formatted(field, messageOf(e)));
            }
        }
        return new FactConstructionResult.Constructed(instance);
    }

    /**
     * Every class an active import makes {@code simpleName} mean: a single-type import naming it,
     * and each wildcard package that holds a class of that name. More than one is ambiguous, as
     * it is to the Java compiler.
     */
    private Set<Class<?>> importedClassesNamed(String simpleName, ClassLoader classLoader) {
        Set<Class<?>> found = new java.util.LinkedHashSet<>();
        for (String imported : importSupplier.get()) {
            String candidate;
            if (imported.endsWith(".*")) {
                candidate = imported.substring(0, imported.length() - 1) + simpleName;
            } else if (imported.endsWith("." + simpleName)) {
                candidate = imported;
            } else {
                continue;
            }
            loadQuietly(candidate, classLoader).ifPresent(found::add);
        }
        return found;
    }

    private static Optional<Class<?>> loadQuietly(String name, ClassLoader classLoader) {
        try {
            return Optional.of(Class.forName(name, false, classLoader));
        } catch (ClassNotFoundException e) {
            return Optional.empty();
        }
    }

    private static List<Method> settersOf(Class<?> type, String field) {
        String name = "set" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
        return java.util.Arrays.stream(type.getMethods())
                .filter(method -> method.getName().equals(name))
                .filter(method -> method.getParameterCount() == 1)
                .filter(method -> !Modifier.isStatic(method.getModifiers()))
                .toList();
    }

    /** The overload whose parameter accepts {@code value}, or the only one there is. */
    private static Method setterFor(List<Method> setters, Object value) {
        return setters.stream()
                .filter(setter -> value == null
                        ? !setter.getParameterTypes()[0].isPrimitive()
                        : boxed(setter.getParameterTypes()[0]).isInstance(value))
                .findFirst()
                .orElse(setters.getFirst());
    }

    private static Class<?> boxed(Class<?> type) {
        return type.isPrimitive() ? java.lang.invoke.MethodType.methodType(type).wrap().returnType() : type;
    }

    private static String messageOf(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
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
                        .map(field -> new FieldValue(field.getName(), ValueText.renderValue(factType.get(fact, field.getName()))))
                        .toList())
                .orElseGet(() -> beanPropertiesOf(fact).stream()
                        .map(property -> new FieldValue(property.name(), property.renderedValue()))
                        .toList());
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
                                ValueText.renderValue(factType.get(fact, field.getName()))))
                        .toList())
                .orElseGet(() -> beanPropertiesOf(fact));
    }

    /**
     * Every field of a declared-type {@code fact}, in declaration order and inherited fields
     * first, holding the value itself rather than its rendering - what a fact is rebuilt from
     * after its type is redefined. Empty for anything that is not an instance of a declared type
     * as it is defined now, so it must be read before a redefinition, never after: the {@code
     * FactType} answers for the new class once the replace has run.
     */
    public Optional<Map<String, Object>> valuesOf(Object fact) {
        return matchingFactType(fact).map(factType -> {
            Map<String, Object> values = new LinkedHashMap<>();
            factType.getFields().forEach(field -> values.put(field.getName(), factType.get(fact, field.getName())));
            return values;
        });
    }

    /**
     * The declared type {@code simpleName} as it is defined now: its generated class and every
     * field with its type, inherited fields first - one side of what {@link TypeFit} compares.
     */
    public Optional<TypeFit.Definition> definitionOf(String simpleName) {
        return typeResolver.apply(simpleName).map(factType -> new TypeFit.Definition(simpleName,
                factType.getFactClass(),
                factType.getFields().stream()
                        .map(field -> new TypeFit.Field(field.getName(), field.getType()))
                        .toList()));
    }

    /**
     * A new, empty instance of the declared type {@code simpleName} as it is defined now, or empty
     * when no such type is declared. With {@link #assign}, what a fact is rebuilt through after
     * its type is redefined.
     */
    public Optional<Object> newInstanceOf(String simpleName) {
        return typeResolver.apply(simpleName).map(factType -> {
            try {
                return factType.newInstance();
            } catch (ReflectiveOperationException e) {
                // A declared type always has a public no-arg constructor (see the class comment).
                throw new IllegalStateException("cannot instantiate declared type " + simpleName, e);
            }
        });
    }

    /**
     * Sets {@code field} of {@code fact}, an instance of the declared type {@code simpleName}, to
     * {@code value} as it is. {@code FactType.set} converts any number to the field's type,
     * narrowing included, so a caller that must not lose a value decides first ({@link TypeFit}).
     */
    public void assign(String simpleName, Object fact, String field, Object value) {
        typeResolver.apply(simpleName)
                .orElseThrow(() -> new IllegalStateException("no declared type " + simpleName))
                .set(fact, field, value);
    }

    /**
     * The readable properties of a fact whose class came from the session classpath - a project
     * class - read through its getters and sorted by name, as {@link #propertiesOf} lists them
     * for {@code /types}. This is what prints {@code Order(total=900)} rather than {@code Order()}.
     *
     * <p>Empty for anything else, which keeps its own rendering. A record's {@code toString}
     * already reads well and a record has no getters; a JDK class's getters are not its state, so
     * an {@code ArrayList} would print as {@code ArrayList(empty=false)}. A getter that throws
     * reads as the exception's class name, since rendering must never fail.
     */
    private static List<FieldDetail> beanPropertiesOf(Object fact) {
        Class<?> type = fact.getClass();
        if (!isProjectClass(type)) {
            return List.of();
        }
        return java.util.Arrays.stream(type.getMethods())
                .filter(method -> method.getParameterCount() == 0)
                .filter(method -> !Modifier.isStatic(method.getModifiers()))
                .filter(method -> !method.getDeclaringClass().equals(Object.class))
                .flatMap(method -> propertyNameOf(method).map(name -> Map.entry(name, method)).stream())
                .collect(java.util.stream.Collectors.toMap(entry -> entry.getKey().name(), entry -> entry,
                        (first, second) -> first, java.util.TreeMap::new))
                .values().stream()
                .map(entry -> new FieldDetail(entry.getKey().name(), entry.getKey().type(),
                        readProperty(entry.getValue(), fact)))
                .toList();
    }

    private static boolean isProjectClass(Class<?> type) {
        return type.getClassLoader() instanceof SessionClassLoader && !type.isRecord() && !type.isEnum();
    }

    private static String readProperty(Method getter, Object fact) {
        try {
            return ValueText.renderValue(getter.invoke(fact));
        } catch (InvocationTargetException e) {
            return "<" + e.getCause().getClass().getSimpleName() + ">";
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "<" + e.getClass().getSimpleName() + ">";
        }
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
        PropertyName propertyName = null;
        if (name.startsWith("get") && name.length() > 3) {
            propertyName = new PropertyName(decapitalize(name.substring(3)), method.getReturnType().getSimpleName());
        } else if (name.startsWith("is") && name.length() > 2 && (method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class)) {
            propertyName = new PropertyName(decapitalize(name.substring(2)), method.getReturnType().getSimpleName());
        }
        return Optional.ofNullable(propertyName);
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
     * literal ({@code Type(field=value, ...)}), everything else through {@link
     * ValueText#renderValue}. Shared by {@code /query}'s bound cells and {@code /eval}'s result
     * rather than duplicated between the two.
     */
    public String renderAny(Object value) {
        if (value == null) {
            return ValueText.renderValue(null);
        }
        if (!isDeclaredType(value) && !isProjectClass(value.getClass())) {
            return ValueText.renderValue(value);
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
     * <p>A project class is compared the declared-type way, by the properties it prints, so an
     * update that changes nothing it shows is a no-op whether or not the class defines
     * {@code equals}.
     *
     * <p>{@code a} and {@code b} are assumed to share a runtime {@link Class} - the caller's
     * own type-change guard runs first - so {@link #isDeclaredType(Object)} agreeing for both
     * is not re-checked here.
     */
    public boolean fieldsEqual(Object a, Object b) {
        return isDeclaredType(a) || isProjectClass(a.getClass())
                ? fieldsOf(a).equals(fieldsOf(b))
                : Objects.equals(a, b);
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
            // Worded without naming an operation. This method is the value slot for /insert and
            // /update alike, so "nothing to insert" misreported what the author had typed
            // whenever /update was the caller. A shared diagnostic must not name one caller's
            // own verb - the same reason pattern resolution takes a label for its argument.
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

    private Object evaluate(String expression, ClassLoader classLoader) {
        ParserConfiguration configuration = new ParserConfiguration();
        configuration.setClassLoader(classLoader);
        configuration.addPackageImport(DECLARED_TYPE_PACKAGE);
        // The session's own imports, as a rule sees them. MVEL takes a wildcard as a package and
        // a single-type import as the class itself. A class that will not load is left out: the
        // import compiled when it was submitted, so this is a class changed on disk since, and
        // the expression then fails on the name as it would with no import at all.
        for (String imported : importSupplier.get()) {
            if (imported.endsWith(".*")) {
                configuration.addPackageImport(imported.substring(0, imported.length() - 2));
            } else {
                try {
                    Class<?> type = Class.forName(imported, false, classLoader);
                    configuration.addImport(type.getSimpleName(), type);
                } catch (ClassNotFoundException | LinkageError e) {
                    // left out, as above
                }
            }
        }
        ParserContext context = new ParserContext(configuration);
        return MVEL.executeExpression(MVEL.compileExpression(expression, context), new LinkedHashMap<>());
    }

    // -------------------------------------------------------------------- assignment-list shape

    private record ParsedAssignmentList(String typeName, Map<String, String> fields) {}

    /**
     * Recognizes {@code Type(field = value, …)}: {@link ValueText#BARE_CALL_SHAPE} for the
     * outer shape, then every top-level comma-separated segment must itself be
     * {@code identifier = expression} (a bare {@code =}, never {@code ==}/{@code !=}/
     * {@code <=}/{@code >=}). Any segment that fails either check means this is not an
     * assignment list at all - not a partial one - so {@link #construct} falls through to the
     * bare-call check next.
     */
    private static Optional<ParsedAssignmentList> parseAssignmentList(String value) {
        Matcher shape = ValueText.BARE_CALL_SHAPE.matcher(value.strip());
        if (!shape.matches()) {
            return Optional.empty();
        }
        String typeName = shape.group(1);
        String body = shape.group(2);

        Map<String, String> fields = new LinkedHashMap<>();
        for (String segment : ValueText.splitTopLevel(body, ',')) {
            int eq = ValueText.bareEqualsIndex(segment);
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
}
