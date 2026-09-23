package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ClassObjectReference;
import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.Value;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * A spike, not a contract: can a <em>single</em> per-class fact store be reached by type name,
 * structurally, so that a type-filtered listing never materialises - and never spends its budget
 * on - a fact of another type?
 *
 * <p>Today {@code readAllFactReferencesFrozen} walks every concrete store and {@code
 * JdiEngine.readFacts} filters the resulting snapshots by simple name, so the per-park budget is
 * spent on, and refused for, facts the author did not ask about. Read off drools-core 10.2.0
 * with {@code javap}, {@code ClassAwareObjectStore} offers two candidate routes:
 *
 * <ul>
 *   <li><b>Route A - {@code storesMap}.</b> A {@code HashMap<String, SingleClassStore>} keyed by
 *       {@code Class.getName()} (confirmed in {@code getOrCreateClassStore}'s own bytecode).
 *       Keyed by the fully-qualified name, where the shell compares simple names, and walking it
 *       means walking {@code HashMap.table} and its {@code Node} chains.</li>
 *   <li><b>Route B - {@code storedClass}.</b> Every store carries the {@code Class} it stores, so
 *       the existing {@code concreteStores} walk can skip a store before touching its facts. One
 *       new name, no {@code HashMap} walk - but the field is {@code private} on {@code
 *       AbstractClassStore} while the store's own runtime type is a subclass, so whether {@code
 *       ReferenceType.fieldByName} resolves it is a question no static read answers.</li>
 * </ul>
 *
 * <p>The first two tests run inside {@code frozenAtQuiescence}, on a fully suspended target -
 * which is itself the proof that none of this path invokes anything, since an invocation would
 * throw there. The last two run the identical walk inside a <em>park</em> instead, which is what
 * decides whether both of {@code JdiEngine}'s read paths can narrow or only the frozen one.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class PerClassStoreReachabilitySpikeIT {

    private static final String PROBE_STRING = "selectivity-probe";

    /** Reachability: is the store identifiable by the type it holds, with no invocation? */
    @Test
    void perClassStoresAreReachableByTypeName() throws Exception {
        int factCount = 20;
        long periodMillis = 2;
        long activeForMillis = factCount * periodMillis + 500;

        try (FixtureServiceHandle handle = FixtureServiceHandle.start(periodMillis, factCount, activeForMillis)) {
            JdiAttachment attachment = attach(handle);
            try {
                Thread.sleep(activeForMillis + 1500);
                attachment.frozenAtQuiescence(Duration.ofSeconds(5), () -> {
                    probeBothRoutes(objectStoreOf(attachment.sessionInstance()));
                    return null;
                });
            } finally {
                attachment.close();
            }
        }
    }

    /**
     * Selectivity: with two types live, a walk filtered to one returns that type's facts alone,
     * never descends into the other type's store, and passes a budget the unfiltered walk fails.
     *
     * <p>The second type is a {@code java.lang.String} inserted through the transport's own park,
     * after the fixture's active window has closed: past it the fixture only calls {@code
     * fireAllRules()} ({@code tickWhenQuiescent}), so it still offers a park to insert through but
     * never re-runs {@code doOneUnitOfWork}'s own fact-count invariant - which an extra fact
     * would otherwise break. The fixture stays the oracle for the {@code Person} count.
     */
    @Test
    void aFilteredWalkDescendsIntoOneStoreOnly() throws Exception {
        int factCount = 20;
        long periodMillis = 2;
        long activeForMillis = factCount * periodMillis + 500;

        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(periodMillis, factCount, activeForMillis, true)) {
            JdiAttachment attachment = attach(handle);
            try {
                Thread.sleep(activeForMillis + 1500);
                insertProbeString(attachment);

                Walk everything = frozenWalk(attachment, null, 10_000);
                Walk persons = frozenWalk(attachment, "Person", 10_000);
                Walk strings = frozenWalk(attachment, "String", 10_000);

                System.out.println("=== selectivity ===");
                System.out.println("  unfiltered : " + everything);
                System.out.println("  Person     : " + persons);
                System.out.println("  String     : " + strings);

                // Two types are genuinely live, so the question is not vacuous.
                assertThat(everything.descended).containsExactlyInAnyOrder("fixture.Person", "java.lang.String");
                assertThat(everything.facts).hasSize(factCount + 1);

                // Filtered to Person: only Person facts, and the String store is never opened.
                assertThat(persons.descended).containsExactly("fixture.Person");
                assertThat(persons.skipped).containsExactly("java.lang.String");
                assertThat(persons.facts).hasSize(factCount);
                assertThat(persons.typeNames()).containsOnly("fixture.Person");

                // Filtered to String: the mirror image, including the fact this test inserted.
                assertThat(strings.descended).containsExactly("java.lang.String");
                assertThat(strings.skipped).containsExactly("fixture.Person");
                assertThat(strings.facts).hasSize(1);
                assertThat(strings.typeNames()).containsOnly("java.lang.String");

                // The win the shell would actually see: a budget of 1 refuses the whole listing
                // but answers the filtered one, because the budget is now read per selected
                // store rather than off ClassAwareObjectStore.size.
                assertThat(frozenWalk(attachment, null, 1).refused).isTrue();
                assertThat(frozenWalk(attachment, "String", 1).refused).isFalse();
                assertThat(frozenWalk(attachment, "Person", 1).refused).isTrue();
            } finally {
                attachment.close();
            }
        }
    }

    /**
     * `US-67`'s own open question: is the structural walk callable from inside a <em>park</em>,
     * not only from a frozen target? If it is, both read paths narrow together and a narrowed
     * listing's refusal stops depending on whether the service happened to be busy.
     *
     * <p>A park suspends the one thread that reached {@code endOperation}, not the whole VM, and
     * {@code ObjectReference.getValue} needs no suspension of its own - so the question is not
     * whether it throws but whether it <em>agrees</em>. The fixture uses its session from one
     * thread only, so parking that thread is what makes the store stable for the duration.
     */
    @Test
    void theStructuralWalkIsSelectiveInsideAParkToo() throws Exception {
        int factCount = 20;
        long periodMillis = 2;
        long activeForMillis = factCount * periodMillis + 500;

        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(periodMillis, factCount, activeForMillis, true)) {
            JdiAttachment attachment = attach(handle);
            try {
                Thread.sleep(activeForMillis + 1500);
                insertProbeString(attachment);

                Walk everything = parkedWalk(attachment, null, 10_000);
                Walk persons = parkedWalk(attachment, "Person", 10_000);
                Walk strings = parkedWalk(attachment, "String", 10_000);

                System.out.println("=== selectivity, at a park ===");
                System.out.println("  unfiltered : " + everything);
                System.out.println("  Person     : " + persons);
                System.out.println("  String     : " + strings);

                assertThat(everything.descended).containsExactlyInAnyOrder("fixture.Person", "java.lang.String");
                assertThat(everything.facts).hasSize(factCount + 1);

                assertThat(persons.descended).containsExactly("fixture.Person");
                assertThat(persons.facts).hasSize(factCount);
                assertThat(persons.typeNames()).containsOnly("fixture.Person");

                assertThat(strings.descended).containsExactly("java.lang.String");
                assertThat(strings.facts).hasSize(1);
                assertThat(strings.typeNames()).containsOnly("java.lang.String");

                assertThat(parkedWalk(attachment, null, 1).refused).isTrue();
                assertThat(parkedWalk(attachment, "String", 1).refused).isFalse();
            } finally {
                attachment.close();
            }
        }
    }

    /**
     * The consistency half, against a target that is genuinely mutating rather than merely
     * ticking: inside <em>one</em> park, the invoked read ({@code getObjects()}) and the
     * structural walk must return the same facts. Twenty rounds, because a single agreement
     * could be luck - the fixture is inserting and retracting on a 20 ms period throughout.
     *
     * <p>No probe fact is inserted here, so the fixture's own count invariant is never perturbed
     * and it stays the oracle for the whole run.
     */
    @Test
    void theStructuralWalkAgreesWithTheInvokedReadInsideOnePark() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(20, 30)) {
            JdiAttachment attachment = attach(handle);
            try {
                Thread.sleep(2000);

                int rounds = 20;
                int agreed = 0;
                for (int round = 0; round < rounds; round++) {
                    boolean same = attachment.park(Duration.ofSeconds(10), thread -> {
                        List<ObjectReference> invoked = WorkingMemoryReader.readAllFactReferences(
                                attachment.sessionInstance(), attachment.sessionType(), thread, 10_000);
                        List<ObjectReference> structural = WorkingMemoryReader.readAllFactReferencesFrozen(
                                attachment.sessionInstance(), 10_000);
                        return uniqueIds(invoked).equals(uniqueIds(structural)) && !invoked.isEmpty();
                    });
                    if (same) {
                        agreed++;
                    }
                    Thread.sleep(30);
                }

                System.out.println("=== invoked vs structural, inside one park ===");
                System.out.println("  rounds agreeing : " + agreed + "/" + rounds);
                assertThat(agreed).isEqualTo(rounds);

                assertThat(handle.violations()).isEqualTo(-1);
            } finally {
                attachment.close();
            }
        }
    }

    private static java.util.Set<Long> uniqueIds(List<ObjectReference> refs) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (ObjectReference ref : refs) {
            ids.add(ref.uniqueID());
        }
        return ids;
    }

    private Walk parkedWalk(JdiAttachment attachment, String simpleTypeName, int maxFacts) {
        return attachment.park(Duration.ofSeconds(10),
                thread -> walk(objectStoreOf(attachment.sessionInstance()), simpleTypeName, maxFacts));
    }

    // ------------------------------------------------------------------ the walk under test

    /** What one walk did, so a test can assert on the stores it opened, not only on its result. */
    private static final class Walk {
        private final List<ObjectReference> facts = new ArrayList<>();
        private final List<String> descended = new ArrayList<>();
        private final List<String> skipped = new ArrayList<>();
        private boolean refused;

        private List<String> typeNames() {
            return facts.stream().map(fact -> fact.referenceType().name()).distinct().toList();
        }

        @Override
        public String toString() {
            return "facts=" + facts.size() + " descended=" + descended + " skipped=" + skipped
                    + (refused ? " REFUSED" : "");
        }
    }

    private Walk frozenWalk(JdiAttachment attachment, String simpleTypeName, int maxFacts) {
        return attachment.frozenAtQuiescence(Duration.ofSeconds(5),
                () -> walk(objectStoreOf(attachment.sessionInstance()), simpleTypeName, maxFacts));
    }

    /**
     * Route B, applied: skip a concrete store by its own {@code storedClass} before reading a
     * single fact out of it, and bound the budget on the selected stores alone.
     */
    private Walk walk(ObjectReference objectStore, String simpleTypeName, int maxFacts) {
        Walk walk = new Walk();
        List<ObjectReference> selected = new ArrayList<>();

        for (Value storeValue : copyOnWriteArrayListElements(object(objectStore, "concreteStores"))) {
            if (storeValue == null) {
                continue;
            }
            ObjectReference store = (ObjectReference) storeValue;
            String storedClass = storedClassName(store);
            if (simpleTypeName != null && !simpleNameOf(storedClass).equals(simpleTypeName)) {
                walk.skipped.add(storedClass);
                continue;
            }
            walk.descended.add(storedClass);
            selected.add(store);
        }

        int selectedSize = 0;
        for (ObjectReference store : selected) {
            selectedSize += identityHashMapSize(object(object(store, "identityMap"), "facts"));
        }
        if (selectedSize > maxFacts) {
            walk.refused = true;
            return walk;
        }

        for (ObjectReference store : selected) {
            walk.facts.addAll(identityHashMapKeys(object(object(store, "identityMap"), "facts")));
        }
        return walk;
    }

    /** The {@code Class} a store holds, read with no invocation at all. */
    private static String storedClassName(ObjectReference store) {
        Field field = fieldAnywhere(store.referenceType(), "storedClass");
        assertThat(field).as("storedClass on %s", store.referenceType().name()).isNotNull();
        Value value = store.getValue(field);
        assertThat(value).isInstanceOf(ClassObjectReference.class);
        return ((ClassObjectReference) value).reflectedType().name();
    }

    // ------------------------------------------------------------------ reachability probe

    private void probeBothRoutes(ObjectReference objectStore) {
        System.out.println("=== per-class store reachability ===");
        System.out.println("objectStore runtime type : " + objectStore.referenceType().name());

        System.out.println("--- route B: concreteStores[i].storedClass ---");
        for (Value storeValue : copyOnWriteArrayListElements(object(objectStore, "concreteStores"))) {
            if (storeValue == null) {
                continue;
            }
            ObjectReference store = (ObjectReference) storeValue;
            ReferenceType type = store.referenceType();
            Field visible = type.fieldByName("storedClass");
            Field anywhere = fieldAnywhere(type, "storedClass");
            System.out.println("  store runtime type : " + type.name());
            System.out.println("    fieldByName      : " + (visible == null ? "null (NOT visible)" : "found"));
            System.out.println("    allFields        : "
                    + (anywhere == null ? "null" : "found, declared on " + anywhere.declaringType().name()));
            System.out.println("    storedClass      : " + storedClassName(store));
        }

        System.out.println("--- route A: storesMap ---");
        ObjectReference storesMap = object(objectStore, "storesMap");
        System.out.println("  storesMap runtime type : " + storesMap.referenceType().name());
        Value tableValue = storesMap.getValue(fieldAnywhere(storesMap.referenceType(), "table"));
        if (!(tableValue instanceof ArrayReference table)) {
            System.out.println("  storesMap.table is " + tableValue + " (never populated?)");
            return;
        }
        List<String> keys = new ArrayList<>();
        for (Value slot : table.getValues()) {
            for (ObjectReference node = (ObjectReference) slot; node != null; node = next(node)) {
                keys.add(String.valueOf(node.getValue(fieldAnywhere(node.referenceType(), "key"))));
            }
        }
        System.out.println("  keys (" + keys.size() + ") : " + keys);
        assertThat(keys).isNotEmpty();
    }

    private ObjectReference next(ObjectReference node) {
        Field field = fieldAnywhere(node.referenceType(), "next");
        return field == null ? null : (ObjectReference) node.getValue(field);
    }

    // ------------------------------------------------------------------ fixture plumbing

    private JdiAttachment attach(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        return ((AttachOutcome.Attached) outcome).attachment();
    }

    /** A second fact type, inserted through the transport's own park. */
    private void insertProbeString(JdiAttachment attachment) {
        attachment.park(Duration.ofSeconds(10), thread -> {
            StringReference probe = attachment.sessionInstance().virtualMachine().mirrorOf(PROBE_STRING);
            probe.disableCollection();
            JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.INSERT_METHOD, 1, List.of(probe));
            return null;
        });
    }

    private static ObjectReference objectStoreOf(ObjectReference session) {
        return object(object(object(session, DroolsInternals.ENTRY_POINTS_MANAGER_FIELD),
                DroolsInternals.DEFAULT_ENTRY_POINT_FIELD), DroolsInternals.OBJECT_STORE_FIELD);
    }

    private static String simpleNameOf(String binaryName) {
        int lastDot = binaryName.lastIndexOf('.');
        return lastDot < 0 ? binaryName : binaryName.substring(lastDot + 1);
    }

    private static Field fieldAnywhere(ReferenceType type, String name) {
        for (Field field : type.allFields()) {
            if (field.name().equals(name)) {
                return field;
            }
        }
        return null;
    }

    private static ObjectReference object(ObjectReference owner, String fieldName) {
        Field field = fieldAnywhere(owner.referenceType(), fieldName);
        assertThat(field).as("field %s on %s", fieldName, owner.referenceType().name()).isNotNull();
        return (ObjectReference) owner.getValue(field);
    }

    private static List<Value> copyOnWriteArrayListElements(ObjectReference list) {
        return ((ArrayReference) list.getValue(fieldAnywhere(list.referenceType(), "array"))).getValues();
    }

    private static int identityHashMapSize(ObjectReference identityHashMap) {
        Field field = fieldAnywhere(identityHashMap.referenceType(), "size");
        assertThat(field).as("size on %s", identityHashMap.referenceType().name()).isNotNull();
        return ((IntegerValue) identityHashMap.getValue(field)).value();
    }

    private static List<ObjectReference> identityHashMapKeys(ObjectReference identityHashMap) {
        ArrayReference table =
                (ArrayReference) identityHashMap.getValue(fieldAnywhere(identityHashMap.referenceType(), "table"));
        List<Value> slots = table.getValues();
        List<ObjectReference> keys = new ArrayList<>();
        for (int i = 0; i < slots.size(); i += 2) {
            if (slots.get(i) != null) {
                keys.add((ObjectReference) slots.get(i));
            }
        }
        return keys;
    }
}
