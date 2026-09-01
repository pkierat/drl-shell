package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.kierat.drlshell.fixtures.Coord;
import dev.kierat.drlshell.fixtures.Invoice;
import dev.kierat.drlshell.fixtures.Money;
import dev.kierat.drlshell.fixtures.PersonRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.mvel2.MVEL;
import org.mvel2.ParserConfiguration;
import org.mvel2.ParserContext;

/**
 * Pins what a fact value may be (D-14, D-16) and how it is constructed (D-9, D-15).
 *
 * <p>The two claims worth guarding are that Drools matches records with no configuration at
 * all, and that MVEL resolves declared types only when it is given the engine's own
 * classloader. Getting the second wrong produces a {@code CompileException} for a type the
 * shell has just declared, which reads as an MVEL limitation rather than a misconfiguration.
 */
class FactValueContractTest {

    private static final String DRL = """
            package shell;
            import dev.kierat.drlshell.fixtures.PersonRecord;
            import dev.kierat.drlshell.fixtures.Invoice;
            import dev.kierat.drlshell.fixtures.Coord;
            global java.util.List out;

            declare Person
                name : String
                age  : int
            end

            rule "record: binding and comparison"
            when
                $p : PersonRecord(age >= 18, $n : name)
            then
                out.add("bound:" + $n + " accessor:" + $p.name() + " age:" + $p.age());
            end

            rule "record: equality constraint"
            when
                PersonRecord(name == "Ann")
            then
                out.add("equality");
            end

            rule "builder-built value matches by getter"
            when
                Invoice(ref == "A1", cents > 100)
            then
                out.add("invoice");
            end

            rule "factory-built value matches by getter"
            when
                Coord(x == 1, y == 2)
            then
                out.add("coord");
            end
            """;

    private SessionFixture built() {
        SessionFixture fixture = new SessionFixture();
        fixture.write("contract", DRL);
        assertThat(fixture.buildAll())
                .as("DRL referring to records, builder-built and factory-built types must compile")
                .isEmpty();
        return fixture;
    }

    @Nested
    @DisplayName("the engine matches value types with no special support")
    class EngineMatching {

        @Test
        @DisplayName("records, builder-built and factory-built facts all match")
        void allShapesMatch() {
            try (SessionFixture fixture = built()) {
                KieSession session = fixture.newSession();
                List<String> out = new ArrayList<>();
                session.setGlobal("out", out);

                session.insert(new PersonRecord("Ann", 30));
                session.insert(Invoice.builder().ref("A1").cents(500).build());
                session.insert(Coord.of(1, 2));
                int fired = session.fireAllRules();

                assertThat(fired).isEqualTo(4);
                assertThat(out)
                        .as("a record's accessor is resolved as a property, and == works on it")
                        .contains("bound:Ann accessor:Ann age:30", "equality", "invoice", "coord");
            }
        }
    }

    @Nested
    @DisplayName("constructing a value from an assignment list")
    class AssignmentList {

        @Test
        @DisplayName("a record is built through its canonical constructor, in component order")
        void recordFromNamedFields() throws Exception {
            Object built = fromAssignments(PersonRecord.class, Map.of("age", 41, "name", "Bea"));

            assertThat(built).isEqualTo(new PersonRecord("Bea", 41));
        }

        @Test
        @DisplayName("a component the user did not name takes its type's default")
        void missingComponentDefaults() throws Exception {
            Object built = fromAssignments(PersonRecord.class, Map.of("name", "Cyd"));

            assertThat(built)
                    .as("US-17: the omission is not corrected, it is made visible by the echo")
                    .isEqualTo(new PersonRecord("Cyd", 0));
        }

        @Test
        @DisplayName("a validating constructor's rejection must surface as a diagnostic")
        void validatingConstructorThrows() {
            assertThatThrownBy(() -> fromAssignments(Money.class, Map.of("currency", "PLN", "minorUnits", -5L)))
                    .cause()
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("negative");
        }

        /** What FactCodec does for the assignment notation: names to canonical constructor order. */
        private static Object fromAssignments(Class<?> type, Map<String, Object> assignments)
                throws Exception {
            RecordComponent[] components = type.getRecordComponents();
            Class<?>[] parameterTypes = new Class<?>[components.length];
            Object[] arguments = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                parameterTypes[i] = components[i].getType();
                Object value = assignments.get(components[i].getName());
                arguments[i] = value != null ? value : defaultFor(parameterTypes[i]);
            }
            Constructor<?> canonical = type.getDeclaredConstructor(parameterTypes);
            canonical.setAccessible(true);
            return canonical.newInstance(arguments);
        }

        private static Object defaultFor(Class<?> type) {
            if (!type.isPrimitive()) {
                return null;
            }
            return switch (type.getName()) {
                case "boolean" -> false;
                case "long" -> 0L;
                case "double" -> 0.0d;
                case "float" -> 0.0f;
                case "char" -> '\0';
                default -> 0;
            };
        }
    }

    @Nested
    @DisplayName("constructing a value from a Java expression")
    class JavaExpression {

        @Test
        @DisplayName("D-15: declared types resolve only through the engine's classloader")
        void declaredTypeNeedsTheEngineClassLoader() {
            try (SessionFixture fixture = built()) {
                fixture.newSession();
                FactType personType = fixture.factType("Person");
                Class<?> declared = personType.getFactClass();

                assertThatThrownBy(() -> evaluate("new Person(\"Bea\", 44)", context(null, declared)))
                        .as("this is the failure that reads as an MVEL limitation but is not")
                        .isInstanceOf(RuntimeException.class);

                Object built = evaluate("new Person(\"Bea\", 44)",
                        context(declared.getClassLoader(), declared));
                assertThat(built).isNotNull();
                assertThat(declared.isInstance(built)).isTrue();
            }
        }

        @Test
        @DisplayName("one classloader serves declared types and the user's classpath alike")
        void oneClassLoaderServesBoth() throws Exception {
            try (SessionFixture fixture = built()) {
                fixture.newSession();
                ClassLoader engineLoader = fixture.factType("Person").getFactClass().getClassLoader();

                assertThat(engineLoader.loadClass(Invoice.class.getName()))
                        .as("D-15: so FactCodec needs one ParserContext, not two")
                        .isNotNull();
            }
        }

        @Test
        @DisplayName("builder, factory and constructor expressions all evaluate")
        void allExpressionShapesEvaluate() {
            try (SessionFixture fixture = built()) {
                fixture.newSession();
                ClassLoader engineLoader = fixture.factType("Person").getFactClass().getClassLoader();
                ParserContext context = context(engineLoader, null);

                assertThat(evaluate("Invoice.builder().ref(\"A1\").cents(500).build()", context))
                        .as("a builder chain: the shape reflective builder detection was "
                                + "rejected in favour of")
                        .isInstanceOf(Invoice.class)
                        .extracting("ref", "cents")
                        .containsExactly("A1", 500L);

                assertThat(evaluate("Coord.of(7, 8)", context))
                        .as("a static factory")
                        .isInstanceOf(Coord.class)
                        .extracting("x", "y")
                        .containsExactly(7, 8);

                assertThat(evaluate("new PersonRecord(\"Dee\", 22)", context))
                        .as("a plain constructor, including a record's canonical one")
                        .isEqualTo(new PersonRecord("Dee", 22));
            }
        }

        @Test
        @DisplayName("D-16: `with` on an immutable type fails, and names the wrong type doing so")
        void withOnAnImmutableTypeMisreports() {
            ParserContext context = context(null, null);

            assertThatThrownBy(() -> evaluate(
                    "with (new PersonRecord(\"Eve\", 30)) { name = \"Nope\" }", context))
                    .as("the diagnostic names java.lang.String, the value's type, not the "
                            + "target's - which is why D-9 evaluates values individually")
                    .isInstanceOf(RuntimeException.class);
        }

        private ParserContext context(ClassLoader loader, Class<?> declaredPerson) {
            ParserConfiguration configuration = new ParserConfiguration();
            if (loader != null) {
                configuration.setClassLoader(loader);
            }
            configuration.addImport("PersonRecord", PersonRecord.class);
            configuration.addImport("Invoice", Invoice.class);
            configuration.addImport("Coord", Coord.class);
            if (declaredPerson != null) {
                configuration.addImport("Person", declaredPerson);
            }
            return new ParserContext(configuration);
        }

        private Object evaluate(String expression, ParserContext context) {
            return MVEL.executeExpression(
                    MVEL.compileExpression(expression, context), new HashMap<>());
        }
    }

    @Nested
    @DisplayName("what a declared type looks like once generated")
    class GeneratedDeclaredType {

        @Test
        @DisplayName("it has a no-arg and an all-args constructor, in field declaration order")
        void constructorsMatchFieldOrder() {
            try (SessionFixture fixture = built()) {
                fixture.newSession();
                FactType type = fixture.factType("Person");

                assertThat(type.getFields()).extracting(field -> field.getName())
                        .containsExactly("name", "age");
                assertThat(type.getFactClass().getConstructors())
                        .as("so a positional expression is natural for a declared type too")
                        .anySatisfy(constructor ->
                                assertThat(constructor.getParameterTypes()).isEmpty())
                        .anySatisfy(constructor ->
                                assertThat(constructor.getParameterTypes())
                                        .containsExactly(String.class, int.class));
            }
        }
    }
}
