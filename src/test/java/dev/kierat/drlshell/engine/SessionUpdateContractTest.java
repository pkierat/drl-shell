package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import dev.kierat.drlshell.fixtures.PersonRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

/**
 * Pins the semantics whole-value replacement depends on (D-14).
 *
 * <p>`/update` states a fact's new value in full and the shell swaps the object behind the
 * existing handle. That is only defensible because the engine treats it as a modification
 * rather than a retraction and an insertion — which is what the first test here asserts. The
 * second asserts the opposite kind of fact: the engine will happily let a fact change type,
 * so the shell has to refuse that itself.
 */
class SessionUpdateContractTest {

    private static final String DRL = """
            package shell;
            import dev.kierat.drlshell.fixtures.PersonRecord;
            global java.util.List out;

            declare Person
                name : String
                age  : int
            end

            rule "record adult"
            when $r : PersonRecord(age >= 21)
            then out.add("record:" + $r.name() + ":" + $r.age());
            end

            rule "declared adult"
            when $p : Person(age >= 21)
            then out.add("declared:" + $p.getName());
            end
            """;

    private record Ready(SessionFixture fixture, KieSession session, List<String> out) {}

    private Ready ready() {
        SessionFixture fixture = new SessionFixture();
        fixture.write("update-contract", DRL);
        assertThat(fixture.buildAll()).isEmpty();
        KieSession session = fixture.newSession();
        List<String> out = new ArrayList<>();
        session.setGlobal("out", out);
        return new Ready(fixture, session, out);
    }

    @Test
    @DisplayName("D-14: updating with a different instance keeps the handle and re-evaluates")
    void updateWithADifferentInstanceIsAModification() {
        Ready state = ready();
        try (SessionFixture fixture = state.fixture()) {
            KieSession session = state.session();

            PersonRecord young = new PersonRecord("Ann", 18);
            FactHandle handle = session.insert(young);
            session.fireAllRules();
            assertThat(state.out()).as("18 does not satisfy the rule").isEmpty();

            PersonRecord older = new PersonRecord("Ann", 31);
            session.update(handle, older);
            int fired = session.fireAllRules();

            assertThat(fired).as("the rule re-evaluates against the new value").isEqualTo(1);
            assertThat(state.out()).containsExactly("record:Ann:31");
            assertThat(session.getFactHandle(older))
                    .as("the handle survives, so the shell's $1 keeps meaning this fact")
                    .isEqualTo(handle);
            assertThat(session.getObject(handle)).isSameAs(older);
            assertThat(session.getObjects().contains(young))
                    .as("and the previous instance is gone")
                    .isFalse();
            assertThat(session.getFactCount()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("an immutable fact is replaced exactly as a mutable one is")
    void immutabilityIsIrrelevantToTheEngine() {
        Ready state = ready();
        try (SessionFixture fixture = state.fixture()) {
            KieSession session = state.session();

            assertThat(PersonRecord.class.getMethods())
                    .as("precondition: a record offers nothing to mutate")
                    .noneMatch(method -> method.getName().startsWith("set"));

            FactHandle handle = session.insert(new PersonRecord("Ann", 18));
            session.update(handle, new PersonRecord("Ann", 31));
            session.fireAllRules();

            assertThat(state.out()).containsExactly("record:Ann:31");
        }
    }

    @Test
    @DisplayName("D-14 guard 1: the engine permits a type change, so the shell must refuse it")
    void engineDoesNotGuardAgainstATypeChange() throws Exception {
        Ready state = ready();
        try (SessionFixture fixture = state.fixture()) {
            KieSession session = state.session();
            FactHandle handle = session.insert(new PersonRecord("Ann", 31));
            session.fireAllRules();
            state.out().clear();

            FactType declaredType = fixture.factType("Person");
            Object impostor = declaredType.newInstance();
            declaredType.set(impostor, "name", "Ann");
            declaredType.set(impostor, "age", 31);

            session.update(handle, impostor);
            session.fireAllRules();

            assertThat(session.getObject(handle))
                    .as("the fact behind $1 has silently become a different type")
                    .isSameAs(impostor);
            assertThat(state.out())
                    .as("and a rule for the new type now fires on it. Nothing in the engine "
                            + "objects, which is exactly why US-17 specifies the refusal")
                    .containsExactly("declared:Ann");
        }
    }

    @Test
    @DisplayName("a no-op needs a field comparison: identity equality would call it a change")
    void noOpDetectionCannotRelyOnEquals() {
        Ready state = ready();
        try (SessionFixture fixture = state.fixture()) {
            KieSession session = state.session();
            FactHandle handle = session.insert(new PersonRecord("Ann", 31));

            assertThat(new PersonRecord("Ann", 31))
                    .as("a record compares by value, so equals would suffice here")
                    .isEqualTo(session.getObject(handle));

            Object declaredA = newDeclaredPerson(fixture, "Ann", 31);
            Object declaredB = newDeclaredPerson(fixture, "Ann", 31);
            assertThat(declaredA)
                    .as("D-14: but a generated declared type compares by identity, so an "
                            + "equals-based no-op check would report every update as a change")
                    .isNotEqualTo(declaredB);
        }
    }

    private static Object newDeclaredPerson(SessionFixture fixture, String name, int age) {
        try {
            FactType type = fixture.factType("Person");
            Object fact = type.newInstance();
            type.set(fact, "name", name);
            type.set(fact, "age", age);
            return fact;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
