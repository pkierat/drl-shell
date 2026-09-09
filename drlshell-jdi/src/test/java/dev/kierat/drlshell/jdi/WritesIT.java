package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.FireReport;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-10}: {@code insert}/{@code update}/{@code delete}/{@code setGlobal}/{@code fire}/
 * {@code fireAgendaGroup} against the fixture. Each attachment is quiesced first (T-5's own
 * pattern) so the fixture's own invariant check never runs again once these tests start writing
 * facts it never bookkeeps - the check is instead the fixture's own reported violation count,
 * asserted zero at the end of every test, and the exact fact/field values these primitives
 * themselves answer.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class WritesIT {

    private static final int WINDOW_SIZE = 5;
    private static final long ACTIVE_FOR_MILLIS = WINDOW_SIZE * 2L + 500;

    private FixtureServiceHandle handle;
    private JdiAttachment attachment;
    private JdiEngine engine;

    @BeforeEach
    void attachToAQuiescedFixture() throws Exception {
        handle = FixtureServiceHandle.start(2, WINDOW_SIZE, ACTIVE_FOR_MILLIS, true);
        sleepUninterruptibly(Duration.ofMillis(ACTIVE_FOR_MILLIS + 1500));
        AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
        assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
        attachment = ((AttachOutcome.Attached) outcome).attachment();
        engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class), Capability.Mode.READ_WRITE);
    }

    @AfterEach
    void detachAndCheckInvariant() {
        if (attachment != null) {
            attachment.close();
        }
        if (handle != null) {
            handle.stopAndAwaitReport();
            assertThat(handle.violations()).isZero();
            handle.close();
        }
    }

    @Test
    void insertConstructsAndInsertsAFact() {
        Optional<FactSnapshot> inserted = engine.insert("Person(name = \"Zoe\", age = 40)");

        assertThat(inserted).isPresent();
        assertThat(inserted.get().typeName()).isEqualTo("Person");
        assertThat(fieldValue(inserted.get(), "name")).isEqualTo("\"Zoe\"");
        assertThat(fieldValue(inserted.get(), "age")).isEqualTo("40");

        assertThat(engine.facts(null)).hasSize(WINDOW_SIZE + 1);
    }

    @Test
    void updateReplacesAFactsFields() {
        FactSnapshot inserted = engine.insert("Person(name = \"Zoe\", age = 40)").orElseThrow();

        Optional<FactSnapshot> updated = engine.update(inserted.ref(), "Person(name = \"Zoe\", age = 41)");

        assertThat(updated).isPresent();
        assertThat(fieldValue(updated.get(), "age")).isEqualTo("41");
        assertThat(engine.facts(null)).hasSize(WINDOW_SIZE + 1);
    }

    @Test
    void updateWithTheIdenticalValueIsANoOpDecline() {
        FactSnapshot inserted = engine.insert("Person(name = \"Zoe\", age = 40)").orElseThrow();

        Optional<FactSnapshot> updated = engine.update(inserted.ref(), "Person(name = \"Zoe\", age = 40)");

        assertThat(updated).isEmpty();
    }

    @Test
    void updateMayNotChangeAFactsType() {
        FactSnapshot inserted = engine.insert("Person(name = \"Zoe\", age = 40)").orElseThrow();

        assertThatThrownBy(() -> engine.update(inserted.ref(), "Marker()"))
                .isInstanceOf(EngineRefusedException.class);
    }

    @Test
    void deleteRetractsALiveFact() {
        FactSnapshot inserted = engine.insert("Person(name = \"Zoe\", age = 40)").orElseThrow();

        boolean deleted = engine.delete(inserted.ref());

        assertThat(deleted).isTrue();
        assertThat(engine.facts(null)).hasSize(WINDOW_SIZE);
        assertThat(engine.fact(inserted.ref())).isEmpty();
    }

    @Test
    void deleteOfAnUnknownHandleAnswersFalse() {
        FactRef neverMinted = new FactRef(Integer.MAX_VALUE, engine.engineGeneration().orElseThrow());

        assertThat(engine.delete(neverMinted)).isFalse();
    }

    @Test
    void setGlobalAssignsAndReadsBackTheNewValue() {
        Optional<String> rendered = engine.setGlobal("label", "\"reassigned\"");

        assertThat(rendered).contains("\"reassigned\"");
        assertThat(engine.globals()).anySatisfy(
                global -> assertThat(global.renderedValue()).isEqualTo("\"reassigned\""));
    }

    @Test
    void fireRunsWithoutError() {
        Optional<FireReport> report = engine.fire(-1);

        assertThat(report).isPresent();
        assertThat(report.get()).isInstanceOf(FireReport.Completed.class);
    }

    @Test
    void fireAgendaGroupDrainsOnlyThatGroup() {
        engine.insert("Person(name = \"Grownup\", age = 30)");

        Optional<FireReport> report = engine.fireAgendaGroup("reporting");

        assertThat(report).isPresent();
        FireReport.Completed completed = (FireReport.Completed) report.get();
        assertThat(completed.total()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void anExpressionOutsideTheLiteralSubsetIsRefusedAndNothingChanges() {
        int before = engine.facts(null).size();

        assertThatThrownBy(() -> engine.insert("Person(name = computeName())"))
                .isInstanceOf(EngineRefusedException.class);

        assertThat(engine.facts(null)).hasSize(before);
    }

    private static String fieldValue(FactSnapshot snapshot, String fieldName) {
        return snapshot.fields().stream()
                .filter(f -> f.name().equals(fieldName))
                .findFirst()
                .orElseThrow()
                .renderedValue();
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
