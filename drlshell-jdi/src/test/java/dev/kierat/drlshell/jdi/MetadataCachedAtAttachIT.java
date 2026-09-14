package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.QueryDescriptor;
import dev.kierat.drlshell.spi.RuleDescriptor;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@code M21} / {@code d-metadata} / {@code T-6}: {@code types}/{@code rules}/{@code queries}/
 * {@code globals} are read once, while the fixture is still active (at {@link JdiEngine}
 * construction), and cached for the attachment's whole life - delivering {@code D-29}'s own
 * deferred {@code d-park} ideal for exactly these four primitives. The proof is behavioural, not
 * a mock call count: a rule base changes only when someone updates it and this transport offers
 * no way to, so if every call still reparked, a fixture driven genuinely idle afterward would
 * fail every one of these calls with {@code EngineIdleException} - it does not, repeatedly.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class MetadataCachedAtAttachIT {

    @Test
    void metadataIsCachedAtConstructionAndSurvivesTheFixtureGoingIdle() throws Exception {
        int windowSize = 5;
        long activeForMillis = windowSize * 2L + 500;
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(2, windowSize, activeForMillis)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(5));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();

            try {
                // Constructed while the fixture is still active - this is the one read.
                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class),
                        Capability.Mode.READ_WRITE);

                sleepUninterruptibly(Duration.ofMillis(activeForMillis + 1500));

                for (int round = 0; round < 3; round++) {
                    List<TypeDescriptor> types = engine.types();
                    assertThat(types).as("round %d", round).extracting(TypeDescriptor::name).contains("Person");

                    List<RuleDescriptor> rules = engine.rules();
                    assertThat(rules).as("round %d", round).extracting(RuleDescriptor::name).contains("grownups");

                    List<QueryDescriptor> queries = engine.queries();
                    assertThat(queries).as("round %d", round).extracting(QueryDescriptor::name).contains("adults");

                    List<GlobalDescriptor> globals = engine.globals();
                    assertThat(globals).as("round %d", round)
                            .anySatisfy(global -> assertThat(global.name()).isEqualTo("label"));
                }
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
}
