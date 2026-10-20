package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ThreadReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Primitive;

/**
 * A regression test for the hazard {@code Park}'s own class Javadoc names: {@code endOperation}
 * is a pure delegate on {@code StatefulKnowledgeSessionForRHS} - the object a rule's own
 * consequence sees - so a consequence that calls back into the session ({@code update($p)},
 * here) raises a <em>nested</em> exit of the identical method, on the identical class, while the
 * outer {@code fireAllRules} is still in progress.
 *
 * <p><b>Why this needed a second design.</b> A first attempt drove the nested call by explicitly
 * invoking {@code fireAllRules} from this test's own side - and never observed the hazard,
 * because {@code Park} disables its own request for the whole duration of any invocation it
 * makes (the identical mechanism that prevents a deadlock {@code JdiAttachment.attach} once hit). Whatever happens
 * <em>inside</em> a call this module invokes generates no events at all - the hazard can only
 * come from the target's <em>own</em> independent activity, generated while this side is merely
 * waiting, request enabled, nobody invoking anything yet. The fixture's {@code "echo"} rule is
 * therefore in the <em>default</em> agenda group, fired automatically by the fixture's own tick
 * (`tickWhenQuiescent`), never by anything this test calls directly.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class NestedOperationParkIT {

    @Test
    void aNestedEndOperationExitFromARuleConsequenceIsNeverMistakenForQuiescence() throws Exception {
        int windowSize = 5;
        long activeForMillis = windowSize * 2L + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(2, windowSize, activeForMillis, true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 1500));

                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class),
                        Capability.Mode.READ_WRITE);

                // Many independent rounds, each inserting one fresh trigger fact (its own object
                // identity - "no-loop" caps it at exactly one firing) and then immediately
                // busy-polling: the fixture's own next tick, on its own ~2ms schedule, is what
                // fires "echo" and its nested update() - starting the poll right after the insert
                // returns gives the best chance of that firing landing inside this test's own
                // observation window rather than before it. Spread over many rounds rather than
                // one big insert-then-poll phase, since inserting many facts up front lets the
                // fixture's own ticks fire most of them before a single, later poll phase ever
                // starts watching.
                for (int round = 0; round < 40; round++) {
                    engine.insert("Person(name = \"echo-trigger\", age = " + round + ")");
                    for (int poll = 0; poll < 8; poll++) {
                        attachment.park(Duration.ofSeconds(2), thread -> {
                            assertOpCounterIsZero(attachment, thread);
                            return null;
                        });
                    }
                }
            } finally {
                attachment.close();
            }
        }
    }

    /**
     * Reads {@code opCounter} directly, independent of {@code Park}'s own {@code
     * isGenuinelyQuiescent} - this test's own oracle, not a call into the code it exists to
     * check.
     */
    private static void assertOpCounterIsZero(JdiAttachment attachment, ThreadReference thread) {
        Field opCounterField = attachment.sessionType().fieldByName("opCounter");
        ObjectReference atomicInteger = (ObjectReference) attachment.sessionInstance().getValue(opCounterField);
        Field valueField = atomicInteger.referenceType().fieldByName("value");
        int value = ((IntegerValue) atomicInteger.getValue(valueField)).value();
        assertThat(value).as("opCounter at the instant Park handed back a supposedly-quiescent thread").isZero();
    }

    private static void sleepUninterruptibly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
