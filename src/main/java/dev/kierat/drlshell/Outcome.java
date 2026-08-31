package dev.kierat.drlshell;

import java.util.List;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;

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

    /**
     * Whether this outcome represents a failure — US-35's own need, deliberately not built
     * before a caller existed for it (`US-30`'s own task plan named this exact method and
     * deferred it, `P-4`). Defaults {@code false} and is overridden {@code true} on every
     * variant {@code TextRenderer}'s own {@code switch} already treats as an error never
     * suppressed by {@code --quiet} — that comment, at each render case, is this method's own
     * specification. Deliberately not an exhaustive {@code switch} over the sealed hierarchy
     * (`P-12`'s own discipline, not invoked here): a future variant answers this the same way
     * a plain value type answers an unasked question, honestly, by not claiming to be a
     * failure until it is taught to.
     */
    default boolean isFailure() {
        return false;
    }

    /** A new snippet was compiled and installed. */
    record Defined(int snippetId, SnippetKind kind, String name, List<FieldSpec> fields) implements Outcome {}

    /**
     * A snippet replaced an earlier one of the same name; {@code previousSnippetId} names it.
     * After US-14, only ever constructed for {@code SnippetKind.RULE} and, since US-09/US-10,
     * {@code SnippetKind.FUNCTION}/{@code SnippetKind.QUERY} — a {@code DECLARE} redefinition
     * reports {@link TypeRedefined} instead, which also carries the facts D-5 requires it
     * retract.
     */
    record Replaced(int snippetId, int previousSnippetId, SnippetKind kind, String name,
            List<FieldSpec> fields) implements Outcome {}

    /**
     * US-22: {@code inner} is the rule's own ordinary {@link Defined}/{@link Replaced} —
     * submitting it introduced or changed a resource carrying {@code agenda-group}/
     * {@code ruleflow-group}, which {@code RuleBase} cannot do without replacing the live
     * session (C-11). {@code refiredEligibleCount} is how many live facts were carried across
     * that replacement, by the same object reference — every one of them is now eligible to
     * match and fire again, including against a rule that had already consumed it once (C-19:
     * a session cannot be handed an agenda, so this is not avoidable while the attribute is
     * supported at all). {@code isFailure()} defers to {@code inner} — this wrapper states an
     * additional fact about a success, it does not change whether the submission succeeded.
     */
    record SessionRefreshed(Outcome inner, int refiredEligibleCount) implements Outcome {
        @Override public boolean isFailure() {
            return inner.isFailure();
        }
    }

    /**
     * A declared type was redefined (US-14, D-5): every live fact of that type was retracted
     * <em>before</em> the replace was attempted (C-13 — a stale handle's retraction is a
     * silent no-op, so it must happen first) and is listed in {@code retracted}, in the
     * assignment notation, so it can be pasted back in. {@code retracted} is {@code List.of()}
     * when no facts of the type existed to retract — the common case, and the only one that
     * predates this story.
     */
    record TypeRedefined(int snippetId, int previousSnippetId, String name,
            List<FieldSpec> fields, List<FactRow> retracted) implements Outcome {}

    /**
     * A declared type's redefinition failed to compile, but facts of that type had already
     * been retracted before the attempt could be known to fail (US-14, C-13) — a declared,
     * narrow deviation from P-6 (solution-design.adoc D-5's amendment). {@code diagnostics}
     * is exactly what a plain {@link Rejected} would have carried; {@code retracted} is never
     * empty when this case is constructed — a failed redefinition with no facts present stays
     * a plain {@link Rejected}, P-6 fully intact, since nothing was lost. The previous
     * definition of {@code name} remains in force: {@code RuleBase.replace}'s own existing
     * compensation (D-2) restores it, unaffected by this deviation.
     */
    record TypeRedefinitionFailed(List<Diagnostic> diagnostics, String name,
            List<FactRow> retracted) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /** The submission was rejected; the rule base and working memory are unchanged (P-6). */
    record Rejected(List<Diagnostic> diagnostics) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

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

    /**
     * A fact named by {@code $N} was replaced in place (US-17): the object behind the handle
     * changed, but the handle and its id did not (D-14 — {@code KieSession.update} preserves
     * handle identity). {@code fields} are the fact's complete new value, rendered exactly as
     * {@link Inserted} renders one, so a field dropped by mistake is visible on the next line
     * — the story's own "a field I forget to restate is visible in the echo" scenario.
     */
    record FactReplaced(int handleId, String typeName, List<FieldValue> fields) implements Outcome {}

    /**
     * Several facts replaced by one {@code /update --all <pattern> <value>} command (US-19);
     * each element is exactly what updating that one fact alone would have reported, mirroring
     * {@link InsertedMany}/{@link RetractedMany}. Unlike a single-target update, the bulk path
     * applies unconditionally — no fact is skipped as a no-op, since {@code --all} is an
     * explicit instruction to act on every match, not a single deliberate edit D-14's no-op
     * guard exists to protect.
     */
    record FactReplacedMany(List<FactReplaced> replaced) implements Outcome {}

    /**
     * A fact named by {@code $N} was retracted from working memory (US-18); {@code fields}
     * are its value at the moment of deletion, read through {@code FactCodec.fieldsOf}
     * <em>before</em> the session-level delete — a handle's object cannot be read back once
     * retracted (the same ordering constraint C-13, solution-design.adoc, forces on US-14's
     * redeclare-retraction). Definitions are never touched by a {@code /delete}.
     */
    record Retracted(int handleId, String typeName, List<FieldValue> fields) implements Outcome {}

    /**
     * Several facts retracted from one {@code /delete $1 $3} command (US-18); each element is
     * exactly what deleting that one fact alone would have reported, mirroring {@link
     * InsertedMany}.
     */
    record RetractedMany(List<Retracted> retracted) implements Outcome {}

    /**
     * {@code /delete --all} (US-18): every live fact retracted, count only — no per-fact
     * listing, unlike {@link Retracted}/{@link RetractedMany}, per the story's own wording
     * ("the number of retracted facts is reported"). Definitions remain in force; this
     * outcome only ever follows a {@code KieSession.delete} loop, never a {@code RuleBase}
     * mutation.
     */
    record AllRetracted(int count) implements Outcome {}

    /**
     * {@code /facts}, with no argument or filtered to a bare type name (US-20): every live
     * fact this command found, in {@code FactHandleRegistry}'s own assignment order. An empty
     * {@code rows} is what "no facts" (the story's own wording) renders from — the emptiness
     * is carried here as data, not as a separate outcome case.
     */
    record FactsListed(List<FactRow> rows) implements Outcome {}

    /**
     * One row of a {@link FactsListed} table: a fact's handle id, type and its fields —
     * the same shape {@link Inserted} already carries, read once here (via {@code
     * FactCodec}, by whichever command builds this outcome) so {@code TextRenderer} never
     * has to read a fact's fields itself (P-14). {@code TextRenderer} builds the printed
     * literal from {@code typeName}/{@code fields} with the same helper {@link Inserted}'s
     * own echo already uses (D-16) — this record carries the pieces, not the finished text.
     */
    record FactRow(int handleId, String typeName, List<FieldValue> fields) {}

    /**
     * {@code /facts $N} (US-20): one fact's fields in full, each paired with its declared
     * type — the richer read {@code FactCodec.fieldDetailsOf} produces, carried through
     * unchanged so the story's "every field ... with declared types" scenario has something
     * to render.
     */
    record FactInspected(int handleId, String typeName, List<FactField> fields) implements Outcome {}

    /**
     * One field of a {@link FactInspected} fact: name, declared type and rendered value —
     * {@code FactCodec.fieldDetailsOf}'s own shape, carried through rather than reusing
     * {@link FieldValue} (which has no declared type) or {@link FieldSpec} (whose second
     * component is a type, not a value — the same reasoning {@link FieldValue}'s own Javadoc
     * already gives for not conflating the two).
     */
    record FactField(String name, String declaredType, String value) {}

    /**
     * {@code /fire} (US-21): {@code fireAllRules()} (no argument) or {@code fireAllRules(n)}
     * ({@code /fire <n>}) ran to completion without a consequence throwing. {@code total} is
     * always the real fired count, never re-derived from {@code byRule.size()} alone — a rule
     * firing more than once against different tuples must still be counted correctly.
     * {@code byRule}'s order is firing order (D-2's own warning: post-update activation order
     * is unrelated to insertion order), never re-sorted into insertion or definition order.
     * {@code limitReached} is a boolean disclosure only (P-8) — the engine does not cheaply
     * expose how many activations remain without a second, speculative fire. {@code
     * consequenceOutput} (US-36) is whatever a fired consequence wrote, captured rather than
     * left to leak straight to the real terminal — empty, never merely blank, when nothing was
     * written.
     */
    record RulesFired(int total, List<RuleFiring> byRule, boolean limitReached, String consequenceOutput)
            implements Outcome {}

    /** One rule's contribution to a {@link RulesFired} or {@link FireFailed} breakdown. */
    record RuleFiring(String ruleName, int count) {}

    /**
     * {@code /fire} (US-21): a consequence threw. {@code firedBeforeFailure}/{@code byRule}
     * count only activations that completed before the throw — mirrors {@code
     * AgendaInspector.FireResult.Threw} exactly. {@code cause} carries the underlying
     * exception; {@code TextRenderer} appends its stack trace when {@code /set
     * fire.stack-trace true} is in effect (the story's own "stack trace on request"), the
     * message alone otherwise. {@code consequenceOutput} (US-36) is whatever was written
     * before the throw.
     */
    record FireFailed(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName, String message,
            @Nullable Throwable cause, String consequenceOutput) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /fire --agenda-group <g>} (US-22): {@code group} ran to completion without a
     * consequence throwing — otherwise identical to {@link RulesFired}, kept as its own record
     * rather than an added field so the common, ungrouped {@code /fire} never carries an empty
     * or {@code null} group name it has no use for.
     */
    record AgendaGroupFired(String group, int total, List<RuleFiring> byRule, boolean limitReached,
            String consequenceOutput) implements Outcome {}

    /** {@code /fire --agenda-group <g>} (US-22): a consequence threw — {@link FireFailed}'s own shape, with the group named. */
    record AgendaGroupFireFailed(String group, int firedBeforeFailure, List<RuleFiring> byRule, String ruleName,
            String message, @Nullable Throwable cause, String consequenceOutput) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * US-21: Ctrl-C was pressed while {@code inner}'s own fire was in progress, and
     * {@code InteractiveDriver} halted the engine (the only layer that constructs this — D-7,
     * {@code Shell}/{@code AgendaInspector} know nothing of terminals or signals). {@code
     * inner} is whichever fire-shaped outcome the halted call actually produced ({@link
     * RulesFired}, {@link FireFailed}, {@link AgendaGroupFired} or {@link
     * AgendaGroupFireFailed}) — {@code KieSession.fireAllRules()} returns normally with the
     * real partial count once halted from another thread, measured directly, never throwing,
     * so there is no separate "halted" shape to invent; this wraps whatever {@code inner}
     * already is. {@code isFailure()} defers to it — an interrupted fire is not itself a
     * failure (the author asked for it), but a consequence that also threw around the same
     * moment still is.
     */
    record FireInterrupted(Outcome inner) implements Outcome {
        @Override public boolean isFailure() {
            return inner.isFailure();
        }
    }

    /**
     * {@code /agenda} (US-22): every pending activation, grouped by agenda group (the default
     * group renders as {@code "MAIN"}, {@code kie-api}'s own name for it — {@code
     * AgendaGroup.MAIN}), each group's own entries in firing order (salience descending, ties
     * broken by creation order — the same tie-break a single group's real firing already uses).
     * Groups themselves are listed {@code MAIN} first, then every other name encountered,
     * alphabetically — this class does not attempt to reflect focus-stack order, which
     * {@code kie-api} does not expose.
     */
    record AgendaListed(List<PendingActivationGroup> groups) implements Outcome {}

    /** One agenda group's own pending activations, in firing order, for {@link AgendaListed}. */
    record PendingActivationGroup(String group, List<PendingActivation> activations) {}

    /** One pending activation: the rule it would fire, and the facts it matched, rendered. */
    record PendingActivation(String ruleName, List<String> matchedFacts) {}

    /**
     * {@code /query <patterns>} (US-24): an ad-hoc query's matches. {@code columns} is
     * {@code QueryRunner}'s own declaration-order scan of the pattern text — never
     * {@code QueryResults.getIdentifiers()}'s order, which solution-design.adoc D-10 records
     * as tracking the identifier names rather than their position in the text. {@code layout}
     * is `US-25`'s own addition, picking up `solution-design.adoc` D-7's original sketch of a
     * {@code Truncation} marker on this record — resolved as a three-valued layout selector
     * (`TextRenderer` needs three renderings, not a present/absent flag) rather than the
     * `Truncation` type itself, which nothing else in this record needs.
     */
    record QueryResult(List<String> columns, List<QueryRow> rows, Layout layout) implements Outcome {}

    /**
     * {@code TextRenderer}'s own three renderings of a {@link QueryResult} (US-25): {@code
     * TABLE} is the default, aligned table, with an overlong value truncated; {@code WRAP} is
     * the same table with truncation skipped, so the terminal's own line-wrapping shows a
     * value in full; {@code VERTICAL} is one {@code "column: value"} block per row. Selected
     * by {@code QueryCommand} from `/query`'s own leading {@code --wrap}/{@code --vertical}
     * flag — never decided inside {@code TextRenderer}, which stays a pure function of an
     * {@code Outcome} and its render {@code Options} (D-7).
     */
    enum Layout { TABLE, WRAP, VERTICAL }

    /** One row of a {@link QueryResult}: one cell per {@link QueryResult#columns} entry, in that order. */
    record QueryRow(List<FieldValue> cells) {}

    /**
     * {@code /help} with no argument (US-05): every registered command, one {@link
     * CommandSummary} each, in {@code CommandRegistry}'s own registration order — grouping by
     * {@link CommandSummary#topic()} while preserving that order is {@code TextRenderer}'s
     * job, not this record's.
     */
    record CommandsListed(List<CommandSummary> commands) implements Outcome {}

    /** One row of a {@link CommandsListed} listing — a command's name, topic, syntax and one-line help. */
    record CommandSummary(String topic, String name, String syntax, String help) {}

    /**
     * {@code /help <command>} (US-05): one command's full syntax, its help text and one
     * concrete example invocation, read straight from {@code ShellCommand} — nothing here is
     * computed, only carried through.
     */
    record CommandDetailed(String name, String syntax, String help, String example) implements Outcome {}

    /**
     * Any {@code /word} that resolved to no {@code CommandRegistry} entry (US-05) — replaces
     * the earlier "is not implemented in this version" fallback, which falsely implied every
     * unrecognized token named a real, merely-unbuilt command. {@code suggestions} is {@code
     * CommandRegistry.suggest}'s own bounded, edit-distance result, carried through rather
     * than recomputed by {@code TextRenderer}. An error, not a confirmation (P-7): {@code
     * TextRenderer} must not suppress this by {@code --quiet}, the same treatment {@link
     * Rejected} already gets.
     */
    record UnknownCommand(String attempted, List<String> suggestions) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /list}, {@code /list --all} or {@code /list <kind>} (US-26): every snippet the
     * request matched, one {@link SnippetSummary} each, in {@code SnippetStore.all()}'s own
     * id order. An empty {@code snippets} is what the story's own "nothing is defined"
     * renders from — the emptiness is carried here as data, the same discipline {@link
     * FactsListed#rows} already follows.
     */
    record SnippetsListed(List<SnippetSummary> snippets) implements Outcome {}

    /**
     * One row of a {@link SnippetsListed} listing: a snippet's id, kind, current status and
     * its own first line of source ("headline") — the compact identification the default
     * listing needs, not the full body {@link SnippetShown} alone carries (US-26's own
     * `/facts`-vs-`/facts $N`-shaped split). {@code status} is carried even when every row is
     * {@code ACTIVE} (plain {@code /list}) so {@code TextRenderer} has one table shape for
     * both that case and {@code --all}, not two to keep in sync.
     */
    record SnippetSummary(int id, SnippetKind kind, SnippetStatus status, String headline) {}

    /**
     * {@code /list <id>} (US-26): one snippet's complete, verbatim, multi-line {@code source}
     * — untouched, "ready to copy" (the story's own wording) — whatever its current {@code
     * status}. Never mutates anything; {@code SnippetStore.byId} already returns a snippet
     * regardless of status, an id being permanent once assigned.
     */
    record SnippetShown(int id, SnippetKind kind, SnippetStatus status, String source) implements Outcome {}

    /**
     * {@code /rules} (US-28): every compiled rule (never a query — `RuleBaseInspector`'s own
     * `getKnowledgeType()` filter), joined with its {@code SnippetStore} id (D-19), followed
     * by declared types/queries/functions/globals/imports summarised by count. {@code
     * importCount} comes from {@code SnippetStore} alone — {@code kie-api}'s own {@code
     * KiePackage} has no concept of an import at all — and is always {@code 0} until
     * {@code US-06} ships.
     */
    record RulesOverview(List<RuleSummary> rules, int typeCount, int queryCount,
            int functionCount, int globalCount, int importCount) implements Outcome {}

    /**
     * One row of a {@link RulesOverview} listing: a rule's snippet id (the join can in
     * principle miss, even though every real caller installs a rule into {@code RuleBase} and
     * {@code SnippetStore} together and it never should in practice — {@code null} says so
     * honestly), name, salience and agenda group. {@code agendaGroup} is {@code null} whenever
     * the rule declared none — never the engine's own default literal (C-15), so a rule is
     * never shown as though its author assigned a group they did not.
     */
    record RuleSummary(@Nullable Integer snippetId, String name, int salience, @Nullable String agendaGroup) {}

    /**
     * {@code /rules <name>} (US-28): one rule's full attributes — salience, agenda group
     * (same {@code null}-for-default treatment as {@link RuleSummary}), {@code no-loop},
     * {@code lock-on-active}, dialect — and its verbatim source, the same {@code SnippetStore}
     * join {@code /list <id>} (US-26) already reads.
     */
    record RuleDetailShown(@Nullable Integer snippetId, String name, int salience, @Nullable String agendaGroup,
            boolean noLoop, boolean lockOnActive, String dialect, String source) implements Outcome {}

    /**
     * {@code /types} (US-28): every declared type, its fields and its origin. An empty {@code
     * types} is what "no types" renders from — the emptiness carried as data, the same
     * discipline {@link FactsListed#rows}/{@link SnippetsListed#snippets} already follow.
     */
    record TypesListed(List<TypeSummary> types) implements Outcome {}

    /**
     * One row of a {@link TypesListed} listing: a declared type's simple name, its fields
     * ({@link FieldSpec}, the same record {@link Defined}/{@link Replaced} already carry —
     * name paired with declared type, not a fourth near-identical pair record) and its
     * origin.
     */
    record TypeSummary(String name, List<FieldSpec> fields, TypeOrigin origin) {}

    /**
     * Where a type came from (US-28). {@code IMPORTED} is unreachable until {@code US-06}
     * ships an import mechanism — declared anyway so {@code /types}'s eventual second origin
     * needs no {@code Outcome} change when it arrives.
     */
    enum TypeOrigin { DECLARED, IMPORTED }

    /**
     * {@code /drop} (US-27, D-21): asks whether to proceed — a type's live facts would
     * otherwise be silently affected. {@code factsToRetract} is never empty when this is
     * constructed; confirmation is only ever asked when there is something to warn about.
     * Carries no callback — the deferred action lives in {@code Shell}'s own {@code
     * pendingConfirmation} field, resolved by the next call to {@code Shell.execute}, never
     * part of this record, so this stays ordinary, comparable data (D-21's own note on why
     * the one function-valued field in this project's design lives outside {@code Outcome}).
     */
    record ConfirmationRequired(String action, List<FactRow> factsToRetract) implements Outcome {}

    /**
     * {@code /drop} (US-27): a rule, query, or declared type was removed from the rule base
     * — one shape for all three cases. {@code retracted} is {@code List.of()} for a rule or
     * query, and for a type with no live facts; non-empty only when a type's own facts were
     * retracted first — the same "empty list, not a second outcome case" discipline {@link
     * TypeRedefined#retracted} already established.
     */
    record Dropped(int snippetId, SnippetKind kind, String name, List<FactRow> retracted) implements Outcome {}

    /**
     * {@code /drop} (US-27) could not proceed: an unknown snippet ({@code reason = "no such
     * snippet"}), or a rule that still references the target ({@code reason} names it and its
     * snippet id, D-20 — the engine's own rejection, translated, never a dependency graph this
     * project built itself). An error, per the story's own "an error is reported" wording —
     * never suppressed by {@code --quiet} (P-7).
     */
    record DropRefused(String target, String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /save} (US-29): {@code count} active definitions were written to {@code path}.
     * A confirmation of a mutation, suppressible by {@code --quiet} like {@link Inserted}/
     * {@link Dropped} — but its rendered text always states plainly that only definitions
     * were saved (the story's own "Working memory is not persisted" scenario), never merely
     * implied by what this record does not carry.
     */
    record Saved(String path, int count) implements Outcome {}

    /**
     * {@code /save} (US-29) could not write {@code path} — an error, per the story's own "the
     * failure is reported" wording, never suppressed by {@code --quiet} (P-7). Constructed
     * only after a temp-file-then-atomic-move write has already failed or been abandoned, so
     * {@code path} itself never ends up holding a partial file.
     */
    record SaveFailed(String path, String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /save} (US-29): {@code path} already exists and {@code --force} was not given.
     * A dedicated shape, not a reuse of {@link ConfirmationRequired} (US-27) — that record's
     * {@code factsToRetract} is never empty by its own contract, and an overwrite has no
     * facts to list at all; D-21's own note anticipated this story might need something
     * different once actually built. Never suppressed by {@code --quiet} — a question, not a
     * confirmation of a mutation that already happened.
     */
    record OverwriteConfirmationRequired(String path) implements Outcome {}

    /**
     * {@code /drop}/{@code /save} (US-35): the command just asked {@code D-21}'s own pending
     * question, but {@code Shell.disableConfirmations()} was called — no human is present to
     * answer, so the question is refused outright rather than left to consume the caller's
     * next line (the milestone plan's own `<<confirmation>>` hazard: a script line meant as
     * its own command would otherwise be silently reinterpreted as a "yes"/"no" answer).
     * {@code question} is read structurally off whichever of {@link ConfirmationRequired}/
     * {@link OverwriteConfirmationRequired} the command actually constructed — this type
     * replaces that outcome, it does not wrap it, so neither command needs to know
     * non-interactive mode exists.
     */
    record NonInteractiveConfirmationRefused(String question) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ------------------------------------------------------------------------- US-30: /open

    /**
     * {@code /open <path>} (US-30) replayed every line of {@code path} through {@code
     * Shell.execute}, as {@code ScriptRunner} does. {@code succeeded} and {@code failed}
     * count DRL <em>definitions</em> only — a {@code declare}, {@code rule}, {@code query},
     * {@code function}, {@code global} or {@code import} that reached the compiler — never a
     * {@code /command} line the file also replayed, per `docs/user-stories.adoc`'s own
     * amended "a summary states how many succeeded and how many failed": no {@code Outcome}
     * this shell returns marks a command's own result as pass/fail in general, so a command
     * line's own outcome runs and is reported exactly as it would be if typed, uncounted
     * here. {@code failures} is empty exactly when {@code failed} is zero. {@link
     * #isFailure()} reads {@code failed} rather than a fixed value (US-35): a load where
     * everything succeeded is not a failure; one with anything failing is.
     */
    record FileLoaded(String path, int succeeded, int failed, List<FileLoadFailure> failures)
            implements Outcome {
        @Override public boolean isFailure() {
            return failed() > 0;
        }
    }

    /**
     * One DRL definition inside a file loaded by {@code /open} that failed to compile.
     * {@code fileLine} is where the definition <em>began</em> in the file — not a coordinate
     * merged with {@code diagnostics}' own, which stays located in the definition's own text
     * exactly as {@link Diagnostic} always is (US-15, C-4): inventing one combined number
     * would misreport whichever half it did not come from (P-10). {@code diagnostics} is
     * empty only for a definition that was still incomplete when the file ended — a
     * synthetic diagnostic with no source line, since nothing was ever submitted to the
     * engine to diagnose.
     */
    record FileLoadFailure(int fileLine, List<Diagnostic> diagnostics) {}

    /** {@code /open <path>} (US-30): {@code path} does not exist or could not be read. An error (P-7), never suppressed, and nothing was replayed — the session is unchanged (P-6). */
    record FileLoadRefused(String path, String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ---------------------------------------------------------------------------- US-13: /edit

    /**
     * {@code /edit [id]} (US-13): the editor exited having produced more than one complete
     * unit — a rare shape none of the story's own scenarios exercise (each names exactly one
     * definition), but a real one an editor session is not prevented from producing, and P-8
     * forbids silently keeping only the last of them. Exactly one unit uses the unit's own
     * {@code Outcome} directly instead of wrapping it here — indistinguishable from having
     * typed it at the prompt, which is what every one of the story's scenarios describes.
     */
    record EditSubmitted(List<Outcome> results) implements Outcome {
        @Override public boolean isFailure() {
            return results.stream().anyMatch(Outcome::isFailure);
        }
    }

    /**
     * {@code /edit} (US-13): no candidate editor command — neither {@code $EDITOR} nor the
     * built-in fallback — could be launched. Whatever was pending (a partial snippet, a
     * recorded snippet's own text) is untouched; nothing was ever handed to
     * {@code Shell.execute} (P-6).
     */
    record EditorUnavailable(String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ---------------------------------------------------------------------------- US-09: /eval

    /**
     * {@code /eval <expression>} (US-09): the expression's value, evaluated once through
     * {@code QueryRunner.evaluate}'s transient-query mechanism (D-10) — not MVEL, which is
     * measured unable to reach a DRL function at all. {@code rendered} is the same notation
     * every other value in this shell uses (D-16), via {@code FactCodec.renderAny}. The
     * session is never touched: no fact inserted, no rule fired, nothing recorded (the
     * story's own "the session is not modified"). {@code rendered} is the literal text
     * {@code "null"} for both a genuinely {@code null}-returning expression and a {@code
     * void}-returning one — the one distinction `/eval` cannot recover, stated in
     * `docs/user-stories.adoc`'s own `NOTE`.
     */
    record Evaluated(String expression, String rendered) implements Outcome {}

    /**
     * {@code /eval <expression>} (US-09): the expression compiled but threw at runtime — a
     * function it called failed, say. No location: this is not a compile diagnostic (see
     * {@link Rejected} for that case, used when the expression itself does not compile), so
     * there is no line, column or snippet to point at (P-10) — only the message the failure
     * actually carried. An error (P-7), never suppressed by {@code --quiet}. The session is
     * never touched either way.
     */
    record EvalFailed(String expression, String message) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * Any {@code /word} typed with no command prefix, and any DRL-shaped-but-unrecognised
     * input, that is neither a `/command` nor a construct {@link
     * dev.kierat.drlshell.InputClassifier} recognizes (US-09) — the DRL-input
     * equivalent of {@link UnknownCommand}: the two differ in exactly the respect that
     * matters (one names a `/command` typo, the other names input that is not a command at
     * all), so this is not a reuse of it. An error (P-7), never suppressed by {@code
     * --quiet} — {@link UnknownCommand}'s own reasoning for that applies here verbatim.
     */
    record NotADefinition(String input) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ------------------------------------------------------------------------- US-06: imports

    /**
     * An import installed (US-06). {@code name} is the simple name it introduces into scope,
     * {@code fullyQualifiedName} what that name now means.
     */
    record Imported(int snippetId, String name, String fullyQualifiedName, boolean staticImport)
            implements Outcome {}

    /**
     * The same type imported again (US-14, as amended): a fresh snippet supersedes the earlier
     * one and nothing about what the name means changes. Worth its own variant rather than
     * {@link Replaced}, because the reassurance — <em>nothing moved</em> — is the whole content
     * of the message, and {@code Replaced}'s wording would imply the opposite.
     */
    record Reimported(int snippetId, int previousSnippetId, String name, String fullyQualifiedName)
            implements Outcome {}

    /**
     * A refused attempt to bind an already-bound simple name to a different type (US-14, as
     * amended; {@code C-20}).
     *
     * <p>Not a {@link Rejected}: nothing was compiled, so there is no diagnostic, no line and no
     * source text to quote. What the author needs is the two fully-qualified names and the
     * snippet that holds the binding — which is why this carries those and nothing else.
     *
     * <p>This is the one place the shell pre-empts the compiler rather than deferring to it
     * (D-6). Justified narrowly: the engine accepts the second import silently and blames a
     * <em>rule</em> the author writes later. See {@code C-20}, and US-14's own amendment note.
     */
    record ImportRebindingRefused(String name, String boundFullyQualifiedName, int boundSnippetId,
            String attemptedFullyQualifiedName) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // -------------------------------------------------------------------------- US-11: globals

    /**
     * A {@code global} declared for the first time (US-11). Not {@link Defined} with {@code
     * SnippetKind.GLOBAL}: a global carries its declared type and its own invalidation count,
     * neither of which {@code Defined}'s shared shape (snippet id, kind, name, fields) has room
     * for, and every other kind reusing that shape needs neither.
     *
     * <p>{@code rulesInvalidated}/{@code queriesInvalidated} are how many active rule/query
     * resources this declaration rewrote under the new preamble — zero for the first global in
     * an empty session, but never assumed zero (C-1: even a session's <em>first</em> global must
     * rewrite every pre-existing rule and query, since each needs its own preamble copy). The
     * milestone plan's own {@code <<refire>>} finding is that this rewrite has a real re-fire
     * cost the author must be told about, not left to discover on the next {@code /fire}.
     */
    record GlobalDeclared(int snippetId, String name, String declaredType,
            int rulesInvalidated, int queriesInvalidated) implements Outcome {}

    /**
     * A {@code global} redeclared under a name already active (US-11) — {@code declaredType} may
     * or may not differ from the superseded snippet's own; either is an ordinary redefinition
     * (C-20's own contrast with an import's sticky binding, measured: a global is not sticky).
     * By the time this is ever constructed, {@code RuleBase.probeMultiReplacement} has already
     * proven the whole invalidation batch compiles together, so a redefinition that would break
     * a dependent never reaches this far — it is refused as {@link Rejected} instead, with
     * nothing changed.
     */
    record GlobalRedeclared(int snippetId, int previousSnippetId, String name, String declaredType,
            int rulesInvalidated, int queriesInvalidated) implements Outcome {}

    /**
     * {@code /global <name> = <expr>} (US-11): the expression evaluated once through {@code
     * FactCodec.evaluateExpression} (US-23's own addition, its second real caller) and set via
     * {@code KieSession.setGlobal}. {@code renderedValue} is the same D-16 notation every other
     * value in this shell uses, via {@code FactCodec.renderAny} — the story's own "confirmed
     * with the value's type" is exactly what that rendering already carries for a declared-type
     * value.
     */
    record GlobalAssigned(String name, String renderedValue) implements Outcome {}

    /**
     * {@code /globals}' whole answer (US-11): every <em>declared</em> global
     * ({@code KiePackage.getGlobalVariables()}, present from the moment it is declared, before
     * any assignment) joined with whichever are currently <em>assigned</em>
     * ({@code session.getGlobals()}) — two different APIs, measured
     * (`docs/tasks/M5/milestone-a-complete-rule-language.adoc`'s own {@code <<globals-hazards>>}
     * ), never one. An unassigned global's row renders its value as the same literal {@code
     * "null"} an ordinary unset field already does (D-16), not a blank or a special marker.
     */
    record GlobalsListed(List<GlobalRow> rows) implements Outcome {}

    /** One row of {@link GlobalsListed}: a declared global's name, type, and current rendered value. */
    record GlobalRow(String name, String declaredType, String renderedValue) {}

    // -------------------------------------------------------------------------- US-11a: /set

    /** One row of {@link SettingsListed}: a shell setting's name, current value and default. */
    record SettingRow(String name, String value, String defaultValue) {}

    /**
     * {@code /set}'s whole answer with no argument (US-11a): every shell setting {@code
     * D-18}'s own name→value map holds, with its current value and its fixed default —
     * {@link GlobalsListed}'s own shape, not a confirmation of a mutation, so never suppressed
     * by {@code --quiet}.
     */
    record SettingsListed(List<SettingRow> rows) implements Outcome {}

    /**
     * {@code /set <name> <value>} (US-11a): a setting changed, effective on the very next line
     * read — {@code Settings} is owned by {@code Shell} and mutated in place, never captured,
     * so there is nothing else for "immediately" to mean. {@code value} is the canonical
     * stored form, not the raw argument text — {@link GlobalAssigned#renderedValue}'s own
     * choice over a raw expression.
     */
    record SettingChanged(String name, String value) implements Outcome {}

    /**
     * {@code /set <name> <value>} against a name {@code Settings} does not hold (US-11a) —
     * {@link UnknownCommand}'s own shape, "setting" for "command": the story's own "an error
     * lists the settings that do [exist]" is exhaustive, not a Levenshtein-suggested subset,
     * so this carries every known name rather than {@code CommandRegistry.suggest}'s narrower
     * list. An error, never suppressed by {@code --quiet} (`P-7`).
     */
    record UnknownSetting(String attempted, List<String> knownNames) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ------------------------------------------------------------------ US-04: the session classpath

    /**
     * {@code /classpath}'s whole answer (US-04): every entry the session classpath holds, as
     * resolved absolute paths, in resolution order. Empty for a session nobody has extended —
     * rendered as a plain statement to that effect, never as an empty listing.
     */
    record ClasspathListed(List<String> entries) implements Outcome {}

    /**
     * A classpath entry accepted (US-04). Carries the pieces of the story's own transcript —
     * the resolved absolute path, and what the rebuild that proved the entry harmless actually
     * found — never the finished sentence (D-16).
     *
     * <p>{@code ruleCount}/{@code queryCount}/{@code factCount} are read <em>after</em> the
     * append, from the live session, so they report what the author now has rather than what
     * the candidate build hoped for. Under this story's design an append never changes any of
     * the three; reporting them is how the author sees that for themselves.
     */
    record ClasspathExtended(String resolvedPath, int ruleCount, int queryCount, long factCount)
            implements Outcome {}

    /**
     * A classpath entry refused (US-04) — one shape for both refusals, because the outcome is
     * identical: nothing changed. {@code reason} carries the plain cause (the path does not
     * exist, it is already on the classpath, it would break what already built);
     * {@code broken} is empty except for the last of those.
     *
     * <p>An error, never a confirmation. C-18 makes an append irreversible, so refusing is the
     * only way to keep P-6, and the author needs to be told what to do instead.
     */
    record ClasspathRejected(String path, String reason, List<BrokenSnippet> broken)
            implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // --------------------------------------------------------------------------- US-03: /reset

    /**
     * {@code /reset} with no argument (US-03): every snippet discarded, the {@code KieBase}
     * rebuilt empty, working memory emptied and fact-handle ids restarted at {@code $1} — the
     * session classpath itself is preserved (D-11's own documented escape hatch, not a fourth
     * thing this command wipes). Carries no data: the story's own "the shell reports 'Session
     * reset.'" is the whole of what there is to say, the same "nothing to carry" shape any other
     * no-argument confirmation would take.
     *
     * <p>{@code /reset --facts} needs no dedicated record: it means exactly what {@link
     * AllRetracted} already means — every live fact retracted, count only — so {@code
     * ResetCommand} reuses it rather than a second record for the same claim (P-4).
     */
    record SessionReset() implements Outcome {}

    /**
     * One snippet a candidate classpath would stop compiling (US-04), with every reason the
     * engine gave for it — a single resource routinely draws more than one message, and
     * dropping all but the first would hide the one that actually explains the clash.
     *
     * <p>{@code snippetId} is {@code @Nullable} for the same reason {@link RuleSummary}'s is: a
     * build failure's path may be one this shell never wrote, and manufacturing an id for it
     * would be inventing information (P-10). Deliberately <em>not</em> a {@link Diagnostic}: a
     * diagnostic is located in text the user has just typed, and these failures are about
     * snippets typed long ago, whose preamble line counts this command does not hold — a line
     * number here would be a guess.
     */
    record BrokenSnippet(@Nullable Integer snippetId, String name, List<String> reasons) {}

    record FieldSpec(String name, String type) {}

    // ------------------------------------------------------------------------- US-31: command history

    /**
     * {@code /history}'s whole answer: every recorded entry, oldest first. {@code headline} is
     * the entry's own *first line* only — {@code /list}'s own default-listing split ("brief by
     * default, full text only on request") applied here, since a multi-line entry's complete
     * text is exactly what a {@code /!}/{@code --rerun} replay submits, not something this
     * listing needs to show twice. Empty for a session with nothing recorded yet — rendered as
     * a plain statement to that effect, the same register {@code ClasspathListed}'s own empty
     * case already uses, never an empty table.
     */
    record HistoryListed(List<HistoryRow> entries) implements Outcome {}

    /** One recorded entry: its 1-based sequence number and its own first line. */
    record HistoryRow(int sequenceNumber, String headline) {}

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
     * <p>{@code snippetId} is {@code null} for a diagnostic {@code Shell} manufactures before
     * any resource ever reaches the engine — a {@code declare} block with no type name to key a
     * snippet on, say — as opposed to one translated from an engine {@code Message}, which
     * always names the resource it was building.
     */
    record Diagnostic(@Nullable SnippetId snippetId, String message, int line, @Nullable Integer column, String sourceLine) {}
}
