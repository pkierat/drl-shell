package dev.kierat.drlshell.jdi;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ClassObjectReference;
import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;

import dev.kierat.drlshell.spi.EngineRefusedException;

/**
 * {@code T-5} / {@code d-batch} of {@code docs/tasks/M20/jdi-machinery.adoc}: the shape a
 * working-memory read takes inside one park - invoke one aggregate accessor that answers a
 * collection, turn it into an array in one more invocation, read the array in one round trip,
 * then one {@code getValues} per fact. {@code N + 3} round trips for {@code N} facts, never
 * {@code N x F}.
 *
 * <p><b>{@code X1} answered:</b> the aggregate accessor is {@code KieSession.getObjects()} - the
 * public {@code kie-api} method, not a {@code drools-core} object-store field reached by name.
 * Both were candidates; {@code getObjects()} won because it is the same "reached by name, but at
 * least the name is a published contract" trade the rest of this module already makes for {@code
 * endOperation}/{@code opCounter} - reaching one layer deeper, into whatever concrete collection
 * {@code drools-core} happens to store facts in this version, would widen {@code DroolsInternals}
 * for a saving {@code T-5}'s own measurement did not show was needed.
 */
final class WorkingMemoryReader {

    /**
     * The round-trip budget for one listing, measured: 1/20/200/2000 facts held the park for
     * 6.06/7.54/15.11/89.89 ms, growing roughly linearly with the fact count. 2000 is the largest
     * size actually measured, so it is the default rather than a round number guessed past it; a
     * connector serving a deployment that tolerates a longer hold may pass a larger budget of its
     * own - this is a default, not a ceiling this class enforces on every caller.
     */
    static final int DEFAULT_MAX_FACTS_PER_READ = 2000;

    private WorkingMemoryReader() {
    }

    /**
     * The references a limited listing gathered, and how many live facts it could have listed -
     * read in the same walk or park, so the two agree.
     */
    record Gathered(List<ObjectReference> references, int live) {
    }

    /**
     * Every live fact, as its own {@link ObjectReference} - always exactly 3 round trips
     * regardless of how many facts come back. {@code maxFacts} is the round-trip budget: a
     * listing whose length would exceed it is refused here, before a single per-fact round trip
     * is attempted.
     */
    static List<ObjectReference> readAllFactReferences(ObjectReference sessionInstance, ReferenceType sessionType,
            ThreadReference thread, int maxFacts) {
        ArrayReference array = factArray(sessionInstance, thread);
        int length = array.length();
        if (length > maxFacts) {
            throw overBudget(length + " facts", maxFacts);
        }
        return references(array);
    }

    /**
     * As {@link #readAllFactReferences(ObjectReference, ReferenceType, ThreadReference, int)}, with
     * no budget: for reading one fact back by reference, which snapshots one fact however many it
     * gathers. The gather is still one transfer of every reference, which grows with the session.
     */
    static List<ObjectReference> readAllFactReferences(ObjectReference sessionInstance, ThreadReference thread) {
        return references(factArray(sessionInstance, thread));
    }

    /**
     * At most {@code limit} live facts' references, for a limited listing: bounded by the limit and
     * never by the budget, since it reads fewer facts than any budget allows. The array of every
     * reference is built target-side by the same invocation, but only its first {@code limit}
     * elements are transferred.
     */
    static Gathered readSomeFactReferences(ObjectReference sessionInstance, ThreadReference thread, int limit) {
        ArrayReference array = factArray(sessionInstance, thread);
        int length = Math.min(limit, array.length());
        List<ObjectReference> facts = new ArrayList<>(length);
        if (length > 0) {
            for (Value element : array.getValues(0, length)) {
                facts.add((ObjectReference) element);
            }
        }
        return new Gathered(facts, array.length());
    }

    private static ArrayReference factArray(ObjectReference sessionInstance, ThreadReference thread) {
        Value objectsResult = JdiInvoke.invokeNoArg(sessionInstance, thread, DroolsInternals.GET_OBJECTS_METHOD);
        ObjectReference objectStore = (ObjectReference) objectsResult;
        return (ArrayReference) JdiInvoke.invokeNoArg(objectStore, thread, DroolsInternals.TO_ARRAY_METHOD);
    }

    private static List<ObjectReference> references(ArrayReference array) {
        List<Value> elements = array.getValues();
        List<ObjectReference> facts = new ArrayList<>(elements.size());
        for (Value element : elements) {
            facts.add((ObjectReference) element);
        }
        return facts;
    }

    /**
     * One fact's own fields, in one round trip ({@code ObjectReference.getValues(List<Field>)}).
     * The field list is metadata already resolved locally once a class is known to JDI, not a
     * further round trip.
     */
    static Map<Field, Value> readAllFields(ObjectReference fact) {
        List<Field> fields = instanceFields(fact.referenceType());
        return fields.isEmpty() ? Map.of() : fact.getValues(fields);
    }

    /**
     * The fields that are the object's own state, and the one place that question is answered -
     * {@link ValueRendering}'s structural walk asks here too, so the two read paths cannot drift
     * into showing different fields for the same fact.
     *
     * <p>Three exclusions, each of which this used to get wrong by calling
     * {@code referenceType().fields()} instead:
     *
     * <ul>
     *   <li><b>Static fields are not the fact's.</b> They belong to its class, and reading them
     *       cost a round trip and a {@code toString()} invocation each, per fact, every listing.
     *       Invisible against a declared DRL type, which has none; a domain class with constants
     *       pays for all of them, and a bare {@code java.lang.String} inserted as a fact comes
     *       back as eleven values of which one is the string.</li>
     *   <li><b>Synthetic fields are the compiler's,</b> not the author's - an inner class's
     *       {@code this$0} is not something a fact listing should show.</li>
     *   <li><b>Inherited fields <em>are</em> the fact's,</b> and {@code fields()} omits them:
     *       {@code allFields()} is what a {@code declare X extends Y} needs for {@code Y}'s own
     *       fields to appear at all.</li>
     * </ul>
     */
    static List<Field> instanceFields(ReferenceType type) {
        List<Field> fields = new ArrayList<>();
        for (Field field : type.allFields()) {
            if (!field.isStatic() && !field.isSynthetic()) {
                fields.add(field);
            }
        }
        return fields;
    }

    /**
     * Every live fact, gathered by field walk alone, never by invocation - the frozen-read
     * counterpart to {@link #readAllFactReferences}, callable with no thread at all because
     * nothing here calls a method. The same budget applies at the identical point: the object
     * store's own {@code size} field is read first, and a listing that would exceed
     * {@code maxFacts} is refused before a single concrete class store is walked.
     *
     * <p>The path: {@code session.entryPointsManager -> .defaultEntryPoint -> .objectStore ->
     * .concreteStores} (a {@code CopyOnWriteArrayList}, walked through its own JDK-named {@code
     * array} field, which may hold {@code null}s - {@code idle-reads.adoc}'s own Traps section)
     * {@code -> } each store's {@code .identityMap.facts} - a plain {@code IdentityHashMap},
     * walked through its own JDK-named {@code table} field, a flat array whose <b>even</b> slots
     * are the fact objects and whose empty slots are {@code null} (never a legitimate {@code
     * null} key - {@code IdentityHashMap} forbids one).
     */
    static List<ObjectReference> readAllFactReferencesFrozen(ObjectReference sessionInstance, int maxFacts) {
        ObjectReference objectStore = objectStoreOf(sessionInstance);

        Field sizeField = requiredField(objectStore.referenceType(), DroolsInternals.OBJECT_STORE_SIZE_FIELD);
        int size = ((IntegerValue) objectStore.getValue(sizeField)).value();
        if (size > maxFacts) {
            throw overBudget(size + " facts", maxFacts);
        }
        return allFactReferences(objectStore);
    }

    /**
     * As {@link #readAllFactReferencesFrozen(ObjectReference, int)}, with no budget, for reading one
     * fact back by reference.
     */
    static List<ObjectReference> readAllFactReferencesFrozen(ObjectReference sessionInstance) {
        return allFactReferences(objectStoreOf(sessionInstance));
    }

    private static List<ObjectReference> allFactReferences(ObjectReference objectStore) {
        return keysUpTo(concreteStoresOf(objectStore).stream().map(WorkingMemoryReader::factsMapOf).toList(),
                Integer.MAX_VALUE);
    }

    /**
     * At most {@code limit} live facts' references by field walk, for a limited listing on a frozen
     * target; the walk stops opening stores once it has enough. Bounded by the limit, never by the
     * budget.
     */
    static Gathered readSomeFactReferencesFrozen(ObjectReference sessionInstance, int limit) {
        ObjectReference objectStore = objectStoreOf(sessionInstance);
        Field sizeField = requiredField(objectStore.referenceType(), DroolsInternals.OBJECT_STORE_SIZE_FIELD);
        int live = ((IntegerValue) objectStore.getValue(sizeField)).value();
        return new Gathered(keysUpTo(concreteStoresOf(objectStore).stream()
                .map(WorkingMemoryReader::factsMapOf).toList(), limit), live);
    }

    /**
     * As {@link #readFactReferencesOfType}, but at most {@code limit} of them, bounded by the limit
     * and never by the budget.
     */
    static Gathered readSomeFactReferencesOfType(ObjectReference sessionInstance, String simpleTypeName, int limit) {
        List<ObjectReference> selected = factsMapsOfType(sessionInstance, simpleTypeName);
        int live = 0;
        for (ObjectReference factsMap : selected) {
            live += identityHashMapSize(factsMap);
        }
        return new Gathered(keysUpTo(selected, limit), live);
    }

    /**
     * The keys of {@code factsMaps} in order, stopping at {@code limit}. Each map's table is read in
     * one transfer, so the last map opened may be read further than the limit needs; no fact past
     * the limit is ever returned, and so none is snapshotted.
     */
    private static List<ObjectReference> keysUpTo(List<ObjectReference> factsMaps, int limit) {
        List<ObjectReference> facts = new ArrayList<>();
        for (ObjectReference factsMap : factsMaps) {
            if (facts.size() >= limit) {
                break;
            }
            List<ObjectReference> keys = identityHashMapKeys(factsMap);
            facts.addAll(keys.subList(0, Math.min(keys.size(), limit - facts.size())));
        }
        return facts;
    }

    /**
     * Every live fact whose class has the simple name {@code simpleTypeName}, gathered by field walk
     * alone as {@link #readAllFactReferencesFrozen} gathers every fact, so it works at a park and on
     * a frozen target alike. A concrete class store whose {@code storedClass} has another simple name
     * is skipped before anything is read out of it, and the budget is compared against the selected
     * stores' own sizes: facts of other types neither cost a read nor count against the bound, and a
     * refusal names the count of the type that was asked for.
     *
     * <p>Each store's {@code identityMap} holds every fact asserted into it whether the session uses
     * identity or equality: drools-core 10.2.0 builds it as an {@code IdentityHashMap} in both, and
     * an equality store keeps its own map beside it, read off the jar's bytecode.
     */
    static List<ObjectReference> readFactReferencesOfType(ObjectReference sessionInstance, String simpleTypeName,
            int maxFacts) {
        List<ObjectReference> selected = factsMapsOfType(sessionInstance, simpleTypeName);

        int size = 0;
        for (ObjectReference factsMap : selected) {
            size += identityHashMapSize(factsMap);
        }
        if (size > maxFacts) {
            throw overBudget(size + " " + simpleTypeName + " facts", maxFacts);
        }

        List<ObjectReference> facts = new ArrayList<>(size);
        for (ObjectReference factsMap : selected) {
            facts.addAll(identityHashMapKeys(factsMap));
        }
        return facts;
    }

    /** The facts maps of the concrete stores whose {@code storedClass} has {@code simpleTypeName}. */
    private static List<ObjectReference> factsMapsOfType(ObjectReference sessionInstance, String simpleTypeName) {
        List<ObjectReference> selected = new ArrayList<>();
        for (ObjectReference store : concreteStoresOf(objectStoreOf(sessionInstance))) {
            Value storedClass = structField(store, DroolsInternals.STORED_CLASS_FIELD);
            if (storedClass instanceof ClassObjectReference type
                    && simpleTypeName.equals(JdiEngine.simpleNameOf(type.reflectedType().name()))) {
                selected.add(factsMapOf(store));
            }
        }
        return selected;
    }

    private static EngineRefusedException overBudget(String listing, int maxFacts) {
        return new EngineRefusedException("listing " + listing + " exceeds this machinery's own per-park budget of "
                + maxFacts + " round trips - refused rather than holding the service thread for it");
    }

    private static ObjectReference objectStoreOf(ObjectReference sessionInstance) {
        ObjectReference entryPointsManager =
                asObject(structField(sessionInstance, DroolsInternals.ENTRY_POINTS_MANAGER_FIELD));
        ObjectReference defaultEntryPoint =
                asObject(structField(entryPointsManager, DroolsInternals.DEFAULT_ENTRY_POINT_FIELD));
        return asObject(structField(defaultEntryPoint, DroolsInternals.OBJECT_STORE_FIELD));
    }

    private static List<ObjectReference> concreteStoresOf(ObjectReference objectStore) {
        ObjectReference concreteStores = asObject(structField(objectStore, DroolsInternals.CONCRETE_STORES_FIELD));
        List<ObjectReference> stores = new ArrayList<>();
        for (Value storeValue : copyOnWriteArrayListElements(concreteStores)) {
            // A CopyOnWriteArrayList.array slot can be null between a remove and its own
            // compaction - the measured Trap idle-reads.adoc names.
            if (storeValue != null) {
                stores.add((ObjectReference) storeValue);
            }
        }
        return stores;
    }

    private static ObjectReference factsMapOf(ObjectReference store) {
        ObjectReference identityMap = asObject(structField(store, DroolsInternals.IDENTITY_MAP_FIELD));
        return asObject(structField(identityMap, DroolsInternals.FACTS_FIELD));
    }

    private static Value structField(ObjectReference owner, String fieldName) {
        return owner.getValue(requiredField(owner.referenceType(), fieldName));
    }

    /**
     * An {@link EngineRefusedException} rather than an {@code IllegalStateException}, which is
     * what this threw until 2026-09-14, and the distinction is the post-{@code M19} review's own
     * {@code Y7}: a transport that cannot answer is the engine refusing, never this shell
     * failing. {@code Shell.execute} maps a refusal to an ordinary rejection and maps nothing at
     * all to {@code Outcome.InternalError} ("this is a bug, please report it"), so the old shape
     * told an author whose Drools had moved underneath this machinery to report a shell defect.
     * {@code DroolsInternalsCharacterizationIT} is what is meant to catch this at build time;
     * reaching here at all means it did not.
     */
    private static Field requiredField(ReferenceType type, String fieldName) {
        Field field = type.fieldByName(fieldName);
        if (field == null) {
            throw new EngineRefusedException(type.name() + " has no field named " + fieldName
                    + " - the engine's internals changed underneath this machinery");
        }
        return field;
    }

    private static ObjectReference asObject(Value value) {
        return (ObjectReference) value;
    }

    /** {@code CopyOnWriteArrayList}'s own {@code array} - a JDK name, never a {@link DroolsInternals} one. */
    private static List<Value> copyOnWriteArrayListElements(ObjectReference copyOnWriteArrayList) {
        Field arrayField = requiredField(copyOnWriteArrayList.referenceType(), "array");
        ArrayReference array = (ArrayReference) copyOnWriteArrayList.getValue(arrayField);
        return array.getValues();
    }

    /** {@code IdentityHashMap}'s own {@code size} - a JDK name, never a {@link DroolsInternals} one. */
    private static int identityHashMapSize(ObjectReference identityHashMap) {
        Field sizeField = requiredField(identityHashMap.referenceType(), "size");
        return ((IntegerValue) identityHashMap.getValue(sizeField)).value();
    }

    /** {@code IdentityHashMap}'s own {@code table} - a JDK name, never a {@link DroolsInternals} one. */
    private static List<ObjectReference> identityHashMapKeys(ObjectReference identityHashMap) {
        Field tableField = requiredField(identityHashMap.referenceType(), "table");
        ArrayReference table = (ArrayReference) identityHashMap.getValue(tableField);
        List<Value> slots = table.getValues();
        List<ObjectReference> keys = new ArrayList<>();
        for (int i = 0; i < slots.size(); i += 2) {
            Value key = slots.get(i);
            if (key != null) {
                keys.add((ObjectReference) key);
            }
        }
        return keys;
    }
}
