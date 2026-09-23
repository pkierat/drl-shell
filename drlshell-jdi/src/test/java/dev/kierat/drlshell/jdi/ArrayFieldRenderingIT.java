package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.sun.jdi.ObjectReference;
import com.sun.jdi.StringReference;
import com.sun.jdi.Value;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * A defect, pinned where it was found: <b>the two render paths disagree about an array-valued
 * field, and the parked one throws.</b>
 *
 * <p>{@link ValueRendering#frozenRenderer} - the frozen path - handles an {@code ArrayReference}
 * explicitly, bounded by {@code MAX_ARRAY_ELEMENTS}. {@link ValueRendering#render} - the parked
 * path - does not: {@code ArrayReference} is an {@code ObjectReference}, so it falls into the
 * {@code toString()} branch, and {@code ArrayType} answers no such method. {@code
 * JdiInvoke.soleMethod} then throws {@code IllegalStateException}, which is not one of the three
 * engine exceptions {@code Shell.execute} maps - so it reaches the author as
 * {@code Outcome.InternalError}, telling them to report a shell bug for an ordinary domain fact.
 *
 * <p>Reachable by any fact carrying an array field - {@code byte[] payload}, {@code String[] tags}
 * - and by a bare {@code java.lang.String} inserted as a fact. Found while measuring something
 * else, not by any scenario: every fixture in this module until now declared only
 * {@code String}/primitive/enum/object fields.
 *
 * <p><b>A second thing this exposed, worth its own repair.</b> The array reached first here is
 * {@code java.io.ObjectStreamField[]} - {@code String.serialPersistentFields}, a <em>static</em>
 * field - because {@link WorkingMemoryReader#readAllFields} reads
 * {@code referenceType().fields()}, which includes statics. So a fact's snapshot carries its
 * class's static fields alongside its own state, paying a round trip and a {@code toString()}
 * invocation for each. Harmless-looking on a declared Drools type, which has few; not harmless on
 * a domain class with constants.
 *
 * <p>These tests assert the behaviour as it <em>is</em>, so they go red the moment it is fixed -
 * which is the point. The fix is to give {@code render} the array branch its structural
 * counterpart already has; when that lands, the first test's expectation becomes the rendering and
 * the second one's becomes redundant.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ArrayFieldRenderingIT {

    @Test
    void theParkedPathThrowsOnAnArrayValuedField() throws Exception {
        withOneStringFact((attachment, fact) ->
                assertThatThrownBy(() -> attachment.park(Duration.ofSeconds(10), thread -> {
                    for (Value value : WorkingMemoryReader.readAllFields(fact).values()) {
                        ValueRendering.render(value, thread);
                    }
                    return null;
                }))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("[]")
                        .hasMessageContaining("toString"));
    }

    @Test
    void theFrozenPathRendersTheSameFieldFine() throws Exception {
        withOneStringFact((attachment, fact) -> {
            List<String> rendered = attachment.frozenAtQuiescence(Duration.ofSeconds(5), () -> {
                java.util.function.Function<Value, String> renderer = ValueRendering.frozenRenderer(fact);
                return WorkingMemoryReader.readAllFields(fact).values().stream().map(renderer).toList();
            });
            System.out.println("frozen rendering of a String fact's fields: " + rendered);
            assertThat(rendered).isNotEmpty();
            assertThat(rendered).allSatisfy(value -> assertThat(value).isNotBlank());
        });
    }

    private interface Probe {
        void run(JdiAttachment attachment, ObjectReference fact);
    }

    /**
     * One {@code java.lang.String} fact, inserted through the transport's own park once the
     * fixture's active window has closed - past it the fixture only calls {@code fireAllRules()},
     * so it still offers a park but never re-runs its own fact-count invariant, which this extra
     * fact would otherwise break.
     */
    private void withOneStringFact(Probe probe) throws Exception {
        int factCount = 5;
        long periodMillis = 2;
        long activeForMillis = factCount * periodMillis + 500;

        try (FixtureServiceHandle handle =
                FixtureServiceHandle.start(periodMillis, factCount, activeForMillis, true)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                Thread.sleep(activeForMillis + 1500);

                attachment.park(Duration.ofSeconds(10), thread -> {
                    StringReference probeValue =
                            attachment.sessionInstance().virtualMachine().mirrorOf("array-field-probe");
                    probeValue.disableCollection();
                    JdiInvoke.invoke(attachment.sessionInstance(), thread,
                            DroolsInternals.INSERT_METHOD, 1, List.of(probeValue));
                    return null;
                });

                ObjectReference stringFact = attachment.frozenAtQuiescence(Duration.ofSeconds(5), () -> {
                    for (ObjectReference fact : WorkingMemoryReader.readAllFactReferencesFrozen(
                            attachment.sessionInstance(), 10_000)) {
                        if (fact.referenceType().name().equals("java.lang.String")) {
                            return fact;
                        }
                    }
                    throw new IllegalStateException("the probe String fact was not found");
                });

                probe.run(attachment, stringFact);
            } finally {
                attachment.close();
            }
        }
    }
}
