package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.EngineStaleReferenceException;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-7} / {@code d-ids}: a {@code $N} is an object identity in the target, and a
 * generation is a session identity. Reads a fact, restarts the fixture entirely (a new process,
 * a new session, a new port), reattaches, and asserts the old reference is reported stale rather
 * than as an ordinary "not found" - the exact shape {@code US-42}'s tenth scenario names and
 * {@code Y10} repaired on the shell side, now proved on the transport side.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class IdsAndGenerationsIT {

    @Test
    void aReferenceMintedBeforeARestartIsReportedStaleNotAbsent() throws Exception {
        FactRef staleRef;
        try (FixtureServiceHandle firstHandle = FixtureServiceHandle.start()) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", firstHandle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
            try {
                List<FactSnapshot> facts = engine.facts(null);
                assertThat(facts).isNotEmpty();
                staleRef = facts.get(0).ref();
            } finally {
                attachment.close();
            }
        }

        try (FixtureServiceHandle secondHandle = FixtureServiceHandle.start()) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", secondHandle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
            try {
                assertThatThrownBy(() -> engine.fact(staleRef)).isInstanceOf(EngineStaleReferenceException.class);
            } finally {
                attachment.close();
            }
        }
    }

    @Test
    void anIdNeverMintedUnderTheCurrentGenerationIsStillAnOrdinaryDecline() throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start()) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
            try {
                FactRef neverMinted = new FactRef(Integer.MAX_VALUE, engine.engineGeneration().orElseThrow());
                assertThat(engine.fact(neverMinted)).isEmpty();
            } finally {
                attachment.close();
            }
        }
    }
}
