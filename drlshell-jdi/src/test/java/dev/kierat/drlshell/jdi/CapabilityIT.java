package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceExtension;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-8}: proves {@link Capability}'s own logic against a real, live attachment - a
 * maximally generous connector declaration still never offers a write, in either mode, because
 * this machinery's own upper bound excludes them regardless.
 */
@ExtendWith(FixtureServiceExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class CapabilityIT {

    @Test
    void aReadOnlyAttachmentOffersReadsAndDeclinesEveryWrite(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
        try {
            Set<Primitive> declaredEverything = EnumSet.allOf(Primitive.class);
            JdiEngine readOnly = new JdiEngine(attachment, declaredEverything, Capability.Mode.READ_ONLY);

            assertThat(readOnly.supports(Primitive.FACTS)).isTrue();
            assertThat(readOnly.supports(Primitive.TYPES)).isTrue();
            for (Primitive write : writePrimitives()) {
                assertThat(readOnly.supports(write)).as("%s under READ_ONLY", write).isFalse();
            }
        } finally {
            attachment.close();
        }
    }

    @Test
    void aReadWriteAttachmentStillDeclinesEveryWriteUntilTheSpikeShipsThem(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
        try {
            Set<Primitive> declaredEverything = EnumSet.allOf(Primitive.class);
            JdiEngine readWrite = new JdiEngine(attachment, declaredEverything, Capability.Mode.READ_WRITE);

            for (Primitive write : writePrimitives()) {
                assertThat(readWrite.supports(write)).as("%s under READ_WRITE, T-9/T-10 not yet shipped", write)
                        .isFalse();
            }
        } finally {
            attachment.close();
        }
    }

    private static Set<Primitive> writePrimitives() {
        return Set.of(Primitive.INSERT, Primitive.UPDATE, Primitive.DELETE, Primitive.FIRE,
                Primitive.FIRE_AGENDA_GROUP, Primitive.SET_GLOBAL, Primitive.INSTALL, Primitive.REMOVE);
    }
}
