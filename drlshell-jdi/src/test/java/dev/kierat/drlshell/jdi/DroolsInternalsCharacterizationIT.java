package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.MethodEntryEvent;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;
import com.sun.jdi.request.MethodEntryRequest;
import com.sun.jdi.request.MethodExitRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceExtension;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * {@code endOperation}, {@code opCounter} and {@code isThreadSafe} are {@code drools-core}
 * internals with no compiler watching them, so an upgrade must break this test <em>by
 * name</em> rather than surface as a confusing hang or refusal three
 * commands later. This asserts the shape, not any behaviour of this module's own: the class
 * resolves, the method and field exist, {@code opCounter} reads {@code 1} at {@code
 * endOperation}'s entry and {@code 0} at its exit, and the session reports {@code
 * isThreadSafe()}. <b>When this fails, the engine changed and the design needs revisiting - the
 * assertion is not to be adjusted to make it pass</b> (the same rule every characterization test
 * in this project follows).
 */
@ExtendWith(FixtureServiceExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class DroolsInternalsCharacterizationIT {

    @Test
    void endOperationAndOpCounterAndIsThreadSafeHaveTheShapeThisMachineryReliesOn(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).as("isThreadSafe() is part of attach's own preflight - this session "
                        + "must report true for this test to even reach its own assertions")
                .isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();

        try {
            ReferenceType sessionType = attachment.sessionType();
            assertThat(sessionType.name()).isEqualTo(DroolsInternals.SESSION_CLASS);

            List<Method> endOperationMethods = sessionType.methodsByName(DroolsInternals.END_OPERATION_METHOD);
            assertThat(endOperationMethods).as("%s must declare %s", DroolsInternals.SESSION_CLASS,
                    DroolsInternals.END_OPERATION_METHOD).isNotEmpty();

            Field opCounterField = sessionType.fieldByName(DroolsInternals.OP_COUNTER_FIELD);
            assertThat(opCounterField).as("%s must declare a field named %s", DroolsInternals.SESSION_CLASS,
                    DroolsInternals.OP_COUNTER_FIELD).isNotNull();

            OpCounterAtEntryAndExit observed = observeOpCounterAcrossOneEndOperationCall(
                    attachment.virtualMachine(), sessionType, attachment.sessionInstance(), opCounterField);

            assertThat(observed.atEntry()).as("opCounter at endOperation's own entry").isEqualTo(1);
            assertThat(observed.atExit()).as("opCounter at endOperation's own exit").isEqualTo(0);
        } finally {
            attachment.close();
        }
    }

    /**
     * The one fact {@code Park} makes load-bearing by moving from a {@code MethodExitRequest} to a
     * {@code BreakpointRequest} - that {@code endOperation}'s own concrete override carries line
     * information at all. A breakpoint needs a {@link com.sun.jdi.Location} to name; a jar built
     * without debug info (e.g. a stripped production build) has none, and {@code Park}'s own
     * constructor throws rather than silently falling back to a more expensive trigger. This test
     * fails by name the day that stops being true, exactly the way the test above already fails
     * by name if the class/method/field themselves go missing.
     */
    @Test
    void endOperationCarriesLineInformation(FixtureServiceHandle handle) throws Exception {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
        try {
            ReferenceType sessionType = attachment.sessionType();
            Method endOperation = sessionType.methodsByName(DroolsInternals.END_OPERATION_METHOD).stream()
                    .filter(method -> !method.isAbstract() && !method.isBridge())
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "no concrete " + DroolsInternals.END_OPERATION_METHOD + " on " + sessionType.name()));

            List<com.sun.jdi.Location> locations = endOperation.allLineLocations();

            assertThat(locations).as("%s.%s must carry line information for a breakpoint to name",
                    DroolsInternals.SESSION_CLASS, DroolsInternals.END_OPERATION_METHOD).isNotEmpty();
        } finally {
            attachment.close();
        }
    }

    /**
     * Pins the one class the operation-boundary trigger relies on - {@code
     * InternalOperationType}, a nested enum with exactly the five constants {@code
     * OperationBoundary.OperationType} names, each a distinct object identity a breakpoint's own
     * argument value can be compared against structurally, with no invocation. The method that
     * carries one of them as its argument is pinned by the test after this one.
     */
    @Test
    void internalOperationTypeHasTheFiveConstantsThisMachineryReliesOn(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
        try {
            List<ReferenceType> types =
                    attachment.virtualMachine().classesByName(DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS);
            assertThat(types).as("%s must be loaded in the target", DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS)
                    .hasSize(1);
            ReferenceType enumType = types.get(0);

            List<String> constantNames = List.of("FIRE", "INSERT", "UPDATE", "DELETE", "SET_GLOBAL");
            java.util.Set<Object> distinctValues = new java.util.HashSet<>();
            for (String name : constantNames) {
                Field field = enumType.fieldByName(name);
                assertThat(field).as("%s must declare a constant named %s",
                        DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS, name).isNotNull();
                Object value = enumType.getValue(field);
                assertThat(value).as("%s.%s must not be null", DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS, name)
                        .isNotNull();
                distinctValues.add(value);
            }
            assertThat(distinctValues).as("all five constants must be distinct object identities")
                    .hasSize(constantNames.size());
        } finally {
            attachment.close();
        }
    }

    /**
     * What {@code --before} relies on: {@code startOperation} has a concrete override carrying line
     * information, and a breakpoint at its last line, filtered to the session instance, is hit
     * with {@code opCounter} already raised and one of the five {@code InternalOperationType}
     * constants as the first argument - the value {@code BoundaryWatch} compares by identity to
     * decide which operation is starting. A rename already fails every attach, since attaching
     * builds that watch; a reordered signature or a moved increment would not, and would leave
     * {@code --before} waiting for a match that never comes. This test fails by name on either.
     */
    @Test
    void startOperationCarriesTheOperationTypeAtItsLastLine(FixtureServiceHandle handle) throws Exception {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
        try {
            VirtualMachine vm = attachment.virtualMachine();
            ReferenceType sessionType = attachment.sessionType();
            ObjectReference sessionInstance = attachment.sessionInstance();

            List<Method> concrete = sessionType.methodsByName(DroolsInternals.START_OPERATION_METHOD).stream()
                    .filter(method -> !method.isAbstract() && !method.isBridge())
                    .toList();
            assertThat(concrete).as("%s must declare a concrete %s", DroolsInternals.SESSION_CLASS,
                    DroolsInternals.START_OPERATION_METHOD).isNotEmpty();
            List<Location> locations = concrete.get(0).allLineLocations();
            assertThat(locations).as("%s.%s must carry line information for a breakpoint to name",
                    DroolsInternals.SESSION_CLASS, DroolsInternals.START_OPERATION_METHOD).isNotEmpty();

            ReferenceType enumType = vm.classesByName(DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS).get(0);
            Set<Value> constants = new HashSet<>();
            for (String name : List.of("FIRE", "INSERT", "UPDATE", "DELETE", "SET_GLOBAL")) {
                constants.add(enumType.getValue(enumType.fieldByName(name)));
            }
            Field opCounterField = sessionType.fieldByName(DroolsInternals.OP_COUNTER_FIELD);

            StartOperationHit hit = awaitStartOperationHit(vm, sessionInstance, opCounterField,
                    locations.get(locations.size() - 1));

            assertThat(hit.firstArgument()).as("%s's first argument must be one of the five %s constants",
                    DroolsInternals.START_OPERATION_METHOD, DroolsInternals.INTERNAL_OPERATION_TYPE_CLASS)
                    .isIn(constants);
            assertThat(hit.opCounter()).as("opCounter at %s's last line", DroolsInternals.START_OPERATION_METHOD)
                    .isGreaterThanOrEqualTo(1);
        } finally {
            attachment.close();
        }
    }

    /**
     * The field names the frozen-read path relies on, pinned the identical way the test above
     * already pins {@code endOperation}/{@code opCounter}/{@code isThreadSafe} - asserting each
     * field exists on the runtime type it is actually read from, with the declared type the
     * reader assumes. <b>When this fails, the engine changed and the design needs
     * revisiting</b> - a Drools upgrade that renames or retypes any of the nine fails this test
     * by name, never as a silently empty listing three commands later.
     */
    @Test
    void theFrozenReadPathFieldNamesHaveTheShapeThisMachineryReliesOn(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();

        try {
            attachment.park(Duration.ofSeconds(5), thread -> {
                assertFrozenReadPathShape(attachment);
                return null;
            });
        } finally {
            attachment.close();
        }
    }

    private static void assertFrozenReadPathShape(JdiAttachment attachment) {
        ObjectReference sessionInstance = attachment.sessionInstance();
        ReferenceType sessionType = attachment.sessionType();

        ObjectReference entryPointsManager = fieldOfType(sessionInstance, sessionType,
                DroolsInternals.ENTRY_POINTS_MANAGER_FIELD, null);
        ObjectReference defaultEntryPoint = fieldOfType(entryPointsManager, entryPointsManager.referenceType(),
                DroolsInternals.DEFAULT_ENTRY_POINT_FIELD, "org.drools.core.common.InternalWorkingMemoryEntryPoint");
        ObjectReference objectStore = fieldOfType(defaultEntryPoint, defaultEntryPoint.referenceType(),
                DroolsInternals.OBJECT_STORE_FIELD, "org.drools.core.common.ObjectStore");

        Field sizeField = requireField(objectStore.referenceType(), DroolsInternals.OBJECT_STORE_SIZE_FIELD, "int");
        assertThat(objectStore.getValue(sizeField)).as("%s.%s", objectStore.referenceType().name(),
                DroolsInternals.OBJECT_STORE_SIZE_FIELD).isInstanceOf(IntegerValue.class);

        Field concreteStoresField = requireField(objectStore.referenceType(), DroolsInternals.CONCRETE_STORES_FIELD,
                "java.util.List");
        ObjectReference concreteStores = (ObjectReference) objectStore.getValue(concreteStoresField);
        assertThat(concreteStores).as("%s must have at least one concrete class store to walk into",
                DroolsInternals.CONCRETE_STORES_FIELD).isNotNull();

        ObjectReference firstConcreteStore = firstConcreteStore(concreteStores);
        Field storedClassField = requireField(firstConcreteStore.referenceType(), DroolsInternals.STORED_CLASS_FIELD,
                "java.lang.Class");
        assertThat(firstConcreteStore.getValue(storedClassField)).as("%s.%s", firstConcreteStore.referenceType().name(),
                DroolsInternals.STORED_CLASS_FIELD).isInstanceOf(com.sun.jdi.ClassObjectReference.class);

        ObjectReference identityMap = fieldOfType(firstConcreteStore, firstConcreteStore.referenceType(),
                DroolsInternals.IDENTITY_MAP_FIELD, null);
        Field factsField = requireField(identityMap.referenceType(), DroolsInternals.FACTS_FIELD, "java.util.Map");
        assertThat(identityMap.getValue(factsField)).as("%s.%s", identityMap.referenceType().name(),
                DroolsInternals.FACTS_FIELD).isNotNull();

        ObjectReference ruleSessionConfig = fieldOfType(sessionInstance, sessionType,
                DroolsInternals.RULE_SESSION_CONFIG_FIELD, "org.drools.core.RuleSessionConfiguration");
        Field threadSafeField = requireField(ruleSessionConfig.referenceType(), DroolsInternals.THREAD_SAFE_FIELD,
                "boolean");
        assertThat(ruleSessionConfig.getValue(threadSafeField)).as("%s.%s", ruleSessionConfig.referenceType().name(),
                DroolsInternals.THREAD_SAFE_FIELD).isInstanceOf(com.sun.jdi.BooleanValue.class);
    }

    /**
     * This module never reaches {@code CopyOnWriteArrayList} through a class name - only through
     * the JDK's own {@code array} field, read structurally by {@code WorkingMemoryReader}. Here, for the
     * one purpose of finding a concrete class store to assert {@code identityMap}'s own shape
     * against, the array is walked the identical way.
     */
    private static ObjectReference firstConcreteStore(ObjectReference concreteStores) {
        Field arrayField = requireField(concreteStores.referenceType(), "array", null);
        com.sun.jdi.ArrayReference array = (com.sun.jdi.ArrayReference) concreteStores.getValue(arrayField);
        assertThat(array).as("CopyOnWriteArrayList.array").isNotNull();
        assertThat(array.length()).as("at least one concrete class store must exist - the fixture inserts facts")
                .isGreaterThan(0);
        return (ObjectReference) array.getValue(0);
    }

    /**
     * Reads {@code fieldName} off {@code owner}, asserting first that {@code declaringType}
     * declares a field by that name with the declared type {@code expectedDeclaredTypeName} (when
     * given), then returning the value as an {@link ObjectReference} - the shape every hop in this
     * walk shares.
     */
    private static ObjectReference fieldOfType(ObjectReference owner, ReferenceType declaringType, String fieldName,
            String expectedDeclaredTypeName) {
        Field field = requireField(declaringType, fieldName, expectedDeclaredTypeName);
        Object value = owner.getValue(field);
        assertThat(value).as("%s.%s must not be null on a live session", declaringType.name(), fieldName)
                .isInstanceOf(ObjectReference.class);
        return (ObjectReference) value;
    }

    private static Field requireField(ReferenceType type, String fieldName, String expectedDeclaredTypeName) {
        Field field = type.fieldByName(fieldName);
        assertThat(field).as("%s must declare a field named %s", type.name(), fieldName).isNotNull();
        if (expectedDeclaredTypeName != null) {
            assertThat(field.typeName()).as("%s.%s's own declared type", type.name(), fieldName)
                    .isEqualTo(expectedDeclaredTypeName);
        }
        return field;
    }

    private record StartOperationHit(Value firstArgument, int opCounter) {}

    private static StartOperationHit awaitStartOperationHit(VirtualMachine vm, ObjectReference sessionInstance,
            Field opCounterField, Location lastLine) throws Exception {
        BreakpointRequest request = vm.eventRequestManager().createBreakpointRequest(lastLine);
        request.addInstanceFilter(sessionInstance);
        request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        request.enable();
        try {
            EventQueue queue = vm.eventQueue();
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline) {
                EventSet events = queue.remove(500);
                if (events == null) {
                    continue;
                }
                try {
                    for (Event event : events) {
                        if (event instanceof BreakpointEvent breakpoint) {
                            List<Value> arguments = breakpoint.thread().frame(0).getArgumentValues();
                            assertThat(arguments).as("%s's arguments", DroolsInternals.START_OPERATION_METHOD)
                                    .isNotEmpty();
                            return new StartOperationHit(arguments.get(0),
                                    readOpCounter(sessionInstance, opCounterField));
                        }
                    }
                } finally {
                    events.resume();
                }
            }
            throw new AssertionError("no " + DroolsInternals.START_OPERATION_METHOD
                    + " breakpoint was hit within 10 s on a working service");
        } finally {
            request.disable();
            drainAbandoned(vm.eventQueue());
        }
    }

    /** An event raised before the disable took effect would leave the service's thread suspended. */
    private static void drainAbandoned(EventQueue queue) throws InterruptedException {
        EventSet events;
        while ((events = queue.remove(100)) != null) {
            events.resume();
        }
    }

    private record OpCounterAtEntryAndExit(int atEntry, int atExit) {}

    /**
     * {@code opCounter} is a {@code java.util.concurrent.atomic.AtomicInteger}, not a raw
     * {@code int} - measured here, not assumed: reading it structurally means one more hop, into
     * the boxed object's own {@code value} field, which is a JDK class's field name rather than a
     * Drools one and so is not itself a {@link DroolsInternals} entry.
     */
    private static int readOpCounter(ObjectReference sessionInstance, Field opCounterField) {
        ObjectReference atomicInteger = (ObjectReference) sessionInstance.getValue(opCounterField);
        Field valueField = atomicInteger.referenceType().fieldByName("value");
        return ((IntegerValue) atomicInteger.getValue(valueField)).value();
    }

    private static OpCounterAtEntryAndExit observeOpCounterAcrossOneEndOperationCall(VirtualMachine vm,
            ReferenceType sessionType, ObjectReference sessionInstance, Field opCounterField) {
        EventRequestManager erm = vm.eventRequestManager();
        MethodEntryRequest entryRequest = erm.createMethodEntryRequest();
        entryRequest.addClassFilter(sessionType);
        entryRequest.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        MethodExitRequest exitRequest = erm.createMethodExitRequest();
        exitRequest.addClassFilter(sessionType);
        exitRequest.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);

        entryRequest.enable();
        exitRequest.enable();
        try {
            Integer atEntry = null;
            Integer atExit = null;
            EventQueue queue = vm.eventQueue();
            while (atEntry == null || atExit == null) {
                EventSet events;
                try {
                    events = queue.remove();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while observing opCounter", e);
                }
                try {
                    for (Event event : events) {
                        if (atEntry == null && event instanceof MethodEntryEvent entryEvent
                                && entryEvent.method().name().equals(DroolsInternals.END_OPERATION_METHOD)) {
                            atEntry = readOpCounter(sessionInstance, opCounterField);
                        } else if (atEntry != null && atExit == null && event instanceof MethodExitEvent exitEvent
                                && exitEvent.method().name().equals(DroolsInternals.END_OPERATION_METHOD)) {
                            atExit = readOpCounter(sessionInstance, opCounterField);
                        }
                    }
                } finally {
                    events.resume();
                }
            }
            return new OpCounterAtEntryAndExit(atEntry, atExit);
        } finally {
            entryRequest.disable();
            exitRequest.disable();
        }
    }
}
