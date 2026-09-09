package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.LongValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * {@code T-9} of {@code docs/tasks/M20/jdi-machinery.adoc}: {@code Q-18}'s own outstanding
 * obligation, before any write primitive ships. Not a change - a measurement, whose output is a
 * decision entry folded into {@code docs/epic-g-engines-the-shell-does-not-own.adoc}'s own
 * {@code Q-1} continuation: is mutating invocation at the park safe, and what does the hold cost
 * when the invoked code is {@code insert}/{@code fireAllRules} rather than a harmless read.
 *
 * <p>{@code Q-1}'s <em>other</em> question - the unbounded-block hazard, when invoked code needs
 * a monitor another thread holds - is not re-measured here with a live demonstration: this
 * module already produced one, first-hand, in {@code T-2} (the {@code JdiAttachment.attach}
 * deadlock, confirmed via {@code jstack} - {@code ObjectReference.invokeMethod} blocked forever,
 * no exception, no timeout). Deliberately not reproduced a second time with a synthetic hang:
 * doing so safely would mean invoking from a background thread while {@link Park}'s own
 * resume/disable bookkeeping proceeds on the caller's thread, concurrently touching the same
 * suspended target thread - a real hazard to this test suite's own stability for a symptom
 * already observed and already recorded. The write-side conclusion is reasoned from that
 * evidence rather than measured a second time: a real connector's write path needs its own
 * external bound (a watchdog, since none exists at the JDI level) before it invokes anything
 * whose blocking behaviour it does not control - which is exactly what a rule's own consequence
 * code is.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class WriteAtParkSpikeIT {

    private static final String PERSON_CLASS = "fixture.Person";

    @Test
    void manyMutatingInvocationsAtTheParkLeaveNoLostOrTornState() throws Exception {
        // Active only long enough to fill its own window and settle, then ticks on a harmless
        // fireAllRules() forever (T-5's own pattern) - the fixture's own doOneUnitOfWork, and the
        // invariant check inside it, never runs again once quiescent. That matters here for a
        // reason T-5 did not have: every fact this test inserts from outside is invisible to the
        // fixture's own window bookkeeping, so the fixture's own invariant would otherwise
        // (correctly) start reporting violations the moment an externally-inserted fact made
        // getFactCount() disagree with a window it never touched - a defect in this test's own
        // setup, not evidence against write safety. Safety is judged instead by the fact count
        // this test itself expects, growing by exactly one per successful round.
        int windowSize = 20;
        long activeForMillis = windowSize * 2L + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(2, windowSize, activeForMillis, true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 1500));
                long startingCount = attachment.park(Duration.ofSeconds(5),
                        thread -> invokeGetFactCount(attachment.sessionInstance(), thread));
                assertThat(startingCount).isEqualTo(windowSize);

                int rounds = 50;
                long totalHeldNanos = 0;
                for (int i = 1; i <= rounds; i++) {
                    long startNanos = System.nanoTime();
                    long factCountAfterInsertAndFire = attachment.park(Duration.ofSeconds(5),
                            thread -> insertOnePersonAndFire(attachment.virtualMachine(), thread));
                    totalHeldNanos += System.nanoTime() - startNanos;
                    assertThat(factCountAfterInsertAndFire).as("fact count after round %d", i)
                            .isEqualTo(startingCount + i);
                }
                System.out.printf("T-9 measurement: %d insert+fire rounds, mean hold %.2f ms%n",
                        rounds, (totalHeldNanos / (double) rounds) / 1_000_000.0);
            } finally {
                attachment.close();
            }
        }
    }

    private static void sleepUninterruptibly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static long invokeGetFactCount(ObjectReference sessionInstance, ThreadReference thread) {
        return ((LongValue) JdiInvoke.invokeNoArg(sessionInstance, thread, "getFactCount")).value();
    }

    /**
     * Constructs a new {@code Person} remotely ({@code ClassType.newInstance}), writes its fields
     * structurally ({@code ObjectReference.setValue} - no invocation needed for a plain field
     * write), then invokes {@code session.insert} and {@code session.fireAllRules()} - both
     * genuine mutations, both on the one suspended thread the park already holds.
     */
    private static long insertOnePersonAndFire(VirtualMachine vm, ThreadReference thread) {
        ReferenceType personType = vm.classesByName(PERSON_CLASS).get(0);
        ClassType personClass = (ClassType) personType;
        Method constructor = JdiInvoke.soleMethod(personType, "<init>", 0);
        ObjectReference person = newInstance(personClass, thread, constructor);

        Field nameField = personType.fieldByName("name");
        Field ageField = personType.fieldByName("age");
        setValue(person, nameField, vm.mirrorOf("spike"));
        setValue(person, ageField, vm.mirrorOf(99));

        ObjectReference session = sessionInstanceOf(vm);
        JdiInvoke.invoke(session, thread, "insert", 1, List.of(person));
        Value factCount = JdiInvoke.invokeNoArg(session, thread, "getFactCount");
        JdiInvoke.invokeNoArg(session, thread, "fireAllRules");
        return ((LongValue) factCount).value();
    }

    private static ObjectReference sessionInstanceOf(VirtualMachine vm) {
        ReferenceType sessionType = vm.classesByName(DroolsInternals.SESSION_CLASS).get(0);
        return sessionType.instances(0).get(0);
    }

    private static ObjectReference newInstance(ClassType type, ThreadReference thread, Method constructor) {
        try {
            return type.newInstance(thread, constructor, List.of(), ObjectReference.INVOKE_SINGLE_THREADED);
        } catch (Exception e) {
            throw new IllegalStateException("could not construct a new " + type.name(), e);
        }
    }

    private static void setValue(ObjectReference target, Field field, Value value) {
        try {
            target.setValue(field, value);
        } catch (Exception e) {
            throw new IllegalStateException("could not set " + field.name(), e);
        }
    }
}
