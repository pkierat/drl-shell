package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactField;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

/**
 * What keeping facts across a type redefinition rests on, measured through {@link RuleBase}
 * itself - a fresh builder per install, as the shell builds - rather than through {@link
 * SessionFixture}, whose reused incremental builder made a neighbouring redeclaration test flaky.
 *
 * <p>The sequence measured is the one the in-place design proposes: read a declared fact's values
 * while its type still exists, retract it before the replace (a stale handle cannot be retracted
 * after), replace, then build a fresh fact from the new type and insert it into the same session.
 * These assert how Drools behaves, not how the shell does: when one fails, the engine changed and
 * the design needs revisiting.
 */
class TypeRedefinitionRebuildContractTest {

    private static final String PERSON_PATH = "src/main/resources/shell/snippet-1.drl";
    private static final String RULE_PATH = "src/main/resources/shell/snippet-2.drl";
    private static final String ORDER_PATH = "src/main/resources/shell/snippet-3.drl";
    private static final String REDEFINED_PATH = "src/main/resources/shell/snippet-4.drl";

    private static final String PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;
    // Reordered, and age widened from int to long: the change US-49 calls a fit.
    private static final String PERSON_REORDERED_AND_WIDENED = """
            package shell;
            declare Person
                age  : long
                name : String
            end
            """;
    private static final String ADULT = """
            package shell;
            rule "adult" when $p : Person(age >= 18) then end
            """;
    private static final String ORDER = """
            package shell;
            declare Order
                total : double
            end
            """;

    @Test
    @DisplayName("the session survives a replace, and facts rebuilt from the new type are matched "
            + "in it and fire again")
    void rebuiltFactsAreMatchedInTheSameSessionAndFireAgain() throws Exception {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add(PERSON_PATH, PERSON);
            ruleBase.add(RULE_PATH, ADULT);
            FactType person = ruleBase.factType("Person").orElseThrow();
            KieSession session = ruleBase.session();
            FactHandle ann = session.insert(person(person, "Ann", 30));
            FactHandle eve = session.insert(person(person, "Eve", 70));
            assertThat(session.fireAllRules()).isEqualTo(2);
            assertThat(session.fireAllRules()).as("settled").isZero();

            Object annAge = person.get(session.getObject(ann), "age");
            session.delete(ann);
            session.delete(eve);
            assertThat(ruleBase.replace(PERSON_PATH, REDEFINED_PATH, PERSON_REORDERED_AND_WIDENED))
                    .isInstanceOf(RuleBase.BuildResult.Success.class);

            assertThat(ruleBase.session()).as("a replace keeps the live session").isSameAs(session);
            FactType redefined = ruleBase.factType("Person").orElseThrow();
            Object rebuiltAnn = redefined.newInstance();
            redefined.set(rebuiltAnn, "name", "Ann");
            redefined.set(rebuiltAnn, "age", annAge);
            Object rebuiltEve = redefined.newInstance();
            redefined.set(rebuiltEve, "name", "Eve");
            redefined.set(rebuiltEve, "age", 70);
            session.insert(rebuiltAnn);
            session.insert(rebuiltEve);

            assertThat(session.fireAllRules())
                    .as("both rebuilt facts match the rule, and fire again: in the same session, a "
                            + "rebuilt fact is new to the agenda, the cost a second session also has")
                    .isEqualTo(2);
            assertThat(session.getFactCount()).isEqualTo(2);
        }
    }

    /**
     * Not caused by rebuilding anything: no fact here is retracted or re-inserted. A genuine
     * change to a declaration re-arms every rule over every live fact; a byte-identical
     * redeclaration, a replaced or added rule, and an added type do not, measured alongside.
     */
    @Test
    @DisplayName("a genuine redeclaration re-arms a classpath fact it never touched, and keeps the object")
    void aGenuineRedeclarationReArmsAClasspathFact() {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add(PERSON_PATH, PERSON);
            ruleBase.add(RULE_PATH, """
                    package shell;
                    rule "text" when String() then end
                    """);
            KieSession session = ruleBase.session();
            String text = "kept";
            FactHandle handle = session.insert(text);
            assertThat(session.fireAllRules()).isEqualTo(1);
            assertThat(session.fireAllRules()).as("settled").isZero();

            assertThat(ruleBase.replace(PERSON_PATH, REDEFINED_PATH, PERSON_REORDERED_AND_WIDENED))
                    .isInstanceOf(RuleBase.BuildResult.Success.class);

            assertThat(session.getObject(handle)).isSameAs(text);
            assertThat(session.fireAllRules())
                    .as("the rule fires again over a fact no part of the redeclaration named")
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("a byte-identical redeclaration re-arms nothing")
    void aByteIdenticalRedeclarationReArmsNothing() {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add(PERSON_PATH, PERSON);
            ruleBase.add(RULE_PATH, """
                    package shell;
                    rule "text" when String() then end
                    """);
            KieSession session = ruleBase.session();
            session.insert("kept");
            assertThat(session.fireAllRules()).isEqualTo(1);

            ruleBase.replace(PERSON_PATH, REDEFINED_PATH, PERSON);

            assertThat(session.fireAllRules()).as("identical content").isZero();
        }
    }

    @Test
    @DisplayName("a genuine redeclaration regenerates an unchanged declared type's class through RuleBase too")
    void anUnchangedTypeIsRegenerated() throws Exception {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add(PERSON_PATH, PERSON);
            ruleBase.add(ORDER_PATH, ORDER);
            FactType order = ruleBase.factType("Order").orElseThrow();
            Object before = order.newInstance();

            ruleBase.replace(PERSON_PATH, REDEFINED_PATH, PERSON_REORDERED_AND_WIDENED);

            assertThat(ruleBase.factType("Order").orElseThrow().getFactClass().isInstance(before))
                    .as("Order's resource was not touched, and its facts still need rebuilding")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("a byte-identical redeclaration through RuleBase keeps the class")
    void aByteIdenticalRedeclarationKeepsTheClass() throws Exception {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add(PERSON_PATH, PERSON);
            Object before = ruleBase.factType("Person").orElseThrow().newInstance();

            ruleBase.replace(PERSON_PATH, REDEFINED_PATH, PERSON);

            assertThat(ruleBase.factType("Person").orElseThrow().getFactClass().isInstance(before))
                    .as("unlike an incremental rewrite of the same path, a fresh build of identical "
                            + "content at a new path keeps the class; a rebuild is then harmless, "
                            + "not required")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("getFields() lists inherited fields, before the type's own, and set() reaches them")
    void inheritedFieldsAreListedAndSettable() throws Exception {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add(PERSON_PATH, """
                    package shell;
                    declare Base
                        name : String
                    end
                    """);
            ruleBase.add(ORDER_PATH, """
                    package shell;
                    declare Person extends Base
                        age : int
                    end
                    """);
            FactType person = ruleBase.factType("Person").orElseThrow();

            assertThat(person.getFields()).extracting(FactField::getName).containsExactly("name", "age");
            Object fact = person.newInstance();
            person.set(fact, "name", "Ann");
            assertThat(person.get(fact, "name")).isEqualTo("Ann");
        }
    }

    /**
     * {@code FactType.set} converts rather than refuses, narrowing included, so it can never be
     * the check that a value fits: fit has to be decided from the two definitions before any
     * value is set.
     */
    @Test
    @DisplayName("set() converts a number to the field's type, narrowing included, and null to a primitive's zero")
    void setConvertsRatherThanRefuses() throws Exception {
        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.add(PERSON_PATH, """
                    package shell;
                    declare Widths
                        i     : int
                        f     : float
                        l     : long
                        d     : double
                        boxed : Integer
                    end
                    """);
            FactType widths = ruleBase.factType("Widths").orElseThrow();

            assertThat(setAndGet(widths, "l", 30)).as("int to long").isEqualTo(30L);
            assertThat(setAndGet(widths, "d", 30)).as("int to double").isEqualTo(30.0);
            assertThat(setAndGet(widths, "d", 1.5f)).as("float to double").isEqualTo(1.5);
            assertThat(setAndGet(widths, "f", 30)).as("int to float").isEqualTo(30.0f);
            assertThat(setAndGet(widths, "boxed", 30)).as("int to Integer").isEqualTo(30);
            assertThat(setAndGet(widths, "i", 30L)).as("long to int, narrowed silently").isEqualTo(30);
            assertThat(setAndGet(widths, "i", null)).as("null to int, made zero").isEqualTo(0);
        }
    }

    private static Object setAndGet(FactType type, String field, Object value) throws Exception {
        Object fact = type.newInstance();
        type.set(fact, field, value);
        return type.get(fact, field);
    }

    private static Object person(FactType type, String name, int age) throws Exception {
        Object fact = type.newInstance();
        type.set(fact, "name", name);
        type.set(fact, "age", age);
        return fact;
    }
}
