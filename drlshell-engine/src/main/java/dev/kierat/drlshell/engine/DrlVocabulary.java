package dev.kierat.drlshell.engine;

import java.util.List;

/**
 * The DRL words Tab completion offers inside a definition ({@code US-37}).
 *
 * <p>Typed here, because the parser Drools 10 runs cannot list them: it is the classic DRL6
 * parser ({@code DrlParser.ANTLR4_PARSER_ENABLED} is {@code false}), whose
 * {@code DroolsSoftKeywords} holds word fragments - {@code no}, {@code loop} - and which
 * recognises a rule attribute in hand-written code rather than from a table. So each list is
 * pinned instead, by {@code DrlVocabularyContractTest}: every word compiles in its position
 * through the real engine, and the rule attributes cover every attribute the DRL10 lexer, shipped
 * in the same artifact, has a literal for. A Drools upgrade that adds or drops one fails there.
 */
public final class DrlVocabulary {

    /** What may follow a rule's name, before {@code when}. */
    public static final List<String> RULE_ATTRIBUTES = List.of(
            "salience", "enabled", "date-effective", "date-expires", "no-loop", "auto-focus",
            "lock-on-active", "agenda-group", "activation-group", "ruleflow-group", "dialect",
            "calendars", "timer", "duration");

    /** What may open a line of a rule's conditions or a query's body, besides a pattern. */
    public static final List<String> CONDITION_KEYWORDS = List.of(
            "not", "exists", "forall", "accumulate", "collect", "eval");

    /** The working-memory actions a consequence takes. */
    public static final List<String> CONSEQUENCE_ACTIONS = List.of("insert", "update", "modify", "delete");

    private DrlVocabulary() {
    }
}
