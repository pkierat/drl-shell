package dev.kierat.drlshell.memory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

/**
 * Everything a type redefinition must read before the replace, because nothing of it can be read
 * after: every live fact of a declared type, the values of each and of every declared-type value
 * they hold, and every declared type's definition. Once the replace runs, a {@code FactType}
 * answers for the regenerated class and no longer reads an old instance, and an old handle can no
 * longer be retracted.
 *
 * <p>{@link #captureAndRetract} retracts each captured fact from the session but leaves its
 * {@code $N} registered, still mapped to the handle it had, so a fact rebuilt under the new
 * definition can be remapped to it by that handle's identity, and a fact that cannot be rebuilt is
 * released by the caller as {@code /delete} would.
 *
 * <p>A declared-type object is captured once however it is reached - as a fact, as a field of
 * another, or as a field of two - since rebuilding it once is what keeps it shared. Objects are
 * keyed by identity, never {@code equals()}: a generated type's {@code equals} compares its key
 * fields, and two equal objects are still two values. A declared-type value is recognised by its
 * runtime class, whatever the field's own type says, so one held in an {@code Object} field is
 * captured too. A declared-type value inside a collection, a map or an array is not captured,
 * since a rebuild does not reach into a container; it is reported in {@link #held()}, and costs
 * its holder's type.
 */
public final class DeclaredFactCapture {

    /** A retracted fact: its still-registered id, the handle that id still maps to, and the fact. */
    public record CapturedFact(int id, FactHandle handle, Object object) {
    }

    /** A declared-type object's own values, as {@link FactCodec#valuesOf} read them. */
    public record CapturedObject(String typeName, Map<String, Object> values) {
    }

    private final List<TypeFit.Definition> definitions;
    private final List<CapturedFact> facts;
    private final Map<Object, CapturedObject> objects;
    private final List<TypeFit.Held> held;

    private DeclaredFactCapture(List<TypeFit.Definition> definitions, List<CapturedFact> facts,
            Map<Object, CapturedObject> objects, List<TypeFit.Held> held) {
        this.definitions = definitions;
        this.facts = facts;
        this.objects = objects;
        this.held = held;
    }

    /**
     * Captures every live fact of a type named in {@code declaredTypeNames}, then retracts each
     * from {@code session} without releasing its id from {@code registry}. The registry is
     * reconciled first, so a fact a rule's own consequence inserted is captured too.
     */
    public static DeclaredFactCapture captureAndRetract(KieSession session, FactHandleRegistry registry,
            FactCodec codec, Collection<String> declaredTypeNames) {
        Set<String> names = Set.copyOf(declaredTypeNames);
        List<TypeFit.Definition> definitions = names.stream()
                .flatMap(name -> codec.definitionOf(name).stream())
                .toList();

        registry.reconcile(session.getFactHandles());
        List<CapturedFact> facts = new ArrayList<>();
        Map<Object, CapturedObject> objects = new IdentityHashMap<>();
        Set<TypeFit.Held> held = new LinkedHashSet<>();
        for (FactHandleRegistry.Entry entry : registry.entries()) {
            Object fact = session.getObject(entry.handle());
            if (fact != null && capture(fact, names, codec, objects, held)) {
                facts.add(new CapturedFact(entry.id(), entry.handle(), fact));
            }
        }
        facts.forEach(fact -> session.delete(fact.handle()));
        return new DeclaredFactCapture(definitions, List.copyOf(facts), objects, List.copyOf(held));
    }

    /** Every declared type's definition as it stood before the redefinition. */
    public List<TypeFit.Definition> definitions() {
        return definitions;
    }

    /** Every captured fact, in the order their ids were assigned. */
    public List<CapturedFact> facts() {
        return facts;
    }

    /** What every captured object was seen holding, for {@link TypeFit#of(Collection, Collection, Collection)}. */
    public List<TypeFit.Held> held() {
        return held;
    }

    /**
     * Rebuilds every captured object whose type is among {@code fittingTypes} as an instance of
     * that type's new class, read through {@code codec} after the replace, and answers each old
     * object's new one, by identity. Every instance is created before any field is set, so a
     * cycle closes; a field holding a captured object gets that object's rebuilt one, which is
     * what keeps a shared value shared and points a fact-valued field at the rebuilt fact. Every
     * other value is carried over as it is.
     */
    public Map<Object, Object> rebuild(FactCodec codec, Set<String> fittingTypes) {
        Map<Object, Object> rebuilt = new IdentityHashMap<>();
        objects.forEach((old, captured) -> {
            if (fittingTypes.contains(captured.typeName())) {
                rebuilt.put(old, codec.newInstanceOf(captured.typeName()).orElseThrow(
                        () -> new IllegalStateException("no declared type " + captured.typeName())));
            }
        });
        rebuilt.forEach((old, fresh) -> {
            CapturedObject captured = objects.get(old);
            captured.values().forEach((field, value) -> codec.assign(captured.typeName(), fresh, field,
                    value == null ? null : rebuilt.getOrDefault(value, value)));
        });
        return rebuilt;
    }

    /** How many distinct declared-type objects were captured, facts and the values they hold. */
    public int capturedObjectCount() {
        return objects.size();
    }

    /** The values captured for {@code captured}, by identity; empty for anything not captured. */
    public Optional<CapturedObject> valuesOf(Object captured) {
        return Optional.ofNullable(objects.get(captured));
    }

    // True when value is a declared-type object, now captured with every declared value it holds.
    private static boolean capture(Object value, Set<String> names, FactCodec codec,
            Map<Object, CapturedObject> objects, Set<TypeFit.Held> held) {
        if (objects.containsKey(value)) {
            return true;
        }
        String typeName = value.getClass().getSimpleName();
        if (!names.contains(typeName)) {
            return false;
        }
        Optional<Map<String, Object>> values = codec.valuesOf(value);
        if (values.isEmpty()) {
            return false;
        }
        // Recorded before its fields are walked, so a cycle back to it ends here.
        objects.put(value, new CapturedObject(typeName, values.get()));
        values.get().forEach((field, fieldValue) -> {
            if (fieldValue == null) {
                return;
            }
            if (capture(fieldValue, names, codec, objects, held)) {
                held.add(new TypeFit.Held(typeName, field, fieldValue.getClass().getSimpleName(), false));
            } else {
                declaredTypesInside(fieldValue, names, Collections.newSetFromMap(new IdentityHashMap<>()))
                        .forEach(inside -> held.add(new TypeFit.Held(typeName, field, inside, true)));
            }
        });
        return true;
    }

    // The declared types of every value inside a collection, a map (keys and values) or an array,
    // nested containers included; empty for anything that is not a container.
    private static Set<String> declaredTypesInside(Object value, Set<String> names, Set<Object> visited) {
        Set<String> found = new LinkedHashSet<>();
        if (!visited.add(value)) {
            return found;
        }
        List<Object> elements = new ArrayList<>();
        if (value instanceof Collection<?> collection) {
            elements.addAll(collection);
        } else if (value instanceof Map<?, ?> map) {
            elements.addAll(map.keySet());
            elements.addAll(map.values());
        } else if (value.getClass().isArray() && !value.getClass().getComponentType().isPrimitive()) {
            elements.addAll(Arrays.asList((Object[]) value));
        } else {
            return found;
        }
        for (Object element : elements) {
            if (element == null) {
                continue;
            }
            String name = element.getClass().getSimpleName();
            if (names.contains(name)) {
                found.add(name);
            } else {
                found.addAll(declaredTypesInside(element, names, visited));
            }
        }
        return found;
    }
}
