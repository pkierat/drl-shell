package dev.kierat.drlshell.memory;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Whether each declared type's facts can be rebuilt under a redefinition with no value invented or
 * lost, judged from the definitions before and after it and never from the facts themselves: a
 * judgment per fact would keep some of one type's facts and retract the rest.
 *
 * <p>Fields are matched by name, in any order; a definition's field list is expected to include
 * inherited fields, as {@code FactType.getFields()} does, so a change of supertype is judged by
 * the fields it moves and nothing else. A field's new type fits when it is the same type, a
 * primitive wide enough to hold every value of the old one exactly, the old primitive's own box,
 * or a supertype of the old type. A gained field never fits, whatever its type: it would arrive
 * as a value the author never wrote. Unboxing does not fit for the same reason, since a
 * {@code null} would become a zero, and neither do {@code int} to {@code float} and {@code long}
 * to {@code float} or {@code double}, which Java calls widening but which round a large value.
 *
 * <p>A field holding a declared type fits only if that type fits too, since its value is rebuilt
 * as the new class. Declared types are recognised by their generated class within one side of the
 * redefinition, and matched across it by name alone: a regenerated class is a different
 * {@code Class} however little changed, so comparing classes across the two sides would decide
 * nothing. Types that refer to each other are judged together, as the greatest fixed point: a
 * cycle fits unless some type in it fails on its own fields, and then every type in it fails.
 *
 * <p>{@code FactType.set} converts any number into any numeric field, narrowing included, and a
 * {@code null} into a primitive's zero, so it can never be the check: this is.
 */
public final class TypeFit {

    /** One field of a declared type, inherited or its own. */
    public record Field(String name, Class<?> type) {
    }

    /** A declared type as one side of a redefinition sees it. */
    public record Definition(String name, Class<?> factClass, List<Field> fields) {
    }

    /**
     * What a captured object of type {@code holder} was seen holding in {@code field}: a value of
     * the declared type {@code heldType}, directly or, when {@code inContainer}, inside a
     * collection, a map or an array.
     */
    public record Held(String holder, String field, String heldType, boolean inContainer) {
    }

    /** Whether one type's facts fit its new definition. */
    public sealed interface Verdict {

        /** Every fact of the type can be rebuilt under its new definition. */
        record Fits() implements Verdict {
        }

        /** No fact of the type can be, and why, naming the first field that decided it. */
        record DoesNotFit(String reason) implements Verdict {
        }
    }

    private record Edge(String field, String heldType) {
    }

    private static final Map<Class<?>, Set<Class<?>>> LOSSLESS_WIDENINGS = Map.of(
            byte.class, Set.of(short.class, int.class, long.class, float.class, double.class),
            short.class, Set.of(int.class, long.class, float.class, double.class),
            char.class, Set.of(int.class, long.class, float.class, double.class),
            int.class, Set.of(long.class, double.class),
            float.class, Set.of(double.class));

    private static final Map<Class<?>, Class<?>> BOXES = Map.of(
            boolean.class, Boolean.class,
            byte.class, Byte.class,
            short.class, Short.class,
            char.class, Character.class,
            int.class, Integer.class,
            long.class, Long.class,
            float.class, Float.class,
            double.class, Double.class);

    private TypeFit() {
    }

    /**
     * A verdict for every type declared {@code before} the redefinition, in that order. A type
     * declared only {@code after} it has no facts to keep and is not judged; a type declared only
     * before it does not fit.
     */
    public static Map<String, Verdict> of(Collection<Definition> before, Collection<Definition> after) {
        return of(before, after, List.of());
    }

    /**
     * As {@link #of(Collection, Collection)}, with what the facts were {@code observed} holding:
     * a declared value in a field the definition does not type as declared (an {@code Object}
     * field, say) depends on that value's type as a declared field would, and one inside a
     * collection, a map or an array costs its holder whatever its type's verdict, since a rebuild
     * does not reach into a container.
     */
    public static Map<String, Verdict> of(Collection<Definition> before, Collection<Definition> after,
            Collection<Held> observed) {
        Map<Class<?>, String> namesBefore = namesByClass(before);
        Map<Class<?>, String> namesAfter = namesByClass(after);
        Map<String, Definition> afterByName = after.stream()
                .collect(Collectors.toMap(Definition::name, Function.identity()));

        Map<String, Verdict> verdicts = new LinkedHashMap<>();
        // For each type: the declared types its fields hold, by definition or as seen.
        Map<String, Set<Edge>> holds = new HashMap<>();
        for (Definition old : before) {
            Definition next = afterByName.get(old.name());
            if (next == null) {
                verdicts.put(old.name(), new Verdict.DoesNotFit("type no longer declared"));
                continue;
            }
            Set<Edge> held = new LinkedHashSet<>();
            Verdict own = ownFields(old, next, namesBefore, namesAfter, afterByName, held);
            verdicts.put(old.name(), own);
            holds.put(old.name(), held);
        }

        // A value inside a container is never rebuilt, so it costs its holder outright; one in a
        // field, whatever the field's type, is one more dependency for the fixed point below.
        for (Held seen : observed) {
            if (seen.inContainer()) {
                if (verdicts.get(seen.holder()) instanceof Verdict.Fits) {
                    verdicts.put(seen.holder(), new Verdict.DoesNotFit("field '" + seen.field() + "' holds "
                            + seen.heldType() + " inside a collection"));
                }
            } else if (holds.containsKey(seen.holder())) {
                holds.get(seen.holder()).add(new Edge(seen.field(), seen.heldType()));
            }
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            for (Map.Entry<String, Set<Edge>> type : holds.entrySet()) {
                if (!(verdicts.get(type.getKey()) instanceof Verdict.Fits)) {
                    continue;
                }
                for (Edge edge : type.getValue()) {
                    if (!(verdicts.get(edge.heldType()) instanceof Verdict.Fits)) {
                        verdicts.put(type.getKey(), new Verdict.DoesNotFit("field '" + edge.field()
                                + "' holds " + edge.heldType() + ", which does not fit"));
                        changed = true;
                        break;
                    }
                }
            }
        }
        return verdicts;
    }

    private static Verdict ownFields(Definition old, Definition next, Map<Class<?>, String> namesBefore,
            Map<Class<?>, String> namesAfter, Map<String, Definition> afterByName, Set<Edge> held) {
        Map<String, Class<?>> nextFields = new HashMap<>();
        next.fields().forEach(field -> nextFields.put(field.name(), field.type()));

        for (Field field : old.fields()) {
            Class<?> newType = nextFields.remove(field.name());
            if (newType == null) {
                return new Verdict.DoesNotFit("field '" + field.name() + "' removed");
            }
            String declared = namesBefore.get(field.type());
            boolean fits;
            if (declared != null) {
                // Its value is rebuilt as the new class of the same name, so the new field must
                // accept that class; whether the type itself fits is settled by the fixed point.
                Definition rebuiltAs = afterByName.get(declared);
                fits = rebuiltAs == null || newType.isAssignableFrom(rebuiltAs.factClass());
                if (fits) {
                    held.add(new Edge(field.name(), declared));
                }
            } else {
                fits = fits(field.type(), newType);
            }
            if (!fits) {
                return new Verdict.DoesNotFit("field '" + field.name() + "' changed from "
                        + nameOf(field.type(), namesBefore) + " to " + nameOf(newType, namesAfter));
            }
        }
        // Any name left was not in the old definition.
        return next.fields().stream()
                .filter(field -> nextFields.containsKey(field.name()))
                .findFirst()
                .<Verdict>map(gained -> new Verdict.DoesNotFit("field '" + gained.name() + "' added"))
                .orElse(new Verdict.Fits());
    }

    private static boolean fits(Class<?> oldType, Class<?> newType) {
        if (oldType == newType) {
            return true;
        }
        if (oldType.isPrimitive()) {
            return BOXES.get(oldType) == newType
                    || LOSSLESS_WIDENINGS.getOrDefault(oldType, Set.of()).contains(newType);
        }
        return newType.isAssignableFrom(oldType);
    }

    private static Map<Class<?>, String> namesByClass(Collection<Definition> definitions) {
        Map<Class<?>, String> names = new HashMap<>();
        definitions.forEach(definition -> names.put(definition.factClass(), definition.name()));
        return names;
    }

    private static String nameOf(Class<?> type, Map<Class<?>, String> declaredNames) {
        return declaredNames.getOrDefault(type, type.getSimpleName());
    }
}
