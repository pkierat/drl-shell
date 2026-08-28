package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * What a completed submission produced (solution-design.adoc D-7): {@link Shell#execute}
 * returns data, never text, and never writes to a stream.
 *
 * <p>{@code Defined}, {@code Replaced}, {@code Rejected} and {@code NoOp} are the US-07 subset
 * D-7 and task T7 specify; {@code Inserted}/{@code InsertedMany} are US-16's own addition.
 * Later stories add the rest of D-7's full sketch (query results, listings and so on).
 * {@code snippetId}/{@code previousSnippetId} are raw {@code int}s rather than
 * {@code SnippetId} deliberately: an {@code Outcome} is what {@code Shell} hands back to a
 * caller that has no reason to depend on the {@code definitions} package's types.
 *
 * <p>{@code Defined} and {@code Replaced} carry {@code kind} (US-08 task T2) so {@code
 * TextRenderer} can word a confirmation for whichever construct was installed — a declared
 * type or a rule so far — without a second pair of outcome cases per kind. {@code fields}
 * stays on both: it is a declaration's field list, {@code List.of()} for a rule, and — for
 * {@code Replaced} — the fields of the definition that now replaces the old one.
 */
public sealed interface Outcome {

    /** A new snippet was compiled and installed. */
    record Defined(int snippetId, SnippetKind kind, String name, List<FieldSpec> fields) implements Outcome {}

    /** A snippet replaced an earlier one of the same name; {@code previousSnippetId} names it. */
    record Replaced(int snippetId, int previousSnippetId, SnippetKind kind, String name,
            List<FieldSpec> fields) implements Outcome {}

    /** The submission was rejected; the rule base and working memory are unchanged (P-6). */
    record Rejected(List<Diagnostic> diagnostics) implements Outcome {}

    /** The command was well-formed but changed nothing; P-7 requires this be said explicitly. */
    record NoOp(String explanation) implements Outcome {}

    /**
     * A fact was constructed and inserted into working memory (US-16); {@code fields} are
     * rendered in the assignment notation D-16 makes canonical, read back through {@code
     * FactCodec.fieldsOf} rather than a second, ad-hoc reflective read (P-14). No rule fires
     * as a result — {@code /insert} never calls {@code fireAllRules()}; that is {@code
     * /fire}'s job (US-21).
     */
    record Inserted(int handleId, String typeName, List<FieldValue> fields) implements Outcome {}

    /**
     * Several facts inserted from one {@code /insert a; b} command (US-16); each element is
     * exactly what a single-value insert of that fact alone would have reported.
     */
    record InsertedMany(List<Inserted> inserted) implements Outcome {}

    record FieldSpec(String name, String type) {}

    /**
     * One field of an inserted fact, name paired with its rendered value — deliberately its
     * own record rather than reusing {@link FieldSpec}, whose second component is a *type*
     * (a declaration's field list), not a *value*; conflating the two would make one of the
     * two record's own field name a lie at every call site that reads it.
     */
    record FieldValue(String name, String value) {}

    /**
     * Located in the user's own input, never the engine's generated coordinates (P-10) —
     * produced from {@code RuleBase.BuildFailure} by {@code DiagnosticMapper} (task T6),
     * which subtracts the preamble's line count (C-4) and inverts the resource path back to
     * {@code snippetId} through {@code ResourceNamer}. {@code column} is empty whenever the
     * engine reported none (verified: always the case for an ordinary compile error, only
     * ever present for {@code RuleBase}'s own manufactured C-7 diagnostic) or whenever
     * {@code line} could not be located in the snippet's own text — {@code sourceLine} is
     * empty in that same case, rather than inventing either.
     *
     * <p>{@code snippetId} is empty for a diagnostic {@code Shell} manufactures before any
     * resource ever reaches the engine — a {@code declare} block with no type name to key a
     * snippet on, say — as opposed to one translated from an engine {@code Message}, which
     * always names the resource it was building.
     */
    record Diagnostic(Optional<SnippetId> snippetId, String message, int line, OptionalInt column,
            String sourceLine) {}
}
