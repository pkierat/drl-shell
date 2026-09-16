package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.Primitive;

/**
 * The defect a real service found on 2026-09-14, and the bound the repair ships with. {@code
 * D-30} had named "a field whose value is a genuine object" as something a frozen read refuses
 * rather than misrenders, and named it unmeasured - every fixture and every scenario {@code M21}
 * proved reads a type with only {@code String}/primitive fields. Measured against a real domain
 * model it is not a reduced answer but no answer at all: one object-valued field aborted the
 * whole {@code /facts} listing, and did it as {@code Outcome.InternalError} ("this is a bug,
 * please report it") rather than as anything the author could act on.
 *
 * <p>The fixture is the oracle, as everywhere else in this module: it is what declared {@code
 * Person}'s five fields and built the three-deep {@code PersonId} chain each of these asserts
 * against. Every read here goes through {@link JdiEngine#facts} rather than through {@link
 * ValueRendering} directly, so what is pinned is the path the author's own {@code /facts} takes -
 * {@code d-order}'s park attempt failing on a genuinely idle target and falling to the frozen
 * walk.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class FrozenValueRenderingIT {

    private static final int FACTS = 3;
    private static final long PERIOD_MILLIS = 2;
    private static final long ACTIVE_FOR_MILLIS = FACTS * PERIOD_MILLIS + 500;

    @Test
    void aFrozenListingRendersEveryFieldShapeAndCompletes() throws Exception {
        withIdleFixture(engine -> {
            List<FactSnapshot> facts = engine.facts(null);

            assertThat(facts).hasSize(FACTS);
            for (FactSnapshot fact : facts) {
                assertThat(fact.typeName()).isEqualTo("Person");
                assertThat(fact.fields()).extracting(FactSnapshot.Field::name)
                        .containsExactlyInAnyOrder("name", "age", "score", "day", "id");
                assertThat(fieldValue(fact, "name")).startsWith("\"p").endsWith("\"");
                assertThat(fieldValue(fact, "age")).containsOnlyDigits();
                assertThat(fieldValue(fact, "score")).isEqualTo("42");
                assertThat(fieldValue(fact, "day")).isEqualTo("MONDAY");
            }
        });
    }

    @Test
    void anObjectValuedFieldRendersItsOwnFieldsRatherThanBeingRefused() throws Exception {
        withIdleFixture(engine -> {
            FactSnapshot fact = engine.facts(null).get(0);
            String name = fieldValue(fact, "name").replace("\"", "");

            assertThat(fieldValue(fact, "id"))
                    .startsWith("PersonId{")
                    .contains("value=\"id-" + name + "\"");
        });
    }

    @Test
    void aCycleBackToTheFactIsNamedRatherThanWalkedAgain() throws Exception {
        withIdleFixture(engine -> {
            FactSnapshot fact = engine.facts(null).get(0);

            // PersonId.owner is the very Person being rendered - a depth bound alone would
            // render the whole fact a second time inside its own field listing.
            assertThat(fieldValue(fact, "id")).contains("owner=<cycle>");
        });
    }

    @Test
    void aChainDeeperThanTheBoundIsNamedRatherThanExpanded() throws Exception {
        withIdleFixture(engine -> {
            FactSnapshot fact = engine.facts(null).get(0);
            String name = fieldValue(fact, "name").replace("\"", "");
            String rendered = fieldValue(fact, "id");

            // id (depth 1) and id.parent (depth 2) are expanded; id.parent.parent is past the
            // bound and is named by type alone.
            assertThat(rendered).contains("value=\"id-" + name + "^1\"");
            assertThat(rendered).doesNotContain("value=\"id-" + name + "^2\"");
            assertThat(rendered).contains("PersonId{...}");
        });
    }

    @Test
    void anUnsetObjectFieldIsNullNotAnEmptyRendering() throws Exception {
        withIdleFixture(engine -> {
            FactSnapshot fact = engine.facts(null).get(0);

            // PersonId.parent.owner is never set by the fixture.
            assertThat(fieldValue(fact, "id")).contains("owner=null");
        });
    }

    private static String fieldValue(FactSnapshot fact, String name) {
        return fact.fields().stream()
                .filter(field -> name.equals(field.name()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no field named " + name))
                .renderedValue();
    }

    private interface EngineAssertion {
        void run(JdiEngine engine);
    }

    /**
     * A fixture that has stopped calling its session entirely, so {@code d-order}'s park attempt
     * can never succeed and every read here is necessarily the frozen one. A JDWP agent accepts
     * one debugger connection per process lifetime, so each test method starts its own.
     */
    private static void withIdleFixture(EngineAssertion assertion) throws Exception {
        try (FixtureServiceHandle handle = FixtureServiceHandle.start(PERIOD_MILLIS, FACTS, ACTIVE_FOR_MILLIS)) {
            AttachOutcome outcome = JdiAttachment.attach("127.0.0.1", handle.port(), Duration.ofSeconds(10));
            assertThat(outcome).isInstanceOf(AttachOutcome.Attached.class);
            JdiAttachment attachment = ((AttachOutcome.Attached) outcome).attachment();
            try {
                JdiEngine engine = new JdiEngine(attachment, EnumSet.allOf(Primitive.class),
                        Capability.Mode.READ_ONLY);
                Thread.sleep(ACTIVE_FOR_MILLIS + 1500);
                assertion.run(engine);
            } finally {
                attachment.close();
            }
        }
    }
}
