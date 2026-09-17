package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.engine.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.spi.Connector;

/**
 * What a completed submission produced: {@link Shell#execute} returns data, never text, and never
 * writes to a stream.
 *
 * <p>Snippet ids are raw {@code int}s rather than the typed id deliberately: an outcome is what
 * the shell hands back to a caller that has no reason to depend on the definitions package.
 *
 * <p>{@code Defined} and {@code Replaced} carry the construct kind so the renderer can word a
 * confirmation for whichever construct was installed, without a second pair of outcome cases per
 * kind. Both carry a field list: it is a declaration's fields, empty for a rule, and for a
 * replacement the fields of the definition that now replaces the old one.
 *
 * <p><b>Every list crossing this interface is defensively copied in a compact constructor.</b>
 * Most construction sites already passed an unmodifiable result, but a few passed a live,
 * caller-held list - harmless only because nothing mutates an outcome after construction today.
 * A new record with a list component needs the same copy, unless a null element is genuinely
 * legitimate for it, in which case an unmodifiable wrapper around a copy is the right substitute.
 * Checked per record, never assumed.
 */
public sealed interface Outcome {

    /**
     * Whether this outcome represents a failure. Defaults {@code false} and is overridden
     * {@code true} on every variant {@code TextRenderer}'s own {@code switch} already treats as
     * an error never suppressed by {@code --quiet} - that comment, at each render case, is this
     * method's own specification. Deliberately not an exhaustive {@code switch} over the sealed
     * hierarchy: a future variant answers this the same way a plain value type answers an
     * unasked question, honestly, by not claiming to be a failure until it is taught to.
     */
    default boolean isFailure() {
        return false;
    }

    /** A new snippet was compiled and installed. */
    record Defined(int snippetId, SnippetKind kind, String name, List<FieldSpec> fields) implements Outcome {
        public Defined {
            fields = List.copyOf(fields);
        }
    }

    /**
     * A snippet replaced an earlier one of the same name; {@code previousSnippetId} names it.
     * Only ever constructed for {@code SnippetKind.RULE}, {@code SnippetKind.FUNCTION} or
     * {@code SnippetKind.QUERY} - a {@code DECLARE} redefinition reports {@link TypeRedefined}
     * instead, which also carries the facts the redefinition requires it retract.
     */
    record Replaced(int snippetId, int previousSnippetId, SnippetKind kind, String name,
            List<FieldSpec> fields) implements Outcome {
        public Replaced {
            fields = List.copyOf(fields);
        }
    }

    /**
     * {@code inner} is the rule's own ordinary {@link Defined}/{@link Replaced} - submitting it
     * introduced or changed a resource carrying {@code agenda-group}/{@code ruleflow-group},
     * which {@code RuleBase} cannot do without replacing the live session. {@code
     * refiredEligibleCount} is how many live facts were carried across that replacement, by the
     * same object reference - every one of them is now eligible to match and fire again,
     * including against a rule that had already consumed it once (a session cannot be handed an
     * agenda, so this is not avoidable while the attribute is supported at all). {@code
     * isFailure()} defers to {@code inner} - this wrapper states an additional fact about a
     * success, it does not change whether the submission succeeded.
     */
    record WorkingMemoryRefreshed(Outcome inner, int refiredEligibleCount) implements Outcome {
        @Override public boolean isFailure() {
            return inner.isFailure();
        }
    }

    /**
     * A declared type was redefined: every live fact of that type was retracted <em>before</em>
     * the replace was attempted (a stale handle's retraction is a silent no-op, so it must
     * happen first) and is listed in {@code retracted}, in the assignment notation, so it can
     * be pasted back in. {@code retracted} is {@code List.of()} when no facts of the type
     * existed to retract - the common case.
     */
    record TypeRedefined(int snippetId, int previousSnippetId, String name,
            List<FieldSpec> fields, List<FactRow> retracted) implements Outcome {
        public TypeRedefined {
            fields = List.copyOf(fields);
            retracted = List.copyOf(retracted);
        }
    }

    /**
     * A declared type's redefinition failed to compile, but facts of that type had already
     * been retracted before the attempt could be known to fail - a declared, narrow deviation
     * from the usual "a rejected submission leaves the session untouched" rule. {@code
     * diagnostics} is exactly what a plain {@link Rejected} would have carried; {@code
     * retracted} is never empty when this case is constructed - a failed redefinition with no
     * facts present stays a plain {@link Rejected}, since nothing was lost. The previous
     * definition of {@code name} remains in force: {@code RuleBase.replace}'s own existing
     * compensation restores it, unaffected by this deviation.
     */
    record TypeRedefinitionFailed(List<Diagnostic> diagnostics, String name,
            List<FactRow> retracted) implements Outcome {
        public TypeRedefinitionFailed {
            diagnostics = List.copyOf(diagnostics);
            retracted = List.copyOf(retracted);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    /** The submission was rejected; the rule base and working memory are unchanged. */
    record Rejected(List<Diagnostic> diagnostics) implements Outcome {
        public Rejected {
            diagnostics = List.copyOf(diagnostics);
        }

        /**
         * The one-diagnostic rejection every caller that refuses <em>its own</em> argument
         * builds - a message this shell wrote itself, against the single line the user typed,
         * with no snippet id and no engine coordinates to carry ({@code line} is 1 because that
         * line is the whole of the source text).
         *
         * <p>Written out by hand in a dozen places before this existed, including four command
         * classes each holding a byte-identical private {@code rejected} helper. Nothing about
         * the shape was ever in doubt; having it named once is what stops the thirteenth caller
         * inventing a slightly different one - a {@code line} of 0, say, which
         * {@code TextRenderer} renders differently.
         *
         * <p>Not for a diagnostic translated from the engine: those carry a real line, usually a
         * snippet id, and sometimes a column, and are built by {@code DiagnosticMapper}.
         */
        public static Rejected of(String message, String sourceLine) {
            return new Rejected(List.of(new Diagnostic(null, message, 1, null, sourceLine)));
        }

        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * The execute path's own backstop: a runtime exception escaped every reachability argument
     * made for the throw site that produced it. {@code input} is the line being processed,
     * verbatim; {@code cause} is the raw throwable, rendered as a stack trace only when the
     * stack-trace setting is on.
     *
     * <p>This is not a substitute for arguing a new throw site unreachable before adding it. It
     * exists so that the argument being wrong, someday, costs a failure-shaped line instead of
     * the whole session.
     */
    record InternalError(String input, Throwable cause) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * The engine could not be reached mid-call - {@code Q-5}'s "disconnected" third, caught at
     * {@code Shell.execute} from an uncaught {@code EngineUnavailableException} for whichever of
     * the eight engine-reading commands does not translate the failure into something more
     * specific itself ({@code US-42}'s "a dropped connection is reported, not swallowed"). Unlike
     * {@link InternalError}, this is not an argument that went wrong - it is the ordinary shape
     * of a process boundary, reported as {@code P-7} requires: only what the engine said, never
     * claiming a change happened that this shell cannot confirm.
     */
    record EngineUnavailable(String message) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * A connector was built against a different shape of {@code Engine} than the one this shell
     * loaded it with - {@code Q-7}'s versioning answer, caught at {@code Shell.execute} from an
     * uncaught {@code IncompatibleEngineException}. Reported as a mismatch between shell and
     * connector, never rendered as this project's own internal error.
     */
    record IncompatibleEngine(String message) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code Q-10}'s own new obligation (T-9, M18), {@code US-42}'s eighth scenario: a command
     * needed the remote session to reach a quiescent instant, the connector waited up to its own
     * bound and gave up, and the service is reported idle - a specific, true statement - rather
     * than the command hanging, or the timeout reaching the author as an internal error.
     */
    record EngineIdle(String message) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code d-stale} (T-10, M18), {@code US-42}'s own last scenario: {@code $N} names a
     * generation this session's engine no longer holds - {@code C-21} locally, "the server
     * restarted" remotely, the identical failure reported the identical way. Never conflated
     * with an ordinary retracted or never-issued id, which stays {@code Outcome.NoOp}/{@code
     * Outcome.Rejected}'s own existing "unknown or has been retracted" wording exactly as before.
     */
    record StaleReference(String message) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /** The command was well-formed but changed nothing, said explicitly rather than implied. */
    record NoOp(String explanation) implements Outcome {}

    /**
     * A fact was constructed and inserted into working memory; {@code fields} are rendered in
     * the canonical assignment notation, read back through {@code FactCodec.fieldsOf} rather
     * than a second, ad-hoc reflective read. No rule fires as a result - {@code /insert} never
     * calls {@code fireAllRules()}; that is {@code /fire}'s job.
     */
    record Inserted(int handleId, String typeName, List<FieldValue> fields) implements Outcome {
        public Inserted {
            fields = List.copyOf(fields);
        }
    }

    /**
     * Several facts inserted from one {@code /insert a; b} command; each element is exactly
     * what a single-value insert of that fact alone would have reported.
     */
    record InsertedMany(List<Inserted> inserted) implements Outcome {
        public InsertedMany {
            inserted = List.copyOf(inserted);
        }
    }

    /**
     * A fact named by {@code $N} was replaced in place: the object behind the handle changed,
     * but the handle and its id did not - {@code KieSession.update} preserves handle identity.
     * {@code fields} are the fact's complete new value, rendered exactly as {@link Inserted}
     * renders one, so a field dropped by mistake is visible on the next line.     *
     * <p>{@code reducedNote}, when present, is {@code US-43}'s third state showing through: the
     * facts this acted on were matched <em>here</em>, by {@link
     * dev.kierat.drlshell.command} 's own reduced filter over an attached engine's
     * enumeration, not by the engine's own DRL semantics. Empty for every local mutation, and
     * empty for a bare {@code --all}, which matched nothing at all (post-M19 review, {@code Y1}).
     */
    record FactReplaced(int handleId, String typeName, List<FieldValue> fields,
            Optional<String> reducedNote) implements Outcome {
        public FactReplaced {
            fields = List.copyOf(fields);
        }

        /** The full-semantics form every local call site uses. */
        public FactReplaced(int handleId, String typeName, List<FieldValue> fields) {
            this(handleId, typeName, fields, Optional.empty());
        }

        public FactReplaced withReducedNote(Optional<String> note) {
            return new FactReplaced(handleId, typeName, fields, note);
        }
    }

    /**
     * Several facts replaced by one {@code /update --all <pattern> <value>} command; each
     * element is exactly what updating that one fact alone would have reported, mirroring
     * {@link InsertedMany}/{@link RetractedMany}. Unlike a single-target update, the bulk path
     * applies unconditionally - no fact is skipped as a no-op, since {@code --all} is an
     * explicit instruction to act on every match, not a single deliberate edit the ordinary
     * no-op guard exists to protect.
     */
    record FactReplacedMany(List<FactReplaced> replaced, Optional<String> reducedNote) implements Outcome {
        public FactReplacedMany {
            replaced = List.copyOf(replaced);
        }

        /** The full-semantics form every local call site uses. */
        public FactReplacedMany(List<FactReplaced> replaced) {
            this(replaced, Optional.empty());
        }
    }

    /**
     * A fact named by {@code $N} was retracted from working memory; {@code fields} are its
     * value at the moment of deletion, read through {@code FactCodec.fieldsOf} <em>before</em>
     * the session-level delete - a handle's object cannot be read back once retracted.
     * Definitions are never touched by a {@code /delete}.     *
     * <p>{@code reducedNote}, when present, is {@code US-43}'s third state showing through: the
     * facts this acted on were matched <em>here</em>, by {@link
     * dev.kierat.drlshell.command} 's own reduced filter over an attached engine's
     * enumeration, not by the engine's own DRL semantics. Empty for every local mutation, and
     * empty for a bare {@code --all}, which matched nothing at all (post-M19 review, {@code Y1}).
     */
    record Retracted(int handleId, String typeName, List<FieldValue> fields,
            Optional<String> reducedNote) implements Outcome {
        public Retracted {
            fields = List.copyOf(fields);
        }

        /** The full-semantics form every local call site uses. */
        public Retracted(int handleId, String typeName, List<FieldValue> fields) {
            this(handleId, typeName, fields, Optional.empty());
        }

        public Retracted withReducedNote(Optional<String> note) {
            return new Retracted(handleId, typeName, fields, note);
        }
    }

    /**
     * Several facts retracted from one {@code /delete $1 $3} command; each element is exactly
     * what deleting that one fact alone would have reported, mirroring {@link InsertedMany}.
     */
    record RetractedMany(List<Retracted> retracted) implements Outcome {
        public RetractedMany {
            retracted = List.copyOf(retracted);
        }
    }

    /**
     * A batch of facts retracted, count only - no per-fact listing. Definitions remain in force;
     * this only ever follows a loop of session deletes, never a rule-base mutation.
     *
     * <p><b>{@code workingMemoryFullyCleared}</b> is true for a bare {@code /delete --all} or
     * {@code /reset --facts}, where working memory genuinely is empty afterward, which is what
     * clears the "facts have changed since the last fire" marker. A pattern-scoped
     * {@code /delete --all} retracts only what matched and passes false: trusting this outcome's
     * shape to mean "everything is gone" regardless of which producer built it used to clear that
     * marker even when an unrelated, still-pending activation was left untouched. A scoped delete
     * is not the same claim as an unscoped one, even though both render the identical line.
     */
    record AllRetracted(int count, boolean workingMemoryFullyCleared,
            Optional<String> reducedNote) implements Outcome {
        /** {@code workingMemoryFullyCleared} defaults {@code true} - every pre-existing call
         * site (a genuine {@code /delete --all} or {@code /reset --facts}) keeps meaning
         * exactly what it always meant; only {@code /delete --all <pattern>} passes
         * {@code false} explicitly. */
        public AllRetracted(int count) {
            this(count, true, Optional.empty());
        }

        /** The full-semantics scoped form - a local {@code /delete --all <pattern>}. */
        public AllRetracted(int count, boolean workingMemoryFullyCleared) {
            this(count, workingMemoryFullyCleared, Optional.empty());
        }
    }

    /**
     * {@code /facts}, with no argument or filtered to a bare type name: every live fact this
     * command found, in {@code FactHandleRegistry}'s own assignment order. An empty {@code
     * rows} is what "no facts" renders from - the emptiness is carried here as data, not as a
     * separate outcome case.
     */
    record FactsListed(List<FactRow> rows, Optional<String> reducedNote) implements Outcome {
        public FactsListed {
            rows = List.copyOf(rows);
        }

        /** The ordinary, full-semantics form every caller but the reduced pattern path uses. */
        public FactsListed(List<FactRow> rows) {
            this(rows, Optional.empty());
        }
    }

    /**
     * One row of a {@link FactsListed} table: a fact's handle id, type and its fields - the
     * same shape {@link Inserted} already carries, read once here (via {@code FactCodec}, by
     * whichever command builds this outcome) so {@code TextRenderer} never has to read a fact's
     * fields itself. {@code TextRenderer} builds the printed literal from {@code typeName}/
     * {@code fields} with the same helper {@link Inserted}'s own echo already uses - this
     * record carries the pieces, not the finished text.
     */
    record FactRow(int handleId, String typeName, List<FieldValue> fields) {
        public FactRow {
            fields = List.copyOf(fields);
        }
    }

    /**
     * {@code /facts $N}: one fact's fields in full, each paired with its declared type - the
     * richer read {@code FactCodec.fieldDetailsOf} produces, carried through unchanged.
     */
    record FactInspected(int handleId, String typeName, List<FactField> fields) implements Outcome {
        public FactInspected {
            fields = List.copyOf(fields);
        }
    }

    /**
     * One field of a {@link FactInspected} fact: name, declared type and rendered value -
     * {@code FactCodec.fieldDetailsOf}'s own shape, carried through rather than reusing
     * {@link FieldValue} (which has no declared type) or {@link FieldSpec} (whose second
     * component is a type, not a value - the same reasoning {@link FieldValue}'s own Javadoc
     * already gives for not conflating the two).
     */
    record FactField(String name, String declaredType, String value) {}

    /**
     * {@code /fire}: {@code fireAllRules()} (no argument) or {@code fireAllRules(n)} ({@code
     * /fire <n>}) ran to completion without a consequence throwing. {@code total} is always the
     * real fired count, never re-derived from {@code byRule.size()} alone - a rule firing more
     * than once against different tuples must still be counted correctly. {@code byRule}'s
     * order is firing order - post-update activation order is unrelated to insertion order -
     * never re-sorted into insertion or definition order. {@code limitReached} is a boolean
     * disclosure only - the engine does not cheaply expose how many activations remain without
     * a second, speculative fire. {@code consequenceOutput} is whatever a fired consequence
     * wrote, captured rather than left to leak straight to the real terminal - empty, never
     * merely blank, when nothing was written.
     */
    record RulesFired(int total, List<RuleFiring> byRule, boolean limitReached, String consequenceOutput)
            implements Outcome {
        public RulesFired {
            byRule = List.copyOf(byRule);
        }
    }

    /** One rule's contribution to a {@link RulesFired} or {@link FireFailed} breakdown. */
    record RuleFiring(String ruleName, int count) {}

    /**
     * {@code /fire}: a consequence threw. {@code firedBeforeFailure}/{@code byRule} count only
     * activations that completed before the throw - mirrors {@code
     * AgendaInspector.FireResult.Threw} exactly. {@code cause} carries the underlying
     * exception; {@code TextRenderer} appends its stack trace when {@code /set
     * fire.stack-trace true} is in effect, the message alone otherwise. {@code
     * consequenceOutput} is whatever was written before the throw.
     */
    record FireFailed(int firedBeforeFailure, List<RuleFiring> byRule, String ruleName, String message,
            @Nullable Throwable cause, String consequenceOutput) implements Outcome {
        public FireFailed {
            byRule = List.copyOf(byRule);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /fire --agenda-group <g>}: {@code group} ran to completion without a consequence
     * throwing - otherwise identical to {@link RulesFired}, kept as its own record rather than
     * an added field so the common, ungrouped {@code /fire} never carries an empty or {@code
     * null} group name it has no use for.
     */
    record AgendaGroupFired(String group, int total, List<RuleFiring> byRule, boolean limitReached,
            String consequenceOutput) implements Outcome {
        public AgendaGroupFired {
            byRule = List.copyOf(byRule);
        }
    }

    /** {@code /fire --agenda-group <g>}: a consequence threw - {@link FireFailed}'s own shape, with the group named. */
    record AgendaGroupFireFailed(String group, int firedBeforeFailure, List<RuleFiring> byRule, String ruleName,
            String message, @Nullable Throwable cause, String consequenceOutput) implements Outcome {
        public AgendaGroupFireFailed {
            byRule = List.copyOf(byRule);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * Ctrl-C was pressed while {@code inner}'s own fire was in progress, and {@code
     * InteractiveDriver} halted the engine (the only layer that constructs this - {@code Shell}/
     * {@code AgendaInspector} know nothing of terminals or signals). {@code inner} is whichever
     * fire-shaped outcome the halted call actually produced ({@link RulesFired}, {@link
     * FireFailed}, {@link AgendaGroupFired} or {@link AgendaGroupFireFailed}) - {@code
     * KieSession.fireAllRules()} returns normally with the real partial count once halted from
     * another thread, never throwing, so there is no separate "halted" shape to invent; this
     * wraps whatever {@code inner} already is. {@code isFailure()} defers to it - an interrupted
     * fire is not itself a failure (the author asked for it), but a consequence that also threw
     * around the same moment still is.
     */
    record FireInterrupted(Outcome inner) implements Outcome {
        @Override public boolean isFailure() {
            return inner.isFailure();
        }
    }

    /**
     * {@code /agenda}: every pending activation, grouped by agenda group (the default group
     * renders as {@code "MAIN"}, {@code kie-api}'s own name for it - {@code AgendaGroup.MAIN}),
     * each group's own entries in firing order (salience descending, ties broken by creation
     * order - the same tie-break a single group's real firing already uses). Groups themselves
     * are listed {@code MAIN} first, then every other name encountered, alphabetically - this
     * class does not attempt to reflect focus-stack order, which {@code kie-api} does not
     * expose.
     */
    record AgendaListed(List<PendingActivationGroup> groups) implements Outcome {
        public AgendaListed {
            groups = List.copyOf(groups);
        }
    }

    /** One agenda group's own pending activations, in firing order, for {@link AgendaListed}. */
    record PendingActivationGroup(String group, List<PendingActivation> activations) {
        public PendingActivationGroup {
            activations = List.copyOf(activations);
        }
    }

    /** One pending activation: the rule it would fire, and the facts it matched, rendered. */
    record PendingActivation(String ruleName, List<String> matchedFacts) {
        public PendingActivation {
            matchedFacts = List.copyOf(matchedFacts);
        }
    }

    /**
     * {@code /query <patterns>}: an ad-hoc query's matches. {@code columns} is {@code
     * QueryRunner}'s own declaration-order scan of the pattern text - never {@code
     * QueryResults.getIdentifiers()}'s order, which tracks the identifier names rather than
     * their position in the text. {@code layout} selects which of {@code TextRenderer}'s three
     * renderings to use.
     */
    record QueryResult(List<String> columns, List<QueryRow> rows, Layout layout) implements Outcome {
        public QueryResult {
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
        }
    }

    /**
     * {@code TextRenderer}'s own three renderings of a {@link QueryResult}: {@code TABLE} is
     * the default, aligned table, with an overlong value truncated; {@code WRAP} is the same
     * table with truncation skipped, so the terminal's own line-wrapping shows a value in full;
     * {@code VERTICAL} is one {@code "column: value"} block per row. Selected by {@code
     * QueryCommand} from {@code /query}'s own leading {@code --wrap}/{@code --vertical} flag -
     * never decided inside {@code TextRenderer}, which stays a pure function of an {@code
     * Outcome} and its render {@code Options}.
     */
    enum Layout { TABLE, WRAP, VERTICAL }

    /** One row of a {@link QueryResult}: one cell per {@link QueryResult#columns} entry, in that order. */
    record QueryRow(List<FieldValue> cells) {
        public QueryRow {
            cells = List.copyOf(cells);
        }
    }

    /**
     * {@code /help} with no argument: every registered command, one {@link CommandSummary}
     * each, in {@code CommandRegistry}'s own registration order - grouping by {@link
     * CommandSummary#topic()} while preserving that order is {@code TextRenderer}'s job, not
     * this record's.
     */
    record CommandsListed(List<CommandSummary> commands) implements Outcome {
        public CommandsListed {
            commands = List.copyOf(commands);
        }
    }

    /**
     * One row of a {@link CommandsListed} listing - a command's name, topic, syntax and one-line
     * help, plus {@code US-43}'s own marking against the session {@code /help} was addressed at.
     * {@code availability} is {@link CommandAvailabilityMark#AVAILABLE} with an empty {@code
     * unavailableReason} for every command on an ordinary, single-engine local session -
     * {@code LocalEngine.supports} answers {@code true} unconditionally - which is what keeps a
     * one-session shell's {@code /help} byte-identical to {@code 1.1.0}'s own listing.
     */
    record CommandSummary(String topic, String name, String syntax, String help,
            CommandAvailabilityMark availability, Optional<String> unavailableReason) {}

    /**
     * {@code /help <command>}: one command's full syntax, its help text and one concrete
     * example invocation, read straight from {@code ShellCommand} - nothing here is computed,
     * only carried through - plus the same {@code US-43} marking {@link CommandSummary} carries.
     */
    record CommandDetailed(String name, String syntax, String help, String example,
            CommandAvailabilityMark availability, Optional<String> unavailableReason) implements Outcome {}

    /**
     * {@code US-43}'s three states for a command against the session {@code /help} was addressed
     * at - {@code REDUCED} is declared here, ahead of any command that can produce it yet
     * ({@code T-5}'s own job), so the vocabulary exists in one place from the start rather than
     * being added as a fourth case later.
     */
    enum CommandAvailabilityMark { AVAILABLE, REDUCED, UNAVAILABLE }

    /**
     * Any {@code /word} that resolved to no {@code CommandRegistry} entry. {@code suggestions}
     * is {@code CommandRegistry.suggest}'s own bounded, edit-distance result, carried through
     * rather than recomputed by {@code TextRenderer}. An error, not a confirmation: {@code
     * TextRenderer} must not suppress this by {@code --quiet}, the same treatment {@link
     * Rejected} already gets.
     */
    record UnknownCommand(String attempted, List<String> suggestions) implements Outcome {
        public UnknownCommand {
            suggestions = List.copyOf(suggestions);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /list}, {@code /list --all} or {@code /list <kind>}: every snippet the request
     * matched, one {@link SnippetSummary} each, in {@code SnippetStore.all()}'s own id order.
     * An empty {@code snippets} is what "nothing is defined" renders from - the emptiness is
     * carried here as data, the same discipline {@link FactsListed#rows} already follows.
     */
    record SnippetsListed(List<SnippetSummary> snippets) implements Outcome {
        public SnippetsListed {
            snippets = List.copyOf(snippets);
        }
    }

    /**
     * One row of a {@link SnippetsListed} listing: a snippet's id, kind, current status and
     * its own first line of source ("headline") - the compact identification the default
     * listing needs, not the full body {@link SnippetShown} alone carries. {@code status} is
     * carried even when every row is {@code ACTIVE} (plain {@code /list}) so {@code
     * TextRenderer} has one table shape for both that case and {@code --all}, not two to keep
     * in sync.
     */
    record SnippetSummary(int id, SnippetKind kind, SnippetStatus status, String headline) {}

    /**
     * {@code /list <id>}: one snippet's complete, verbatim, multi-line {@code source} -
     * untouched, ready to copy - whatever its current {@code status}. Never mutates anything;
     * {@code SnippetStore.byId} already returns a snippet regardless of status, an id being
     * permanent once assigned.
     */
    record SnippetShown(int id, SnippetKind kind, SnippetStatus status, String source) implements Outcome {}

    /**
     * {@code /rules}: every compiled rule (never a query - {@code RuleBaseInspector}'s own
     * {@code getKnowledgeType()} filter), joined with its {@code SnippetStore} id, followed by
     * declared types/queries/functions/globals/imports summarized by count. {@code
     * importCount} comes from {@code SnippetStore} alone - {@code kie-api}'s own {@code
     * KiePackage} has no concept of an import at all.
     */
    record RulesOverview(List<RuleSummary> rules, int typeCount, int queryCount,
            int functionCount, int globalCount, int importCount) implements Outcome {
        public RulesOverview {
            rules = List.copyOf(rules);
        }
    }

    /**
     * One row of a {@link RulesOverview} listing: a rule's snippet id (the join can in
     * principle miss, even though every real caller installs a rule into {@code RuleBase} and
     * {@code SnippetStore} together and it never should in practice - {@code null} says so
     * honestly), name, salience and agenda group. {@code agendaGroup} is {@code null} whenever
     * the rule declared none - never the engine's own default literal, so a rule is never
     * shown as though its author assigned a group they did not.
     */
    record RuleSummary(@Nullable Integer snippetId, String name, int salience, @Nullable String agendaGroup) {}

    /**
     * {@code /rules <name>}: one rule's full attributes - salience, agenda group (same {@code
     * null}-for-default treatment as {@link RuleSummary}), {@code no-loop}, {@code
     * lock-on-active}, dialect - and its verbatim source, the same {@code SnippetStore} join
     * {@code /list <id>} already reads.
     */
    record RuleDetailShown(@Nullable Integer snippetId, String name, int salience, @Nullable String agendaGroup,
            boolean noLoop, boolean lockOnActive, String dialect, String source) implements Outcome {}

    /**
     * {@code /types}: every declared type, its fields and its origin. An empty {@code types}
     * is what "no types" renders from - the emptiness carried as data, the same discipline
     * {@link FactsListed#rows}/{@link SnippetsListed#snippets} already follow.
     */
    record TypesListed(List<TypeSummary> types) implements Outcome {
        public TypesListed {
            types = List.copyOf(types);
        }
    }

    /**
     * One row of a {@link TypesListed} listing: a declared type's simple name, its fields
     * ({@link FieldSpec}, the same record {@link Defined}/{@link Replaced} already carry -
     * name paired with declared type, not a fourth near-identical pair record) and its
     * origin.
     */
    record TypeSummary(String name, List<FieldSpec> fields, TypeOrigin origin) {
        public TypeSummary {
            fields = List.copyOf(fields);
        }
    }

    /** Where a type came from. */
    enum TypeOrigin { DECLARED, IMPORTED }

    /**
     * A mutating command ({@code /drop}, and since {@code US-56}, {@code /delete}/{@code
     * /update}) asks whether to proceed - either because the command has its own reason to
     * (a type's live facts a {@code /drop} would retract), or because {@code ConfirmationGate}
     * says the standing {@code ask} policy requires it for this session. {@code affectedFacts}
     * holds the facts the mutation is about to affect, whichever command built it - it is not
     * "facts to retract", since {@code /update} fills it with what a replacement is about to
     * overwrite (renamed by the post-M19 review, Y8). <b>It is empty where a command genuinely
     * has none to show</b> ({@code US-57}): {@code /insert}'s value does not exist yet, and
     * {@code /fire}'s effect is whatever the engine's own rules do. In both cases the whole
     * question is in {@code action}, which is why that field, not this one, is what {@code
     * Shell.refuseIfNonInteractiveConfirmation} quotes. Carries no callback - the deferred action lives in {@code Shell}'s own
     * {@code pendingConfirmation} field, resolved by the next call to {@link Shell#execute},
     * never part of this record, so this stays ordinary, comparable data.
     *
     * <p>{@code US-56}'s {@code d-name}: implements {@link SessionAttributable} so {@code
     * SessionRouter} can name which session is asking, exactly as it already does for {@link
     * CommandUnavailable} - {@code Shell} still does not know its own name ({@code D-1}).
     * {@code session}/{@code sessionAlias} are empty until attributed, which is a no-op in a
     * one-session shell (the identical gate {@link CommandUnavailable} already uses).
     *
     * <p>{@code attached} is the command's own {@code !hasLocalContent()} at the moment it
     * asked - not something {@code SessionRouter} fills in later, because the session that
     * answers the question is the one that built this, and it already knows (post-M19 review,
     * Y8: {@code US-56}'s own example question names the attachment, which is the half that says
     * why the question is being asked at all). {@code false} for every local session, which is
     * what keeps a local rendering byte-identical to what {@code 1.1.0} produced.
     */
    record ConfirmationRequired(String action, List<FactRow> affectedFacts, boolean attached,
            Optional<SessionId> session, Optional<String> sessionAlias) implements SessionAttributable {
        public ConfirmationRequired {
            affectedFacts = List.copyOf(affectedFacts);
        }

        /** The un-attributed form every confirming command builds - {@code SessionRouter} attributes it later. */
        public ConfirmationRequired(String action, List<FactRow> affectedFacts, boolean attached) {
            this(action, affectedFacts, attached, Optional.empty(), Optional.empty());
        }

        /** The local form - {@code /drop}'s own, which can never reach an attached session ({@code D-27}). */
        public ConfirmationRequired(String action, List<FactRow> affectedFacts) {
            this(action, affectedFacts, false);
        }

        @Override public ConfirmationRequired withSession(SessionId session, Optional<String> alias) {
            return new ConfirmationRequired(action, affectedFacts, attached, Optional.of(session), alias);
        }
    }

    /**
     * {@code /drop}: a rule, query, or declared type was removed from the rule base - one
     * shape for all three cases. {@code retracted} is {@code List.of()} for a rule or query,
     * and for a type with no live facts; non-empty only when a type's own facts were retracted
     * first - the same "empty list, not a second outcome case" discipline {@link
     * TypeRedefined#retracted} already established.
     */
    record Dropped(int snippetId, SnippetKind kind, String name, List<FactRow> retracted) implements Outcome {
        public Dropped {
            retracted = List.copyOf(retracted);
        }
    }

    /**
     * {@code /drop} could not proceed: an unknown snippet ({@code reason = "no such snippet"}),
     * or a rule that still references the target ({@code reason} names it and its snippet id -
     * the engine's own rejection, translated, never an independently maintained dependency
     * graph). An error - never suppressed by {@code --quiet}.
     */
    record DropRefused(String target, String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /save}: {@code count} active definitions were written to {@code path}. A
     * confirmation of a mutation, suppressible by {@code --quiet} like {@link Inserted}/{@link
     * Dropped} - but its rendered text always states plainly that only definitions were saved,
     * never merely implied by what this record does not carry.
     */
    record Saved(String path, int count) implements Outcome {}

    /**
     * {@code /save} could not write {@code path} - an error, never suppressed by {@code
     * --quiet}. Constructed only after a temp-file-then-atomic-move write has already failed
     * or been abandoned, so {@code path} itself never ends up holding a partial file.
     */
    record SaveFailed(String path, String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /save}: {@code path} already exists and {@code --force} was not given. A
     * dedicated shape, not a reuse of {@link ConfirmationRequired} - that record's {@code
     * affectedFacts} is never empty by its own contract, and an overwrite has no facts to
     * list at all. Never suppressed by {@code --quiet} - a question, not a confirmation of a
     * mutation that already happened.
     */
    record OverwriteConfirmationRequired(String path) implements Outcome {}

    /**
     * {@code /drop}/{@code /save}: the command just asked its own pending question, but {@code
     * Shell.disableConfirmations()} was called - no human is present to answer, so the
     * question is refused outright rather than left to consume the caller's next line (a
     * script line meant as its own command would otherwise be silently reinterpreted as a
     * "yes"/"no" answer). {@code question} is read structurally off whichever of {@link
     * ConfirmationRequired}/{@link OverwriteConfirmationRequired} the command actually
     * constructed - this type replaces that outcome, it does not wrap it, so neither command
     * needs to know non-interactive mode exists.
     */
    /**
     * {@code US-56}'s {@code d-script}: {@code policyDriven} is {@code true} exactly when the
     * refused question came from {@link ConfirmationRequired} (a {@code /delete}/{@code /update}/
     * {@code /drop} mutation, governed by the {@code ask} policy) rather than {@link
     * OverwriteConfirmationRequired} (an {@code /save} overwrite, {@code --force}-only) - it is
     * what tells {@code TextRenderer} whether to name {@code --ask=none} as a second way out
     * alongside {@code --force}, since the policy has nothing to say about the latter.
     */
    record NonInteractiveConfirmationRefused(String question, boolean policyDriven) implements Outcome {
        /** The pre-{@code US-56} form every non-policy-driven confirmation (e.g. {@code /save}'s overwrite) still uses. */
        public NonInteractiveConfirmationRefused(String question) {
            this(question, false);
        }

        @Override public boolean isFailure() {
            return true;
        }
    }

    // ------------------------------------------------------------------------------- /open

    /**
     * {@code /open <path>} replayed every line of {@code path} through {@code Shell.execute},
     * as {@code ScriptRunner} does. {@code succeeded} and {@code failed} count DRL
     * <em>definitions</em> only - a {@code declare}, {@code rule}, {@code query}, {@code
     * function}, {@code global} or {@code import} that reached the compiler - never a {@code
     * /command} line the file also replayed: no {@code Outcome} this shell returns marks a
     * command's own result as pass/fail in general, so a command line's own outcome runs and
     * is reported exactly as it would be if typed, uncounted here. {@code failures} is empty
     * exactly when {@code failed} is zero. {@link #isFailure()} reads {@code failed} rather
     * than a fixed value: a load where everything succeeded is not a failure; one with
     * anything failing is.
     */
    record FileLoaded(String path, int succeeded, int failed, List<FileLoadFailure> failures)
            implements Outcome {
        public FileLoaded {
            failures = List.copyOf(failures);
        }
        @Override public boolean isFailure() {
            return failed() > 0;
        }
    }

    /**
     * One DRL definition inside a file loaded by {@code /open} that failed to compile. {@code
     * fileLine} is where the definition <em>began</em> in the file - not a coordinate merged
     * with {@code diagnostics}' own, which stays located in the definition's own text exactly
     * as {@link Diagnostic} always is: inventing one combined number would misreport whichever
     * half it did not come from. {@code diagnostics} is empty only for a definition that was
     * still incomplete when the file ended - a synthetic diagnostic with no source line, since
     * nothing was ever submitted to the engine to diagnose.
     */
    record FileLoadFailure(int fileLine, List<Diagnostic> diagnostics) {
        public FileLoadFailure {
            diagnostics = List.copyOf(diagnostics);
        }
    }

    /** {@code /open <path>}: {@code path} does not exist or could not be read. An error, never suppressed, and nothing was replayed - the session is unchanged. */
    record FileLoadRefused(String path, String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ------------------------------------------------------------------------------- /edit

    /**
     * {@code /edit [id]}: the editor exited having produced more than one complete unit - a
     * rare shape, but a real one an editor session is not prevented from producing, and
     * nothing here silently keeps only the last of them. Exactly one unit uses the unit's own
     * {@code Outcome} directly instead of wrapping it here - indistinguishable from having
     * typed it at the prompt.
     */
    record EditSubmitted(List<Outcome> results) implements Outcome {
        public EditSubmitted {
            results = List.copyOf(results);
        }
        @Override public boolean isFailure() {
            return results.stream().anyMatch(Outcome::isFailure);
        }
    }

    /**
     * {@code /edit [id]}: the editor launched and exited non-zero - {@code vim}'s {@code :cq},
     * or a crash - so the edit is abandoned and nothing was submitted. Neither a failure nor an
     * {@link EditorUnavailable}: {@code /edit} was invoked, the editor ran, and the author said
     * no, so {@link #isFailure()} stays false and a script reaching this is never halted by it.
     *
     * <p>Its own record rather than a {@link NoOp} carrying the status in its text, for the
     * reason {@link dev.kierat.drlshell.EditResult} has four shapes: an abandoned
     * edit and an unchanged file are different answers, and {@code TextRenderer}'s exhaustive
     * switch is what forces each to be rendered deliberately. {@code exitStatus} is what
     * distinguishes the two at the prompt, which is {@code P-7}'s whole point.
     */
    record EditAbandoned(int exitStatus) implements Outcome {}

    /**
     * {@code /edit}: no candidate editor command - neither {@code $EDITOR} nor the built-in
     * fallback - could be launched. Whatever was pending (a partial snippet, a recorded
     * snippet's own text) is untouched; nothing was ever handed to {@code Shell.execute}.
     */
    record EditorUnavailable(String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ------------------------------------------------------------------------------- /eval

    /**
     * {@code /eval <expression>}: the expression's value, evaluated once through {@code
     * QueryRunner.evaluate}'s transient-query mechanism - not MVEL, which cannot reach a DRL
     * function at all. {@code rendered} is the same notation every other value in this shell
     * uses, via {@code FactCodec.renderAny}. The session is never touched: no fact inserted,
     * no rule fired, nothing recorded. {@code rendered} is the literal text {@code "null"} for
     * both a genuinely {@code null}-returning expression and a {@code void}-returning one -
     * the one distinction {@code /eval} cannot recover.
     */
    record Evaluated(String expression, String rendered) implements Outcome {}

    /**
     * {@code /eval <expression>}: the expression compiled but threw at runtime - a function it
     * called failed, say. No location: this is not a compile diagnostic (see {@link Rejected}
     * for that case, used when the expression itself does not compile), so there is no line,
     * column or snippet to point at - only the message the failure actually carried. An
     * error, never suppressed by {@code --quiet}. The session is never touched either way.
     */
    record EvalFailed(String expression, String message) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * Any {@code /word} typed with no command prefix, and any DRL-shaped-but-unrecognized
     * input, that is neither a {@code /command} nor a construct {@link
     * dev.kierat.drlshell.InputClassifier} recognizes - the DRL-input equivalent
     * of {@link UnknownCommand}: the two differ in exactly the respect that matters (one names
     * a {@code /command} typo, the other names input that is not a command at all), so this is
     * not a reuse of it. An error, never suppressed by {@code --quiet} - {@link
     * UnknownCommand}'s own reasoning for that applies here verbatim.
     */
    record NotADefinition(String input) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ---------------------------------------------------------------------------- imports

    /**
     * An import installed. {@code name} is the simple name it introduces into scope, {@code
     * fullyQualifiedName} what that name now means.
     */
    record Imported(int snippetId, String name, String fullyQualifiedName, boolean staticImport)
            implements Outcome {}

    /**
     * The same type imported again: a fresh snippet supersedes the earlier one and nothing
     * about what the name means changes. Worth its own variant rather than {@link Replaced},
     * because the reassurance - <em>nothing moved</em> - is the whole content of the message,
     * and {@code Replaced}'s wording would imply the opposite.
     */
    record Reimported(int snippetId, int previousSnippetId, String name, String fullyQualifiedName)
            implements Outcome {}

    /**
     * A refused attempt to bind an already-bound simple name to a different type.
     *
     * <p>Not a {@link Rejected}: nothing was compiled, so there is no diagnostic, no line and no
     * source text to quote. What the author needs is the two fully-qualified names and the
     * snippet that holds the binding - which is why this carries those and nothing else.
     *
     * <p>This is the one place the shell pre-empts the compiler rather than deferring to it.
     * Justified narrowly: the engine accepts the second import silently and blames a
     * <em>rule</em> the author writes later, and a simple name can be bound by an import only
     * once per session - the binding outlives the resource, so replacing or dropping the
     * import does not release it.
     */
    record ImportRebindingRefused(String name, String boundFullyQualifiedName, int boundSnippetId,
            String attemptedFullyQualifiedName) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    // -------------------------------------------------------------------------------- globals

    /**
     * A {@code global} declared for the first time. Not {@link Defined} with {@code
     * SnippetKind.GLOBAL}: a global carries its declared type and its own invalidation count,
     * neither of which {@code Defined}'s shared shape (snippet id, kind, name, fields) has room
     * for, and every other kind reusing that shape needs neither.
     *
     * <p>{@code rulesInvalidated}/{@code queriesInvalidated} are how many active rule/query
     * resources this declaration rewrote under the new preamble - zero for the first global in
     * an empty session, but never assumed zero: even a session's <em>first</em> global must
     * rewrite every pre-existing rule and query, since each needs its own preamble copy. This
     * rewrite has a real re-fire cost the author must be told about, not left to discover on
     * the next {@code /fire}.
     */
    record GlobalDeclared(int snippetId, String name, String declaredType,
            int rulesInvalidated, int queriesInvalidated) implements Outcome {}

    /**
     * A {@code global} redeclared under a name already active - {@code declaredType} may or
     * may not differ from the superseded snippet's own; either is an ordinary redefinition (in
     * contrast with an import's sticky binding, a global is not sticky). By the time this is
     * ever constructed, {@code RuleBase.probeMultiReplacement} has already proven the whole
     * invalidation batch compiles together, so a redefinition that would break a dependent
     * never reaches this far - it is refused as {@link Rejected} instead, with nothing changed.
     */
    record GlobalRedeclared(int snippetId, int previousSnippetId, String name, String declaredType,
            int rulesInvalidated, int queriesInvalidated) implements Outcome {}

    /**
     * {@code /global <name> = <expr>}: the expression evaluated once through {@code
     * FactCodec.evaluateExpression} and set via {@code KieSession.setGlobal}. {@code
     * renderedValue} is the same notation every other value in this shell uses, via {@code
     * FactCodec.renderAny} - confirmed with the value's declared type.
     */
    record GlobalAssigned(String name, String renderedValue) implements Outcome {}

    /**
     * {@code /globals}' whole answer: every <em>declared</em> global ({@code
     * KiePackage.getGlobalVariables()}, present from the moment it is declared, before any
     * assignment) joined with whichever are currently <em>assigned</em> ({@code
     * session.getGlobals()}) - two different APIs, never one. An unassigned global's row
     * renders its value as the same literal {@code "null"} an ordinary unset field already
     * does, not a blank or a special marker.
     */
    record GlobalsListed(List<GlobalRow> rows) implements Outcome {
        public GlobalsListed {
            rows = List.copyOf(rows);
        }
    }

    /** One row of {@link GlobalsListed}: a declared global's name, type, and current rendered value. */
    record GlobalRow(String name, String declaredType, String renderedValue) {}

    // ---------------------------------------------------------------------------------- /set

    /** One row of {@link SettingsListed}: a shell setting's name, current value and default. */
    record SettingRow(String name, String value, String defaultValue) {}

    /**
     * {@code /set}'s whole answer with no argument: every shell setting {@code Settings}' own
     * name→value map holds, with its current value and its fixed default - {@link
     * GlobalsListed}'s own shape, not a confirmation of a mutation, so never suppressed by
     * {@code --quiet}.
     */
    record SettingsListed(List<SettingRow> rows) implements Outcome {
        public SettingsListed {
            rows = List.copyOf(rows);
        }
    }

    /**
     * {@code /set <name> <value>}: a setting changed, effective on the very next line read -
     * {@code Settings} is owned by {@code Shell} and mutated in place, never captured, so there
     * is nothing else for "immediately" to mean. {@code value} is the canonical stored form,
     * not the raw argument text - {@link GlobalAssigned#renderedValue}'s own choice over a raw
     * expression.
     */
    record SettingChanged(String name, String value) implements Outcome {}

    /**
     * {@code /set <name> <value>} against a name {@code Settings} does not hold - {@link
     * UnknownCommand}'s own shape, "setting" for "command": the error lists every setting that
     * does exist, exhaustive rather than a Levenshtein-suggested subset, so this carries every
     * known name rather than {@code CommandRegistry.suggest}'s narrower list. An error, never
     * suppressed by {@code --quiet}.
     */
    record UnknownSetting(String attempted, List<String> knownNames) implements Outcome {
        public UnknownSetting {
            knownNames = List.copyOf(knownNames);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ------------------------------------------------------------------------ the session classpath

    /**
     * {@code /classpath}'s whole answer: every entry the session classpath holds, as resolved
     * absolute paths, in resolution order. Empty for a session nobody has extended - rendered
     * as a plain statement to that effect, never as an empty listing.
     */
    record ClasspathListed(List<String> entries) implements Outcome {
        public ClasspathListed {
            entries = List.copyOf(entries);
        }
    }

    /**
     * A classpath entry accepted. Carries the pieces of the confirmation message - the
     * resolved absolute path, and what the rebuild that proved the entry harmless actually
     * found - never the finished sentence.
     *
     * <p>{@code ruleCount}/{@code queryCount}/{@code factCount} are read <em>after</em> the
     * append, from the live session, so they report what the author now has rather than what
     * the candidate build hoped for. An append never changes any of the three; reporting them
     * is how the author sees that for themselves.
     */
    record ClasspathExtended(String resolvedPath, int ruleCount, int queryCount, long factCount)
            implements Outcome {}

    /**
     * Several classpath entries accepted as one batch, which is how {@code --classpath} adds
     * more than one. One outcome rather than one per entry, so the author reads one report of
     * what the whole classpath became. The counts are read after the appends, exactly as
     * {@link ClasspathExtended}'s are.
     */
    record ClasspathBatchExtended(List<String> resolvedPaths, int ruleCount, int queryCount, long factCount)
            implements Outcome {
        public ClasspathBatchExtended {
            resolvedPaths = List.copyOf(resolvedPaths);
        }
    }

    /**
     * A batch of classpath entries refused, and nothing appended - the batch is all or nothing.
     * Either {@code refusals} is non-empty, one per entry that could not be used and each
     * with its own reason, or it is empty and {@code broken} names the definitions the whole
     * candidate classpath would stop compiling. Not bisected: which entry of a batch is the
     * guilty one is not something a probe over the whole candidate can say.
     */
    record ClasspathBatchRejected(List<EntryRefusal> refusals, List<BrokenSnippet> broken)
            implements Outcome {
        public ClasspathBatchRejected {
            refusals = List.copyOf(refusals);
            broken = List.copyOf(broken);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    /** One entry of a rejected batch and why it could not be used. */
    record EntryRefusal(String path, String reason) {}

    /**
     * {@code /classpath remove <path> [--force]}: the entry is gone and the rule base was
     * rebuilt on the narrower classpath (US-52). Carries what the rebuild cost, because a
     * removal is a generation replacement rather than a subtraction: {@code retracted} is every
     * fact working memory held (a fresh rule base regenerates every declared type's class,
     * {@code C-14}, so a carried-over fact would match nothing and say nothing about it,
     * {@code C-3}), and {@code globalsWhoseValueWasLost} names every global that still stands as
     * a declaration but whose assigned value did not survive - {@code /global} sets those
     * through {@code KieSession.setGlobal}, which is session state and not a definition.
     * {@code rules} and {@code queries} are what came through unchanged, so the report says what
     * survived as well as what did not.
     *
     * <p>Its own cost on its own outcome, the shape {@link SessionReset} already uses for
     * {@code /reset}'s dropped entries - never a wrapper, which is for stating an extra fact
     * about <em>another</em> command's outcome.
     */
    record ClasspathRemoved(String resolvedPath, List<FactRow> retracted,
            List<String> globalsWhoseValueWasLost, int rules, int queries) implements Outcome {
        public ClasspathRemoved {
            retracted = List.copyOf(retracted);
            globalsWhoseValueWasLost = List.copyOf(globalsWhoseValueWasLost);
        }
    }

    /**
     * {@code /classpath remove <path>}: the removal did not happen, and nothing was touched.
     * Two causes, both of which leave the session exactly as it was: the entry is not on the
     * classpath at all, or a definition needs it - proved by rebuilding every current resource
     * against the narrower classpath in a candidate rule base ({@code RuleBase.probeWith}),
     * which creates no container and promotes nothing. {@code broken} names each dependent
     * definition and its snippet id, exactly as {@link ClasspathRejected} does for the opposite
     * operation.
     *
     * <p>A sibling of {@link ClasspathRejected} rather than a reuse of it: that record's
     * rendering says "Cannot add" and points at {@code /reset} as the way to take an entry
     * anyway, and neither is true here ({@code P-11}).
     */
    record ClasspathRemovalRefused(String path, String reason, List<BrokenSnippet> broken)
            implements Outcome {
        public ClasspathRemovalRefused {
            broken = List.copyOf(broken);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * A classpath entry refused - one shape for both refusals, because the outcome is
     * identical: nothing changed. {@code reason} carries the plain cause (the path does not
     * exist, it is already on the classpath, it would break what already built); {@code
     * broken} is empty except for the last of those.
     *
     * <p>An error, never a confirmation. An appended classpath entry can invalidate what
     * already built, and cannot be taken back, so refusing up front is the only way to keep the
     * session working, and the author needs to be told what to do instead.
     */
    record ClasspathRejected(String path, String reason, List<BrokenSnippet> broken)
            implements Outcome {
        public ClasspathRejected {
            broken = List.copyOf(broken);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    // ------------------------------------------------------------------------------- /reset

    /**
     * {@code /reset} with no argument: every snippet discarded, the {@code KieBase} rebuilt
     * empty, working memory emptied and fact-handle ids restarted at {@code $1} - the session
     * classpath itself is preserved, not a fourth thing this command wipes. {@code dropped} is
     * empty for the ordinary case, where "Session reset." is the whole of what there is to say;
     * it names every classpath entry the replay could not carry forward because it had vanished
     * from disk or become unreadable since it was added (US-50) - a warning on an otherwise
     * successful reset, never a reason to refuse one.
     *
     * <p>{@code /reset --facts} needs no dedicated record: it means exactly what {@link
     * AllRetracted} already means - every live fact retracted, count only - so {@code
     * ResetCommand} reuses it rather than a second record for the same claim. It never touches
     * the classpath, so it never produces a {@code SessionReset} at all.
     */
    record SessionReset(List<DroppedClasspathEntry> dropped) implements Outcome {
        public SessionReset {
            dropped = List.copyOf(dropped);
        }
    }

    /**
     * One classpath entry {@code /reset}'s replay could not carry forward - it existed when it
     * was added, but no longer exists or is no longer readable now. {@code path} is the
     * resolved absolute path {@link ClasspathListed} would have shown for it.
     */
    record DroppedClasspathEntry(String path, String reason) {}

    /**
     * One snippet a candidate classpath would stop compiling, with every reason the engine
     * gave for it - a single resource routinely draws more than one message, and dropping all
     * but the first would hide the one that actually explains the clash.
     *
     * <p>{@code snippetId} is {@code @Nullable} for the same reason {@link RuleSummary}'s is: a
     * build failure's path may be one this shell never wrote, and manufacturing an id for it
     * would be inventing information. Deliberately <em>not</em> a {@link Diagnostic}: a
     * diagnostic is located in text the user has just typed, and these failures are about
     * snippets typed long ago, whose preamble line counts this command does not hold - a line
     * number here would be a guess.
     */
    record BrokenSnippet(@Nullable Integer snippetId, String name, List<String> reasons) {
        public BrokenSnippet {
            reasons = List.copyOf(reasons);
        }
    }

    record FieldSpec(String name, String type) {}

    // ------------------------------------------------------------------------- command history

    /**
     * {@code /history}'s whole answer: every recorded entry, oldest first. {@code headline} is
     * the entry's own *first line* only - a multi-line entry's complete text is exactly what a
     * {@code /!}/{@code --rerun} replay submits, not something this listing needs to show
     * twice. Empty for a session with nothing recorded yet - rendered as a plain statement to
     * that effect, the same register {@code ClasspathListed}'s own empty case already uses,
     * never an empty table.
     */
    record HistoryListed(List<HistoryRow> entries) implements Outcome {
        public HistoryListed {
            entries = List.copyOf(entries);
        }
    }

    /** One recorded entry: its 1-based sequence number and its own first line. */
    record HistoryRow(int sequenceNumber, String headline) {}

    /**
     * One field of an inserted fact, name paired with its rendered value - deliberately its
     * own record rather than reusing {@link FieldSpec}, whose second component is a *type*
     * (a declaration's field list), not a *value*; conflating the two would make one of the
     * two record's own field name a lie at every call site that reads it.
     */
    record FieldValue(String name, String value) {}

    /**
     * Located in the user's own input, never the engine's generated coordinates - produced
     * from {@code RuleBase.BuildFailure} by {@code DiagnosticMapper}, which subtracts the
     * preamble's line count and inverts the resource path back to {@code snippetId} through
     * {@code ResourceNamer}. {@code column} comes from one of two places and the record does not
     * distinguish them, deliberately (US-53): the engine's own position where there is one -
     * only {@code RuleBase}'s manufactured extends-clause diagnostic, since {@code
     * Message.getColumn()} is measured {@code 0} for every ordinary compile error - and
     * otherwise a position <em>located</em> by finding the message's own quoted identifier in
     * the author's line. The second is an inference, but it is only ever made where exactly one
     * candidate occurs exactly once in a masked view of that line, so at the point of rendering
     * the two claims are equally good. It is empty wherever no such position exists, and
     * wherever {@code line} could not be located in the snippet's own text - {@code sourceLine}
     * is empty in that same case, rather than inventing either.
     *
     * <p>{@code snippetId} is {@code null} for a diagnostic {@code Shell} manufactures before
     * any resource ever reaches the engine - a {@code declare} block with no type name to key a
     * snippet on, say - as opposed to one translated from an engine {@code Message}, which
     * always names the resource it was building.
     */
    record Diagnostic(@Nullable SnippetId snippetId, String message, int line, @Nullable Integer column, String sourceLine) {}

    // -------------------------------------------------------------------------- session lifecycle

    /**
     * {@code /session} with no argument, or {@code /session list}: every live session, oldest
     * first, and which one is current - {@code SessionRouter}'s own answer, never {@code Shell}'s,
     * since {@code Shell} is never handed the registry ({@code Q-19}'s {@code D-1}). The same
     * register {@link SettingsListed}/{@link ClasspathListed} already use for "list everything",
     * never suppressed by {@code --quiet}.
     */
    record SessionsListed(List<SessionRow> sessions) implements Outcome {
        public SessionsListed {
            sessions = List.copyOf(sessions);
        }
    }

    /** One live session, as {@code /session}'s own listing shows it. */
    record SessionRow(SessionId id, Optional<String> alias, boolean current) {}

    /** {@code /session <id|alias>}: the current target moved to {@code id}. */
    record SessionSwitched(SessionId id, Optional<String> alias) implements Outcome {}

    /**
     * {@code /session new [--alias a]}: a new, empty local session now exists - {@code US-55}'s
     * own "Start a second local session" scenario. The current target is unchanged; creating a
     * session never switches to it (matches the {@code /connect} transcript in {@code
     * docs/epic-g-q19-many-live-sessions.adoc} - comparison is the reason to attach at all).
     */
    record SessionCreated(SessionId id, Optional<String> alias) implements Outcome {}

    /**
     * {@code /session close <id|alias>}: the named session's rule base and working memory were
     * released ({@code C-21}). {@code newCurrent}/{@code newCurrentAlias} are present only when
     * the closed session was the one being addressed - {@code US-55}'s own "Closing a session"
     * scenario obliges the shell to say which one is current now.
     */
    record SessionClosed(SessionId id, Optional<String> alias, Optional<SessionId> newCurrent,
            Optional<String> newCurrentAlias) implements Outcome {}

    /** {@code /session rename <id|alias> <new-alias>}: the session's alias changed. */
    record SessionRenamed(SessionId id, String alias) implements Outcome {}

    /**
     * {@code <id|alias>} named nowhere a session may be addressed - a {@code /session} argument
     * today, and (from {@code T-4}) a {@code --session} address on any command. {@code live} is
     * every currently live session, rendered id-and-alias, exhaustive - the same register {@link
     * UnknownSetting} already uses rather than a Levenshtein-suggested subset. An error, never
     * suppressed by {@code --quiet}.
     */
    record UnknownSession(String attempted, List<String> live) implements Outcome {
        public UnknownSession {
            live = List.copyOf(live);
        }
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * An alias given to {@code /session new}/{@code /session rename} fails {@code D-4}'s own
     * grammar - {@code reason} is {@code SessionRegistry.validateAlias}'s own message, naming
     * exactly what is wrong with it ({@code US-55}'s own "An ambiguous alias is refused" scenario).
     * An error, never suppressed by {@code --quiet}.
     */
    record SessionAliasRefused(String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /session close} on the only live session: a shell always has one ({@code US-55}'s
     * own "The last session cannot be closed" scenario). An error, never suppressed by
     * {@code --quiet}.
     */
    record LastSessionCannotBeClosed() implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code --session} named a command whose {@code ShellCommand.Scope} is {@code SHELL} -
     * {@code /history}, {@code /!}, {@code /set} ({@code Q-19}'s {@code D-3}) - refused, naming
     * the command, rather than silently ignoring the address ({@code US-55}'s own "A command
     * that belongs to the shell refuses an address" scenario). The command did not run. An
     * error, never suppressed by {@code --quiet}.
     */
    record CommandNotSessionScoped(String commandName) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * {@code /connect} (T-7, M18), {@code US-42}'s first through fourth scenarios: a new,
     * attached session is live - {@code SessionRouter}'s own answer, never {@code Shell}'s
     * ({@code D-attached}). Reports the connector's own name, the address it was given, and the
     * {@link Connector.Mode} it attached in - {@code US-42}'s own "reports what it attached to
     * and in which mode." The current target is unchanged (attaching adds a session, {@code
     * Q-19}'s amended answer); {@code alias} is present exactly when {@code --alias} was given.
     */
    record Attached(SessionId id, Optional<String> alias, String connectorName, String address,
            Connector.Mode mode) implements Outcome {}

    /**
     * {@code /connect} refused - by the connector itself ({@code Connector.AttachResult.Refused},
     * e.g. a service with more than one user already, {@code US-42}'s fifth scenario, or a mode
     * it does not offer, {@code US-42}'s seventh), naming which connector refused and why.
     * No connection was left open. An error, never suppressed by {@code --quiet}.
     */
    record ConnectRefused(String connectorName, String reason) implements Outcome {
        @Override public boolean isFailure() {
            return true;
        }
    }

    /**
     * An outcome {@code Shell.execute} produces with no notion of which session it came from
     * ({@code Shell} is never handed the registry, {@code Q-19}'s {@code D-1}) but that
     * {@code US-43}'s fifth scenario obliges to name it once more than one session is live.
     * {@code SessionRouter} - the one place that knows both the registry and which session an
     * addressed line reached - fills this in after the fact, on whichever outcome came back,
     * without switching over every {@code Outcome} case to find the ones that qualify: an
     * {@code instanceof} check against this marker is the declaration, the same way {@link
     * ShellCommand#scope()} is a command's own declaration rather than a router-side list.
     */
    sealed interface SessionAttributable extends Outcome {
        /** A copy of this outcome naming the session it came from - {@code SessionRouter}'s own call. */
        SessionAttributable withSession(SessionId session, Optional<String> alias);
    }

    /**
     * {@code M18}'s {@code d-requires} gate: {@code commandName} was refused above dispatch
     * because the addressed session's engine cannot do what it declared it needs ({@code
     * CommandAvailability}) - nothing ran, working memory and the rule base are exactly as they
     * were ({@code P-6}). {@code reason} says why in the caller's own words; {@code
     * availableInstead} names every other command this same session can still run, so {@code
     * US-43}'s "names what is available instead" is answered from data, never a fixed list.
     * {@code session}/{@code sessionAlias} are empty until {@code SessionRouter} attributes them
     * ({@link SessionAttributable}) - a one-session shell's wording is exactly {@code 1.1.0}'s
     * silence on the subject, since the fifth scenario only obliges naming a session once more
     * than one exists. Not rendered as an internal error ({@code US-43}: "unsupported is a
     * first-class answer") - never suppressed by {@code --quiet} all the same, since the command
     * the author typed did not run and they must be told so.
     */
    record CommandUnavailable(String commandName, String reason, List<String> availableInstead,
            Optional<SessionId> session, Optional<String> sessionAlias) implements SessionAttributable {
        public CommandUnavailable {
            availableInstead = List.copyOf(availableInstead);
        }

        /** The un-attributed form {@code Shell.execute} builds - {@code SessionRouter} attributes it later. */
        public CommandUnavailable(String commandName, String reason, List<String> availableInstead) {
            this(commandName, reason, availableInstead, Optional.empty(), Optional.empty());
        }

        @Override public boolean isFailure() {
            return true;
        }

        @Override public CommandUnavailable withSession(SessionId session, Optional<String> alias) {
            return new CommandUnavailable(commandName, reason, availableInstead, Optional.of(session), alias);
        }
    }

    /**
     * {@code M24 T-6}/{@code T-7} (US-61/US-62): the boundary was reached and every action ran -
     * {@code operation} is the author's own spelling, phase included ({@code BoundaryFlag.describe}'s
     * {@code "--after=fire"}/{@code "--before=fire"} - {@code T-8} unblocked the latter), {@code
     * results} one inner {@code Outcome} per action, in the order run. {@code
     * releasedByBudget} is {@code true} when the hold budget expired before every action had run
     * ({@code d-budget}) - {@code results} then holds fewer entries than the block armed, and the
     * caller is expected to say so in its own rendering rather than this record inventing wording
     * for "how many were left."
     */
    record WatchCompleted(String operation, List<Outcome> results, boolean releasedByBudget) implements Outcome {
        public WatchCompleted {
            results = List.copyOf(results);
        }
    }

    /**
     * {@code M24 T-6}/{@code T-7}: the wait elapsed with {@code operation} never observed -
     * nothing is armed on the target afterward, and nothing ran.
     */
    record WatchNotTriggered(String operation) implements Outcome {
    }
}
