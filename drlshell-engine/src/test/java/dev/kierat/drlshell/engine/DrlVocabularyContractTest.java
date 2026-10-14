package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.antlr.v4.runtime.Vocabulary;
import org.drools.drl.parser.DrlParser;
import org.drools.drl.parser.antlr4.DRL10Lexer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;

/**
 * Pins {@link DrlVocabulary} against the engine the shell ships: every word compiles where
 * completion offers it, and nothing the DRL10 lexer knows as a rule attribute is missing. These
 * assert how Drools behaves, so a failure here means the engine changed, not the shell.
 */
class DrlVocabularyContractTest {

    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
                age  : int
            end
            """;

    /** A value each attribute accepts. */
    private static final Map<String, String> ATTRIBUTE_VALUES = Map.ofEntries(
            Map.entry("salience", "10"),
            Map.entry("enabled", "true"),
            Map.entry("date-effective", "\"01-Jan-2020\""),
            Map.entry("date-expires", "\"01-Jan-2099\""),
            Map.entry("no-loop", "true"),
            Map.entry("auto-focus", "true"),
            Map.entry("lock-on-active", "true"),
            Map.entry("agenda-group", "\"g\""),
            Map.entry("activation-group", "\"g\""),
            Map.entry("ruleflow-group", "\"g\""),
            Map.entry("dialect", "\"java\""),
            Map.entry("calendars", "\"weekdays\""),
            Map.entry("timer", "(int: 1s)"),
            Map.entry("duration", "100"));

    /** One condition using each keyword. */
    private static final Map<String, String> CONDITIONS = Map.of(
            "not", "not Person(age < 0)",
            "exists", "exists Person()",
            "forall", "forall(Person(age >= 0))",
            "accumulate", "accumulate(Person($a : age); $s : sum($a))",
            "collect", "$l : java.util.List() from collect(Person())",
            "eval", "eval(true)");

    /** One consequence using each action. */
    private static final Map<String, String> ACTIONS = Map.of(
            "insert", "insert(new Person());",
            "update", "update($p);",
            "modify", "modify($p) { setAge(1) };",
            "delete", "delete($p);");

    static final List<String> ATTRIBUTES = DrlVocabulary.RULE_ATTRIBUTES;
    static final List<String> CONDITION_KEYWORDS = DrlVocabulary.CONDITION_KEYWORDS;
    static final List<String> CONSEQUENCE_ACTIONS = DrlVocabulary.CONSEQUENCE_ACTIONS;

    @Test
    @DisplayName("the engine parses DRL with the classic DRL6 parser - which is why the lists cannot be read from it")
    void theClassicParserIsTheOneInEffect() {
        assertThat(DrlParser.ANTLR4_PARSER_ENABLED).isFalse();
    }

    @ParameterizedTest(name = "rule attribute {0}")
    @FieldSource("ATTRIBUTES")
    void everyRuleAttributeCompiles(String attribute) {
        assertThat(ATTRIBUTE_VALUES).containsKey(attribute);
        assertCompiles("rule \"r\"\n    " + attribute + " " + ATTRIBUTE_VALUES.get(attribute)
                + "\nwhen\n    Person()\nthen\nend\n");
    }

    @Test
    @DisplayName("a misspelled attribute is refused - the control that makes the compile checks above mean something")
    void aMisspelledAttributeIsRefused() {
        try (SessionFixture fixture = new SessionFixture()) {
            fixture.write("r", DECLARE_PERSON + "rule \"r\"\n    no-loops true\nwhen\n    Person()\nthen\nend\n");
            assertThat(fixture.buildAll()).isNotEmpty();
        }
    }

    @Test
    @DisplayName("every rule attribute the DRL10 lexer has a literal for is offered")
    void theListCoversEveryAttributeTheDrl10LexerKnows() {
        Vocabulary vocabulary = DRL10Lexer.VOCABULARY;
        List<String> lexerAttributes = new ArrayList<>();
        boolean inAttributes = false;
        for (int type = 0; type <= vocabulary.getMaxTokenType(); type++) {
            String symbolic = vocabulary.getSymbolicName(type);
            inAttributes |= "DRL_SALIENCE".equals(symbolic);
            if (inAttributes) {
                lexerAttributes.add(vocabulary.getLiteralName(type).replace("'", ""));
            }
            if ("DRL_DURATION".equals(symbolic)) {
                break;
            }
        }
        assertThat(lexerAttributes).as("the lexer's attribute range was found").contains("salience", "duration");
        assertThat(DrlVocabulary.RULE_ATTRIBUTES).containsAll(lexerAttributes);
    }

    @ParameterizedTest(name = "condition keyword {0}")
    @FieldSource("CONDITION_KEYWORDS")
    void everyConditionKeywordCompiles(String keyword) {
        assertThat(CONDITIONS).containsKey(keyword);
        assertCompiles("rule \"r\"\nwhen\n    " + CONDITIONS.get(keyword) + "\nthen\nend\n");
    }

    @ParameterizedTest(name = "consequence action {0}")
    @FieldSource("CONSEQUENCE_ACTIONS")
    void everyConsequenceActionCompiles(String action) {
        assertThat(ACTIONS).containsKey(action);
        assertCompiles("rule \"r\"\nwhen\n    $p : Person()\nthen\n    " + ACTIONS.get(action) + "\nend\n");
    }

    private static void assertCompiles(String rule) {
        try (SessionFixture fixture = new SessionFixture()) {
            fixture.write("r", DECLARE_PERSON + rule);
            assertThat(fixture.buildAll()).as(rule).isEmpty();
        }
    }
}
