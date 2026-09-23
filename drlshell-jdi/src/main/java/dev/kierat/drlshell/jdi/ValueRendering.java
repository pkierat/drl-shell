package dev.kierat.drlshell.jdi;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;

/**
 * The same quoting/{@code null} rule {@code drlshell-engine}'s own {@code ValueText.renderValue}
 * uses, reproduced here rather than shared across the module boundary this project keeps
 * decoupled on purpose ({@code drlshell-jdi} depends on nothing from {@code
 * drlshell-engine}). Every primitive and {@code String} renders structurally - {@link
 * PrimitiveValue}'s and {@link StringReference}'s own values are already local once fetched, no
 * invocation needed - and only a genuine object value needs anything more.
 *
 * <p>There are two renderings of that "anything more", one per read path, and they do not agree:
 * {@link #render} has a parked thread and asks the object itself ({@code toString()}), while
 * {@link #frozenRenderer} has a frozen target and cannot invoke anything, so it reads the
 * object's own fields instead. The second is deliberately spelled so it can never be mistaken for
 * the first.
 */
final class ValueRendering {

    /**
     * How many levels below a fact's own field a frozen render expands before naming a type
     * instead of walking into it. A fact's own field value is depth 1, so 2 means "the field,
     * and one level inside it". Chosen against what makes a domain fact readable rather than
     * against a measurement: one level is usually the identifier or value object the field is
     * named after, two reaches what that is made of, and past that a listing reads as a heap
     * dump. It also bounds the walk - a frozen target is fully suspended, so every level costs
     * one JDI round trip per object with the whole VM stopped.
     */
    static final int MAX_DEPTH = 2;

    /**
     * A second bound, and the one that actually protects {@code d-bounds}' budget: depth alone
     * bounds how *deep* a walk goes, never how *wide*. An object with forty object-valued fields
     * whose values each have forty more is two levels deep and sixteen hundred round trips, with
     * the target suspended for all of them.
     *
     * <p>Spent per <em>fact</em>, not per field - one {@link Walk} is shared across every field of
     * one fact, which is what makes this a bound on the suspension at all. A fact wide enough to
     * exhaust it renders its later fields by type alone, in field order, deterministically.
     */
    static final int MAX_EXPANSIONS = 48;

    /** Past this many elements an array is rendered elided rather than in full. */
    static final int MAX_ARRAY_ELEMENTS = 16;

    private static final Set<String> BOXED_PRIMITIVES = Set.of("java.lang.Boolean", "java.lang.Byte",
            "java.lang.Character", "java.lang.Double", "java.lang.Float", "java.lang.Integer",
            "java.lang.Long", "java.lang.Short");

    private ValueRendering() {
    }

    static String render(Value value, ThreadReference thread) {
        return render(value, thread, 1);
    }

    private static String render(Value value, ThreadReference thread, int depth) {
        if (value == null) {
            return "null";
        }
        if (value instanceof StringReference stringReference) {
            return quote(stringReference.value());
        }
        if (value instanceof PrimitiveValue primitiveValue) {
            return primitiveValue.toString();
        }
        // Before the ObjectReference branch, which an array would otherwise fall into: an
        // ArrayReference *is* an ObjectReference, but an array type declares no toString() for
        // JdiInvoke to find, so asking for one threw IllegalStateException - past every guard
        // Shell.execute has, reaching the author as "report a shell bug" for an ordinary domain
        // fact carrying a byte[]. The frozen path had this branch from the start; this one did
        // not, so the same fact rendered on an idle service and crashed on a working one.
        if (value instanceof ArrayReference arrayReference) {
            return renderArray(arrayReference, thread, depth);
        }
        if (value instanceof ObjectReference objectReference) {
            Value toString = JdiInvoke.invokeNoArg(objectReference, thread, "toString");
            return toString instanceof StringReference stringReference ? stringReference.value()
                    : String.valueOf(toString);
        }
        return String.valueOf(value);
    }

    /**
     * {@link #structuralArray}'s parked counterpart: the same bracketing and the same
     * {@link #MAX_ARRAY_ELEMENTS} elision, with each <em>element</em> rendered the parked way -
     * by asking it - rather than structurally. The two paths still disagree about an element that
     * is an object, which is the point: these are different answers and must stay
     * distinguishable.
     *
     * <p>{@link #MAX_DEPTH} is reused here as a recursion guard rather than as the expansion
     * policy it is on the frozen side: nothing else in this path recurses, but an
     * {@code Object[]} can legitimately contain itself, and without a bound that is a stack
     * overflow rather than a rendering.
     */
    private static String renderArray(ArrayReference array, ThreadReference thread, int depth) {
        int length = array.length();
        if (length == 0) {
            return "[]";
        }
        if (depth > MAX_DEPTH) {
            return "[...]";
        }
        int shown = Math.min(length, MAX_ARRAY_ELEMENTS);
        List<Value> elements = array.getValues(0, shown);
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(render(elements.get(i), thread, depth + 1));
        }
        if (shown < length) {
            sb.append(", ... ").append(length - shown).append(" more");
        }
        return sb.append(']').toString();
    }

    /**
     * The frozen read's own counterpart to {@link #render} - callable with no thread because
     * nothing here invokes anything.
     *
     * <p><b>Amended 2026-09-14, after a real service measured what an earlier design had only
     * named.</b> This rendering used to answer {@code null}/{@code String}/primitive and
     * <em>refuse</em> a field
     * whose value was a genuine object, on the argument that only {@code toString()} could answer
     * it and invoking is exactly what a frozen target cannot do. Against a real domain model that
     * is not a reduced answer but no answer at all: the refusal threw out of the whole listing, so
     * a single value-object field made {@code /facts} unusable - and threw as an {@code
     * IllegalStateException} nothing mapped, so the author was told their shell had a bug rather
     * than that this transport had a limit. The premise was also simply wrong. {@code toString()}
     * is not the only thing that can answer an object: <em>its own fields</em> can, and reading a
     * field is the one thing a frozen target does well. So an object renders as its type and its
     * fields, bounded by {@link #MAX_DEPTH} and {@link #MAX_EXPANSIONS}, with a boxed primitive
     * and an enum constant rendered as the value they stand for rather than as their internals.
     *
     * <p><b>This is not the parked path's answer, and the syntax says so.</b> {@code Type{f=v}} is
     * deliberately not anything {@code toString()} would produce, because it is not what {@code
     * toString()} would produce - a domain object with a hand-written {@code toString()} renders
     * one way parked and another frozen, and an author copying a value out of a listing must be
     * able to see which they are looking at. {@code Type{...}} is the same statement about a
     * value past a bound, and {@code <cycle>} about one already on the path being rendered.
     *
     * @param root the object whose fields are about to be rendered, so a field pointing back at
     *     it is named as a cycle rather than expanded into a second copy of the fact; {@code null}
     *     where there is no such object
     * @return a renderer for every field of that one object, sharing one budget and one path
     */
    static Function<Value, String> frozenRenderer(ObjectReference root) {
        Walk walk = new Walk();
        if (root != null) {
            walk.onPath.add(root.uniqueID());
        }
        return value -> structural(value, 1, walk);
    }

    private static String structural(Value value, int depth, Walk walk) {
        if (value == null) {
            return "null";
        }
        if (value instanceof StringReference stringReference) {
            return quote(stringReference.value());
        }
        if (value instanceof PrimitiveValue primitiveValue) {
            return primitiveValue.toString();
        }
        if (value instanceof ArrayReference arrayReference) {
            return structuralArray(arrayReference, depth, walk);
        }
        if (value instanceof ObjectReference objectReference) {
            return structuralObject(objectReference, depth, walk);
        }
        return String.valueOf(value);
    }

    private static String structuralObject(ObjectReference object, int depth, Walk walk) {
        ReferenceType type = object.referenceType();

        // A wrapper and an enum constant are rendered as the value they stand for, not as the
        // fields they happen to be made of: `42`, not `Integer{value=42}`; `MONDAY`, not
        // `DayOfWeek{name="MONDAY" ordinal=0}`. Both are read structurally like everything else
        // here - neither needs toString() - and both are how the parked path already renders
        // them, so these two shapes agree across the two paths where nothing else does.
        Value unboxed = unboxed(object, type);
        if (unboxed != null) {
            return structural(unboxed, depth, walk);
        }
        String enumConstant = enumConstantName(object, type);
        if (enumConstant != null) {
            return enumConstant;
        }

        String name = simpleName(type.name());
        if (walk.onPath.contains(object.uniqueID())) {
            return "<cycle>";
        }
        if (depth > MAX_DEPTH || walk.expansionsLeft <= 0) {
            return name + "{...}";
        }

        walk.expansionsLeft--;
        walk.onPath.add(object.uniqueID());
        try {
            List<Field> fields = WorkingMemoryReader.instanceFields(type);
            if (fields.isEmpty()) {
                return name + "{}";
            }
            StringBuilder sb = new StringBuilder(name).append('{');
            // One round trip for all of this object's fields, never one per field - the same
            // d-batch discipline WorkingMemoryReader.readAllFields already follows a level up.
            Map<Field, Value> values = object.getValues(fields);
            for (int i = 0; i < fields.size(); i++) {
                Field field = fields.get(i);
                if (i > 0) {
                    sb.append(' ');
                }
                sb.append(field.name()).append('=').append(structural(values.get(field), depth + 1, walk));
            }
            return sb.append('}').toString();
        } finally {
            walk.onPath.remove(object.uniqueID());
        }
    }

    private static String structuralArray(ArrayReference array, int depth, Walk walk) {
        int length = array.length();
        if (length == 0) {
            return "[]";
        }
        int shown = Math.min(length, MAX_ARRAY_ELEMENTS);
        List<Value> elements = array.getValues(0, shown);
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(structural(elements.get(i), depth + 1, walk));
        }
        if (shown < length) {
            sb.append(", ... ").append(length - shown).append(" more");
        }
        return sb.append(']').toString();
    }

    /** The wrapper's own {@code value} field - a JDK name, never a {@link DroolsInternals} one. */
    private static Value unboxed(ObjectReference object, ReferenceType type) {
        if (!BOXED_PRIMITIVES.contains(type.name())) {
            return null;
        }
        Field value = type.fieldByName("value");
        return value == null ? null : object.getValue(value);
    }

    /**
     * {@code java.lang.Enum}'s own {@code name} field, reached by walking the superclass chain
     * rather than by testing the declared type - an enum constant with a body is an instance of
     * an anonymous subclass of the enum, so the declared type is never the whole answer.
     */
    private static String enumConstantName(ObjectReference object, ReferenceType type) {
        if (!(type instanceof ClassType classType)) {
            return null;
        }
        boolean isEnum = false;
        for (ClassType superclass = classType.superclass(); superclass != null;
                superclass = superclass.superclass()) {
            if ("java.lang.Enum".equals(superclass.name())) {
                isEnum = true;
                break;
            }
        }
        if (!isEnum) {
            return null;
        }
        Field name = type.fieldByName("name");
        if (name == null) {
            return null;
        }
        Value value = object.getValue(name);
        return value instanceof StringReference stringReference ? stringReference.value() : null;
    }

    /**
     * Every field an instance actually carries, including the ones it inherits - {@code
     * ReferenceType.fields()} answers only what a type declares itself, which renders a value
     * object extending a base class as {@code Type{}}. Static fields are skipped because they
     * belong to the class rather than to the value being rendered, and synthetic ones (an inner
     * class's {@code this$0}, most often) because they are the compiler's, not the author's.
     */

    private static String simpleName(String binaryName) {
        int lastDot = binaryName.lastIndexOf('.');
        return lastDot < 0 ? binaryName : binaryName.substring(lastDot + 1);
    }

    /** One walk's own bookkeeping: what is on the path right now, and how much budget is left. */
    private static final class Walk {
        private final Set<Long> onPath = new HashSet<>();
        private int expansionsLeft = MAX_EXPANSIONS;
    }

    private static String quote(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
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
        return sb.append('"').toString();
    }
}
