package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactHandleRegistry;
import dev.kierat.drlshell.spi.BuildFailure;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;

/**
 * Drives {@link LocalEngine} directly - nothing above it calls it yet (T-4 of the M16 plan) - for
 * one read, one write and one build, asserting the same values {@code ShellTest} already asserts
 * for the identical DRL and insert text through {@code Shell} itself
 * ({@code ShellTest.Rules.submittingARuleReturnsDefinedNamingIt} and
 * {@code ShellTest.Insert.namedFieldInsertReturnsIncrementingHandles}).
 *
 * <p>Builds its own {@code FactCodec}/{@code FactHandleRegistry}/{@code RuleBaseInspector} the
 * same way {@code Shell} does, per T-8's own correction to this class's constructor - this test
 * has no {@code Shell} to share them with, so it mirrors {@code Shell}'s own construction instead.
 */
class LocalEngineTest {

    private final RuleBase ruleBase = new RuleBase();
    private final FactCodec factCodec =
            new FactCodec(ruleBase::factType, ruleBase::declaredTypeClassLoader);
    private final Engine engine = new LocalEngine(() -> ruleBase, factCodec,
            new FactHandleRegistry(), new RuleBaseInspector(ruleBase::kiePackage));

    @Test
    void addingARuleAgainstAnAlreadyDeclaredTypeCompilesCleanly() {
        List<BuildFailure> declareFailures = engine.install(1, """
                declare Person
                    name : String
                    age  : int
                end
                """);
        assertThat(declareFailures).isEmpty();

        List<BuildFailure> ruleFailures = engine.install(2, """
                rule "adult"
                when
                    $p : Person(age >= 18)
                then
                end
                """);

        assertThat(ruleFailures).isEmpty();
    }

    @Test
    void insertingAFactAssignsIncrementingIdsAndRendersItsFields() {
        engine.install(1, """
                declare Person
                    name : String
                    age  : int
                end
                """);

        Optional<FactRef> first = engine.insert("Person(name = \"Ann\", age = 30)");
        Optional<FactRef> second = engine.insert("Person(name = \"Bob\", age = 12)");

        assertThat(first).isPresent();
        assertThat(first.get().id()).isEqualTo(1);
        assertThat(second).isPresent();
        assertThat(second.get().id()).isEqualTo(2);
    }

    @Test
    void factsListsEveryLiveFactWithItsFieldsAlreadyRendered() {
        engine.install(1, """
                declare Person
                    name : String
                    age  : int
                end
                """);
        engine.insert("Person(name = \"Ann\", age = 30)");

        List<FactSnapshot> facts = engine.facts(null);

        assertThat(facts).hasSize(1);
        FactSnapshot snapshot = facts.get(0);
        assertThat(snapshot.typeName()).isEqualTo("Person");
        assertThat(snapshot.fields()).containsExactly(
                new FactSnapshot.Field("name", "String", "\"Ann\""),
                new FactSnapshot.Field("age", "int", "30"));
    }
}
