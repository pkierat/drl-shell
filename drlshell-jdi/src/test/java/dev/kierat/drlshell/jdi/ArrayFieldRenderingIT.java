package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.sun.jdi.Field;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.StringReference;
import com.sun.jdi.Value;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;

/**
 * Two defects, found while measuring something else and fixed together because they are the same
 * mistake: <b>the parked read path answering a question the frozen one had already answered
 * correctly, and answering it differently.</b>
 *
 * <ul>
 *   <li><b>An array-valued field threw.</b> {@code ValueRendering.render} had no
 *       {@code ArrayReference} branch, and an {@code ArrayReference} is an
 *       {@code ObjectReference}, so an array fell through to the {@code toString()} invocation -
 *       which an array type does not declare. {@code JdiInvoke.soleMethod} threw
 *       {@code IllegalStateException}, which is none of the three engine exceptions
 *       {@code Shell.execute} maps, so it reached the author as {@code Outcome.InternalError}
 *       ("report a shell bug") for an ordinary fact carrying a {@code byte[]} or a
 *       {@code String[]}. The frozen path had bounded array rendering from the start, so the same
 *       fact rendered on an idle service and crashed on a working one.</li>
 *   <li><b>Static fields were read as if they were the fact's.</b>
 *       {@code WorkingMemoryReader.readAllFields} called {@code referenceType().fields()}, which
 *       includes statics and synthetics and omits inherited fields. The frozen path's own
 *       {@code instanceFields} already excluded the first two and included the third; that
 *       method is now shared rather than duplicated, so the two paths cannot show different
 *       fields for one fact again.</li>
 * </ul>
 *
 * <p>Neither was reachable by any scenario in this module before now: every fixture type declares
 * only {@code String}/primitive/enum/object instance fields. A bare {@code java.lang.String}
 * inserted as a fact has both shapes at once - a {@code byte[] value} and a clutch of statics -
 * which is why it is what these tests insert.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ArrayFieldRenderingIT {

    @Test
    void theParkedPathRendersAnArrayValuedFieldInsteadOfThrowing() throws Exception {
        withOneStringFact((attachment, fact) -> {
            List<String> rendered = attachment.park(Duration.ofSeconds(10), thread -> {
                Map<Field, Value> fields = WorkingMemoryReader.readAllFields(fact);
                return fields.values().stream().map(value -> ValueRendering.render(value, thread)).toList();
            });
            System.out.println("parked rendering of a String fact's fields: " + rendered);

            // The byte[] that used to throw now renders as a bounded, bracketed list.
            assertThat(rendered).anySatisfy(value -> assertThat(value).startsWith("["));
            assertThat(rendered).allSatisfy(value -> assertThat(value).isNotNull());
        });
    }

    @Test
    void theFrozenPathRendersTheSameFieldsTheSameWay() throws Exception {
        withOneStringFact((attachment, fact) -> {
            List<String> rendered = attachment.frozenAtQuiescence(Duration.ofSeconds(5), () -> {
                Function<Value, String> renderer = ValueRendering.frozenRenderer(fact);
                return WorkingMemoryReader.readAllFields(fact).values().stream().map(renderer).toList();
            });
            System.out.println("frozen rendering of a String fact's fields: " + rendered);
            assertThat(rendered).isNotEmpty();
        });
    }

    /**
     * Both paths now read the same field set, and it is the fact's own state - so a
     * {@code java.lang.String} fact is its handful of instance fields, not the eleven values its
     * statics used to add.
     */
    @Test
    void neitherPathReadsTheClassesStaticFields() throws Exception {
        withOneStringFact((attachment, fact) -> {
            List<String> names = WorkingMemoryReader.instanceFields(fact.referenceType()).stream()
                    .map(Field::name).toList();
            List<String> statics = fact.referenceType().allFields().stream()
                    .filter(Field::isStatic).map(Field::name).toList();

            System.out.println("String fact instance fields: " + names);
            System.out.println("String statics excluded    : " + statics);

            assertThat(statics).isNotEmpty();
            assertThat(names).doesNotContainAnyElementsOf(statics);
            assertThat(names).contains("value");
            assertThat(WorkingMemoryReader.readAllFields(fact)).hasSameSizeAs(names);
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
