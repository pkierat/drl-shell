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
 * Proves {@link Capability}'s own logic against a real, live attachment - a maximally generous
 * connector declaration offers exactly what this machinery can perform: every read in either mode,
 * the six writes in read-write only, and never a primitive it does not implement.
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

    /**
     * Corrected when the generic connector shipped. This test asserted that a read-write
     * attachment declines every write "until the spike ships them" - but the spike had already run
     * and six of them had already shipped on {@link JdiEngine}; only {@link Capability}'s own
     * set was never filled in. The assertion was pinning an oversight as though it were the
     * intent, which is what a test over this machinery's own capability must never do.
     */
    @Test
    void aReadWriteAttachmentOffersTheWritesThisMachineryImplementsAndNoOthers(FixtureServiceHandle handle) {
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
        try {
            Set<Primitive> declaredEverything = EnumSet.allOf(Primitive.class);
            JdiEngine readWrite = new JdiEngine(attachment, declaredEverything, Capability.Mode.READ_WRITE);

            for (Primitive write : implementedWritePrimitives()) {
                assertThat(readWrite.supports(write)).as("%s under READ_WRITE, implemented", write)
                        .isTrue();
            }
            for (Primitive never : Set.of(Primitive.INSTALL, Primitive.REMOVE)) {
                assertThat(readWrite.supports(never)).as("%s, never implemented by this machinery", never)
                        .isFalse();
            }
        } finally {
            attachment.close();
        }
    }

    private static Set<Primitive> implementedWritePrimitives() {
        return Set.of(Primitive.INSERT, Primitive.UPDATE, Primitive.DELETE, Primitive.FIRE,
                Primitive.FIRE_AGENDA_GROUP, Primitive.SET_GLOBAL);
    }

    private static Set<Primitive> writePrimitives() {
        return Set.of(Primitive.INSERT, Primitive.UPDATE, Primitive.DELETE, Primitive.FIRE,
                Primitive.FIRE_AGENDA_GROUP, Primitive.SET_GLOBAL, Primitive.INSTALL, Primitive.REMOVE);
    }
}
