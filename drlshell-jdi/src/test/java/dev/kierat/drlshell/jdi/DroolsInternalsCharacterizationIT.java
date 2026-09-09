package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.MethodEntryEvent;
import com.sun.jdi.event.MethodExitEvent;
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
 * {@code T-3} / {@code d-pin} of {@code docs/tasks/M20/jdi-machinery.adoc}: {@code
 * endOperation}, {@code opCounter} and {@code isThreadSafe} are {@code drools-core} internals
 * with no compiler watching them ({@code Q-18}, {@code C-15}'s own precedent), so an upgrade must
 * break this test <em>by name</em> rather than surface as a confusing hang or refusal three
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
