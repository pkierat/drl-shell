package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.engine.RuleBase;

/**
 * What a type redefinition reads before the replace and retracts: every declared fact, its values
 * and the declared-type values it holds, with every {@code $N} still registered afterwards so the
 * fact can come back under it.
 */
class DeclaredFactCaptureTest {

    private static final String PERSON_ID = """
            package shell;
            declare PersonId
                value : int
            end
            """;
    private static final String PERSON = """
            package shell;
            declare Person
                name : String
                id   : PersonId
            end
            """;

    @Test
    @DisplayName("every declared fact is retracted, its id still registered to the handle it had")
    void retractsWithoutReleasingIds() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            FactHandle ann = session.insert(person(ruleBase, "Ann", personId(ruleBase, 7)));
            int annId = registry.assign(ann);

            DeclaredFactCapture capture = capture(ruleBase, registry);

            assertThat(session.getFactCount()).isZero();
            assertThat(registry.resolve("$" + annId)).containsSame(ann);
            assertThat(capture.facts()).singleElement()
                    .satisfies(fact -> assertThat(fact.id()).isEqualTo(annId))
                    .satisfies(fact -> assertThat(fact.handle()).isSameAs(ann));
        }
    }

    @Test
    @DisplayName("a fact a rule's consequence inserted is captured under an id reconciled for it")
    void reconcilesFirst() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            ruleBase.add("src/main/resources/shell/snippet-3.drl", """
                    package shell;
                    rule "mint" when String() then insert(new PersonId(1)); end
                    """);
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            registry.assign(session.insert("go"));
            session.fireAllRules();

            DeclaredFactCapture capture = capture(ruleBase, registry);

            assertThat(capture.facts()).singleElement()
                    .satisfies(fact -> assertThat(registry.resolve("$" + fact.id())).containsSame(fact.handle()));
        }
    }

    @Test
    @DisplayName("a classpath-type fact is neither captured nor retracted")
    void leavesClasspathFactsAlone() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            FactHandle text = session.insert("kept");
            registry.assign(text);
            registry.assign(session.insert(personId(ruleBase, 7)));

            DeclaredFactCapture capture = capture(ruleBase, registry);

            assertThat(capture.facts()).extracting(fact -> fact.object().getClass().getSimpleName())
                    .containsExactly("PersonId");
            assertThat(session.getObject(text)).isEqualTo("kept");
            assertThat(session.getFactCount()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("values are captured as they are, and a declared-type value is captured with its own")
    void capturesValuesAndTheDeclaredValuesTheyHold() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            Object id = personId(ruleBase, 7);
            Object ann = person(ruleBase, "Ann", id);
            registry.assign(session.insert(ann));

            DeclaredFactCapture capture = capture(ruleBase, registry);

            assertThat(capture.valuesOf(ann)).hasValueSatisfying(captured -> {
                assertThat(captured.typeName()).isEqualTo("Person");
                assertThat(captured.values()).containsExactly(Map.entry("name", "Ann"), Map.entry("id", id));
            });
            assertThat(capture.valuesOf(id)).hasValueSatisfying(captured -> {
                assertThat(captured.typeName()).isEqualTo("PersonId");
                assertThat(captured.values()).containsExactly(Map.entry("value", 7));
            });
        }
    }

    @Test
    @DisplayName("a value two facts share, and a value that is itself a fact, are captured once")
    void capturesASharedValueOnce() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            Object id = personId(ruleBase, 7);
            registry.assign(session.insert(person(ruleBase, "Ann", id)));
            registry.assign(session.insert(person(ruleBase, "Eve", id)));
            registry.assign(session.insert(id));

            DeclaredFactCapture capture = capture(ruleBase, registry);

            assertThat(capture.facts()).hasSize(3);
            assertThat(capture.capturedObjectCount()).isEqualTo(3);
        }
    }

    @Test
    @DisplayName("the definitions are read as they stand before the redefinition")
    void readsEveryDeclaredDefinition() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            DeclaredFactCapture capture = capture(ruleBase, new FactHandleRegistry());

            assertThat(capture.definitions()).extracting(TypeFit.Definition::name)
                    .containsExactlyInAnyOrder("PersonId", "Person");
            assertThat(capture.definitions()).filteredOn(definition -> definition.name().equals("Person"))
                    .singleElement()
                    .satisfies(person -> assertThat(person.fields()).containsExactly(
                            new TypeFit.Field("name", String.class),
                            new TypeFit.Field("id", ruleBase.factType("PersonId").orElseThrow().getFactClass())));
        }
    }

    @Test
    @DisplayName("what each captured object holds is reported, through any field type and inside containers")
    void reportsWhatEachObjectHolds() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            ruleBase.add("src/main/resources/shell/snippet-3.drl", HOLDER);
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            FactType holder = ruleBase.factType("Holder").orElseThrow();
            Object fact = holder.newInstance();
            holder.set(fact, "any", personId(ruleBase, 1));
            holder.set(fact, "list", List.of(personId(ruleBase, 2)));
            holder.set(fact, "map", Map.of("k", personId(ruleBase, 3)));
            holder.set(fact, "array", new Object[] {"x", personId(ruleBase, 4)});
            holder.set(fact, "text", "plain");
            registry.assign(session.insert(fact));

            DeclaredFactCapture capture = captureAll(ruleBase, registry, "PersonId", "Person", "Holder");

            assertThat(capture.held()).containsExactlyInAnyOrder(
                    new TypeFit.Held("Holder", "any", "PersonId", false),
                    new TypeFit.Held("Holder", "list", "PersonId", true),
                    new TypeFit.Held("Holder", "map", "PersonId", true),
                    new TypeFit.Held("Holder", "array", "PersonId", true));
        }
    }

    @Test
    @DisplayName("after the replace, fitting objects are rebuilt once each, shared values staying shared")
    void rebuildsEachObjectOnce() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            Object id = personId(ruleBase, 7);
            Object ann = person(ruleBase, "Ann", id);
            Object eve = person(ruleBase, "Eve", id);
            registry.assign(session.insert(ann));
            registry.assign(session.insert(eve));
            registry.assign(session.insert(id));
            DeclaredFactCapture capture = capture(ruleBase, registry);

            ruleBase.replace("src/main/resources/shell/snippet-1.drl", "src/main/resources/shell/snippet-9.drl", """
                    package shell;
                    declare PersonId
                        value : long
                    end
                    """);
            FactCodec codec = new FactCodec(ruleBase::factType, ruleBase::declaredTypeClassLoader);
            Map<Object, Object> rebuilt = capture.rebuild(codec, Set.of("PersonId", "Person"));

            FactType newPerson = ruleBase.factType("Person").orElseThrow();
            FactType newId = ruleBase.factType("PersonId").orElseThrow();
            assertThat(rebuilt).hasSize(3);
            assertThat(newPerson.getFactClass().isInstance(rebuilt.get(ann))).isTrue();
            assertThat(newPerson.get(rebuilt.get(ann), "name")).isEqualTo("Ann");
            assertThat(newPerson.get(rebuilt.get(ann), "id")).isSameAs(rebuilt.get(id))
                    .isSameAs(newPerson.get(rebuilt.get(eve), "id"));
            assertThat(newId.get(rebuilt.get(id), "value")).isEqualTo(7L);
        }
    }

    @Test
    @DisplayName("an object of a type that does not fit is not rebuilt")
    void rebuildsOnlyFittingTypes() throws Exception {
        try (RuleBase ruleBase = twoTypes()) {
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            Object id = personId(ruleBase, 7);
            registry.assign(session.insert(id));
            registry.assign(session.insert("text"));
            DeclaredFactCapture capture = capture(ruleBase, registry);

            FactCodec codec = new FactCodec(ruleBase::factType, ruleBase::declaredTypeClassLoader);
            assertThat(capture.rebuild(codec, Set.of("Person"))).isEmpty();
        }
    }

    @Test
    @DisplayName("two objects that refer to each other are rebuilt referring to each other")
    void rebuildsACycle() throws Exception {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    declare Node
                        name : String
                        next : Node
                    end
                    """);
            FactType node = ruleBase.factType("Node").orElseThrow();
            Object a = node.newInstance();
            Object b = node.newInstance();
            node.set(a, "name", "a");
            node.set(a, "next", b);
            node.set(b, "name", "b");
            node.set(b, "next", a);
            KieSession session = ruleBase.session();
            FactHandleRegistry registry = new FactHandleRegistry();
            registry.assign(session.insert(a));
            FactCodec codec = new FactCodec(ruleBase::factType, ruleBase::declaredTypeClassLoader);
            DeclaredFactCapture capture =
                    DeclaredFactCapture.captureAndRetract(session, registry, codec, List.of("Node"));

            Map<Object, Object> rebuilt = capture.rebuild(codec, Set.of("Node"));

            assertThat(node.get(node.get(rebuilt.get(a), "next"), "next")).isSameAs(rebuilt.get(a));
            assertThat(node.get(rebuilt.get(a), "next")).isSameAs(rebuilt.get(b));
        }
    }

    private static final String HOLDER = """
            package shell;
            declare Holder
                any   : Object
                list  : java.util.List
                map   : java.util.Map
                array : Object
                text  : String
            end
            """;

    private static DeclaredFactCapture captureAll(RuleBase ruleBase, FactHandleRegistry registry, String... names) {
        FactCodec codec = new FactCodec(ruleBase::factType, ruleBase::declaredTypeClassLoader);
        return DeclaredFactCapture.captureAndRetract(ruleBase.session(), registry, codec, List.of(names));
    }

    private static RuleBase twoTypes() {
        RuleBase ruleBase = new RuleBase();
        ruleBase.add("src/main/resources/shell/snippet-1.drl", PERSON_ID);
        ruleBase.add("src/main/resources/shell/snippet-2.drl", PERSON);
        return ruleBase;
    }

    private static DeclaredFactCapture capture(RuleBase ruleBase, FactHandleRegistry registry) {
        FactCodec codec = new FactCodec(ruleBase::factType, ruleBase::declaredTypeClassLoader);
        return DeclaredFactCapture.captureAndRetract(ruleBase.session(), registry, codec,
                List.of("PersonId", "Person"));
    }

    private static Object personId(RuleBase ruleBase, int value) throws Exception {
        FactType type = ruleBase.factType("PersonId").orElseThrow();
        Object id = type.newInstance();
        type.set(id, "value", value);
        return id;
    }

    private static Object person(RuleBase ruleBase, String name, Object id) throws Exception {
        FactType type = ruleBase.factType("Person").orElseThrow();
        Object person = type.newInstance();
        type.set(person, "name", name);
        type.set(person, "id", id);
        return person;
    }
}
