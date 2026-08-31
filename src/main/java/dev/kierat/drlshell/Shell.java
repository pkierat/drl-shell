package dev.kierat.drlshell;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.definitions.DiagnosticMapper;
import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.definitions.ResourceNamer;
import dev.kierat.drlshell.definitions.QuerySignature;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * The single entry point of the shell's core (solution-design.adoc D-7 — "the test seam").
 * Feed it one line, or one whole snippet, at a time; it returns the resulting {@link Outcome}
 * once a complete definition or command has been submitted, and {@link Optional#empty()}
 * while a multi-line snippet is still being buffered by {@link SnippetBuffer}.
 *
 * <p>Composes the earlier tasks in one direction only: classify ({@link InputClassifier}),
 * buffer while incomplete, then on completion resolve a resource path
 * ({@link ResourceNamer}), assemble its content ({@link PreambleBuilder}), submit it under
 * {@link RuleBase}'s two-phase commit, record success in {@link SnippetStore}, and map any
 * failure through {@link DiagnosticMapper}. Every branch returns an {@link Outcome}; none
 * throws for user input (task T8's own done-when) — a construct this shell does not yet
 * support becomes {@link Outcome.NoOp}, never an exception.
 *
 * <p>Every {@link SnippetKind} reaches {@link RuleBase} now — {@code GLOBAL} was the last, as
 * of US-11, and {@link #submit}'s own {@code switch} is exhaustive over the enum (`P-12`): a
 * seventh kind cannot compile without a case here.
 */
public final class Shell implements AutoCloseable {

    // [ \t]+, not \s+: the name must follow "declare" on the same line. A newline right after
    // "declare" (a nameless block, e.g. "declare\nend") must not let the terminating "end" —
    // or a field line's leading identifier — be mistaken for the type name (found via
    // ShellTest, where \s+ matched "end" itself as the "name").
    private static final Pattern DECLARE_NAME = Pattern.compile("\\bdeclare[ \\t]+([A-Za-z_][\\w.]*)");

    // Quoted form only (US-08 task T1). Same-line requirement as DECLARE_NAME, for the same
    // reason: a rule name is always written on the "rule" keyword's own line in every US-08
    // example.
    private static final Pattern RULE_NAME = Pattern.compile("\\brule[ \\t]+\"([^\"]*)\"");
    private static final Pattern LEADING_RULE_KEYWORD = Pattern.compile("^[ \\t]*\\brule\\b");

    // US-06. Captures the optional `static` and the dotted name, with the trailing ';'
    // optional — DRL does not require it (measured), and InputClassifier no longer does
    // either. A trailing line comment is tolerated because the classifier already masks it.
    private static final Pattern IMPORT_STATEMENT =
            Pattern.compile("^\\s*import\\s+(static\\s+)?([\\w.$]+(?:\\.\\*)?)\\s*;?\\s*$");
    private static final String ANONYMOUS_RULE_PREFIX = "$anon$";

    // US-30. A file's own package declaration (what /save itself always writes first,
    // US-29) is read and skipped, never installed — every resource this shell builds
    // carries the fixed internal package `shell` (D-1), which is not a user-facing setting
    // for a loaded file's own package to be reconciled against. Same anchored-line shape as
    // IMPORT_STATEMENT, trailing ';' optional for the same reason.
    private static final Pattern PACKAGE_STATEMENT = Pattern.compile("^\\s*package\\s+[\\w.]+\\s*;?\\s*$");

    // US-11. Single-line like IMPORT_STATEMENT, trailing ';' optional for the same reason
    // (InputClassifier's own GLOBAL completion rule, mirroring IMPORT's). The type's character
    // class is FUNCTION_HEADER's own ([\w.\[\]<>]+) — a global's declared type is written the
    // same way a function's return type is (dotted name, optional generic argument, optional
    // array brackets). Group 1 is the type, group 2 the name.
    private static final Pattern GLOBAL_STATEMENT =
            Pattern.compile("^\\s*global\\s+([\\w.\\[\\]<>]+)\\s+([A-Za-z_]\\w*)\\s*;?\\s*$");

    // US-09. Same-line requirement as DECLARE_NAME/RULE_NAME, for the same reason: a
    // function's name always follows "function" on that construct's own opening line, in
    // every measured example. Group 1 is the name; group 2 is the raw, unparsed parameter
    // list text between the matching parens.
    private static final Pattern FUNCTION_HEADER =
            Pattern.compile("\\bfunction\\s+[\\w.\\[\\]<>]+\\s+([A-Za-z_]\\w*)\\s*\\(([^)]*)\\)");

    private final SnippetStore snippetStore = new SnippetStore();
    // US-31: every complete input unit, never touched by replaceRuleBase()/resetSession() —
    // "the shell's own memory of what was typed" survives a /reset exactly as command history
    // survives in any REPL, the same reasoning Settings (D-18) already established for a
    // different kind of state that isn't rule-base state.
    private final HistoryStore historyStore = new HistoryStore();
    // Not final, and that is the whole of D-22 (P-13's "unless mutation is essential"): every
    // other collaborator in this class can be built once, but the rule base must be
    // replaceable or /reset cannot exist. Read through ruleBase(), never captured — see
    // newRuleBase and replaceRuleBase.
    private RuleBase ruleBase = newRuleBase();
    private final SnippetBuffer buffer = new SnippetBuffer();
    // A pending confirmation is a second SnippetBuffer-shaped pause (US-27, D-21), not a
    // blocking read: Shell.execute stays a pure function of one line either way. Holds the
    // deferred action a confirming command (DropCommand) supplied at the point it asked —
    // the one place in this project a "command" is data rather than executable code, a
    // deliberate, narrow departure from D-7 named there.
    private Optional<Supplier<Outcome>> pendingConfirmation = Optional.empty();
    // US-35: false until ScriptDriver calls disableConfirmations() — interactive behaviour
    // (a confirmation resolves on the next typed line, exactly as D-21 always specified) is
    // therefore unchanged unless a caller explicitly opts out of it.
    private boolean confirmationsDisabled = false;
    private final FactCodec factCodec = new FactCodec(name -> ruleBase().factType(name),
            () -> ruleBase().declaredTypeClassLoader());
    private final FactHandleRegistry factHandleRegistry = new FactHandleRegistry();
    // D-18: never touched by replaceRuleBase()/resetSession() — that omission, not a guard
    // inside either method, is the whole of "a setting survives /reset, a global does not"
    // (US-11a).
    private final Settings settings = new Settings();
    private final CommandRegistry commandRegistry;
    // US-33: promoted from a constructor-local variable so ruleBaseInspector() (ShellCompleter's
    // own seam, D-7 — a JLine-aware class outside this one) reads the identical instance the
    // constructor already wires into ClasspathCommand/RulesCommand/TypesCommand, rather than a
    // second one built fresh against the same Supplier<Optional<KiePackage>>.
    private final RuleBaseInspector ruleBaseInspector;
    // US-33: "facts have changed since the last /fire" (US-21's own deferred "pending work is
    // visible" fragment) — a shell-level flag, deliberately not an engine query. A prior spike
    // (reaching into kie-internal's InternalAgenda) works technically but was rejected: this
    // project already declined that exact trade once, in this exact file, for this exact
    // question (see primeAgendaIfSafe's own Javadoc and solution-design.adoc's US-21 section) —
    // re-deciding it differently here would mean two contradictory answers to "is kie-internal
    // worth it for an approximate pending signal" a few hundred lines apart. Updated centrally
    // in execute(), never per command (see updatePendingFlag).
    private boolean factsChangedSincePriorFire = false;
    // US-13: empty until DrlShell.runInteractive calls enableInteractiveEditing, after it
    // has a real Terminal to hand off to — a script, a startup option, or a Shell never handed
    // one stays empty for its whole lifetime. EditCommand tells this apart from a real,
    // interactive launch attempt that failed (EditResult.Unavailable, from a wired
    // TerminalEditorInvoker): "no session to edit in at all" is US-35's own "Interactive-only
    // commands degrade cleanly" — a skipped warning, never a script-halting error — while "a
    // launch was attempted and nothing could be started" is US-13's own "No editor available"
    // scenario, reported as an error naming what to configure. Read fresh by EditCommand on
    // every call (this::editorInvoker), the same "supplier, never a captured value" discipline
    // D-22 established for RuleBase.
    private Optional<EditorInvoker> editorInvoker = Optional.empty();

    public Shell() {
        // /help (US-05 task T5) is registered first, so /help's own topic grouping (Session
        // Lifecycle, then Defining the Rule Base, then Working Memory, then Querying) falls
        // out of CommandRegistry's registration order with no second, separately-maintained
        // ordering table. /eval (US-09) is this registry's fifth real entry, /edit (US-13)
        // its sixth, /insert (US-16 task T7) its seventh, /facts (US-20 task T5) its eighth,
        // /fire (US-21 task T5) its ninth, /agenda (US-22) its tenth — registered right after
        // /fire, the command it reads the identical live pending-activation state for — /global
        // and /globals (US-11) its eleventh and twelfth — Working Memory's own block, extended
        // once a global's *value* became session state to inspect, the same category /facts
        // already belongs to even though the bare `global` keyword's own Epic is B, like a
        // function's or a query's — /query (US-24 task T5) its thirteenth, /delete (US-18 task
        // T5) its fourteenth, /update (US-17 task T5) its fifteenth, /list (US-26 task T5) its
        // sixteenth, /rules and /types (US-28 task T6) its seventeenth and eighteenth, /drop
        // (US-27 task T5) its nineteenth, /save (US-29 task T5) its twentieth, /open (US-30
        // task T5) its twenty-first, /history and /! (US-31) its twenty-second and
        // twenty-third — every other /command is reported as unknown (US-05) until its own
        // story lands.
        //
        // /classpath, /reset and /set are registered second, third and fourth, right after
        // /help and ahead of /eval: registration order *is* /help's topic order, and the three
        // of them are the whole of Session Lifecycle, so registering any of them anywhere else
        // would split that topic's own block in /help's output. /set (US-11a) joins here last
        // of the three because its own third scenario needs a global — /reset's own eleventh
        // registrant — to exist to destroy; the ordering is this milestone's build order, not
        // a /help requirement.
        //
        // /eval registers next, ahead of /insert: it is Epic B's own command ("Defining the
        // Rule Base"), which precedes Epic C ("Working Memory") in docs/user-stories.adoc's
        // own index — the same registration-order-is-topic-order mechanism, applied to a
        // third topic. /edit (US-13) registers right after /eval, for the identical reason:
        // it is Epic B's own story too (US-09 through US-15's own block in the story index),
        // and registering it anywhere in Working Memory's own block would split Epic B's
        // /help section in two.
        //
        // /list, /rules, /types, /drop and /save are registered
        // last, after /query: the first of the five opens its own /help section (Epic E,
        // "Introspection and Persistence") only once Querying's already exists, keeping
        // /help's topic order Session Lifecycle, Defining the Rule Base, Working Memory,
        // Querying, Introspection and Persistence — the same registration-order-is-topic-order
        // mechanism US-05 task T5 built, unchanged.
        //
        // HelpCommand is handed a Supplier<CommandRegistry>, not commandRegistry itself: it
        // is one of the commands this very registry is built from, so the registry does not
        // exist yet at this point. `this::commandRegistry` is resolved lazily, exactly as
        // `this::primeAgendaIfSafe` below already is — never called before the constructor
        // that assigns commandRegistry has returned.
        //
        // D-22: nothing below receives a RuleBase or a KieSession — every one takes a supplier,
        // so that replacing the holder replaces what all of them address. Note that a *bound*
        // method reference (ruleBase::kiePackage) would be no better than a value: it fixes the
        // receiver here, at construction. Hence the lambdas, which read the field when they run.
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
        this.commandRegistry = new CommandRegistry(List.of(
                new HelpCommand(this::commandRegistry),
                new ClasspathCommand(this::ruleBase, ruleBaseInspector, snippetStore),
                new ResetCommand(this::resetSession, this::resetFacts),
                new SetCommand(this::listSettings, this::changeSetting),
                new EvalCommand(this::ruleBase, factCodec),
                new EditCommand(snippetStore, this::pendingSnippetText, this::editorInvoker,
                        this::execute, this::isPending),
                new InsertCommand(factCodec, factHandleRegistry, this::session),
                new FactsCommand(factHandleRegistry, factCodec, this::session,
                        name -> ruleBase().factType(name), this::ruleBase, this::primeAgendaIfSafe,
                        this::rulePreamble),
                new FireCommand(this::session, ruleBaseInspector),
                new AgendaCommand(this::ruleBase, ruleBaseInspector, factCodec),
                new GlobalCommand(this::session, factCodec),
                new GlobalsCommand(this::ruleBase, factCodec),
                new QueryCommand(this::ruleBase, this::primeAgendaIfSafe, this::rulePreamble, factCodec, snippetStore),
                new DeleteCommand(factHandleRegistry, factCodec, this::session,
                        this::ruleBase, this::primeAgendaIfSafe, this::rulePreamble),
                new UpdateCommand(factHandleRegistry, factCodec, this::session,
                        this::ruleBase, this::primeAgendaIfSafe, this::rulePreamble),
                new ListCommand(snippetStore),
                new RulesCommand(ruleBaseInspector, snippetStore),
                new TypesCommand(ruleBaseInspector, snippetStore, factCodec,
                        () -> ruleBase().classLoader()),
                new DropCommand(snippetStore, this::ruleBase, this::factsOfType, this::retractByIds,
                        this::requestConfirmation),
                new SaveCommand(snippetStore, this::requestConfirmation, this::packageName),
                new OpenCommand(this::execute, this::isPending),
                new HistoryCommand(this::historyEntries, this::execute),
                new BangCommand(this::historyEntries, this::execute)));
    }

    /** Test seam (US-16 task T2): inject a registry pre-populated with test doubles. */
    Shell(CommandRegistry commandRegistry) {
        this.commandRegistry = commandRegistry;
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
    }

    /**
     * Test seam (milestone review F7): the registry {@code new Shell()} actually builds, for a
     * test that inspects the real commands rather than an injected stub — closing the gap
     * where {@code CommandRegistryTest}'s own metadata check ran only against test doubles,
     * never against {@code InsertCommand}/{@code FactsCommand}/{@code FireCommand}/
     * {@code QueryCommand} themselves.
     */
    CommandRegistry commandRegistry() {
        return commandRegistry;
    }

    /**
     * US-33: the same read `RuleBaseInspector`/`FactCodec`/`SnippetStore` already give every
     * `ShellCommand`, exposed for `ShellCompleter` — a JLine-aware, driver-layer class living
     * outside `Shell` on purpose (`D-7`: nothing below `Shell.execute` may know a terminal
     * exists, and a `Completer`-typed method here would violate that as surely as a
     * `Terminal`-typed one would). Mirrors {@link #commandRegistry()}'s existing shape exactly.
     */
    RuleBaseInspector ruleBaseInspector() {
        return ruleBaseInspector;
    }

    FactCodec factCodec() {
        return factCodec;
    }

    SnippetStore snippetStore() {
        return snippetStore;
    }

    /**
     * The classloader an *imported* type resolves through (D-11) — never the declared-type
     * one `FactCodec`'s own constructor captured, exactly the mistake `/types` made first
     * (US-06's own recorded correction). The identical value `TypesCommand` already receives
     * as a bound supplier, exposed here for `ShellCompleter`'s own field-name completion.
     */
    ClassLoader sessionClassLoader() {
        return ruleBase().classLoader();
    }

    /** US-33: "is anything possibly pending" — see {@link #factsChangedSincePriorFire}'s own field Javadoc. */
    boolean hasPendingWork() {
        return factsChangedSincePriorFire;
    }

    /** US-13: the pending snippet's own raw text, for {@code EditCommand} — empty if nothing is buffered. */
    Optional<String> pendingSnippetText() {
        return buffer.isPending() ? Optional.of(buffer.contents()) : Optional.empty();
    }

    private Optional<EditorInvoker> editorInvoker() {
        return editorInvoker;
    }

    /**
     * US-13: {@code DrlShell.runInteractive}'s own call, once, after it has a real
     * {@code Terminal} to build a {@code TerminalEditorInvoker} from — the same "primed once,
     * from outside {@code /set}'s own plumbing" shape {@link #primeTableMaxWidth} already
     * established for a different piece of terminal-derived state (US-11a). Never called by
     * {@code ScriptDriver} or by startup-option composition, so {@code /edit} keeps degrading
     * cleanly (P-9) in both.
     */
    void enableInteractiveEditing(EditorInvoker invoker) {
        this.editorInvoker = Optional.of(invoker);
    }

    public Optional<Outcome> execute(String line) {
        Optional<Outcome> result = pendingConfirmation.isPresent()
                ? continueConfirmation(line)
                : (buffer.isPending() ? continueBuffering(line) : classifyFresh(line));
        result.ifPresent(this::updatePendingFlag);
        return result;
    }

    /**
     * US-33: the single choke point every {@link #execute} caller passes through — interactive,
     * script, `/open`, `/!` replay — the same "one recording point" discipline `US-31`'s own
     * history recording already established, reused here for a second cross-cutting concern
     * rather than re-derived per call site. A conservative, presence-only signal (`P-8`'s own
     * "boolean disclosure, not a count" precedent, `US-21`'s deferred `NOTE`): a working-memory
     * mutation sets it, a fully-consumed fire clears it, and a rule/query definition alone
     * leaves it unchanged — extending it to cover "a new rule now matches a pre-existing fact"
     * would fire on every rule definition regardless of whether any live fact could ever match
     * it, worse noise than the gap it would close, the same trade-off {@link
     * #primeAgendaIfSafe()}'s own residual gap already accepts.
     */
    private void updatePendingFlag(Outcome outcome) {
        switch (outcome) {
            case Outcome.Inserted ignored -> factsChangedSincePriorFire = true;
            case Outcome.InsertedMany ignored -> factsChangedSincePriorFire = true;
            case Outcome.FactReplaced ignored -> factsChangedSincePriorFire = true;
            case Outcome.FactReplacedMany ignored -> factsChangedSincePriorFire = true;
            case Outcome.Retracted ignored -> factsChangedSincePriorFire = true;
            case Outcome.RetractedMany ignored -> factsChangedSincePriorFire = true;
            case Outcome.AllRetracted ignored -> factsChangedSincePriorFire = false;
            case Outcome.SessionReset ignored -> factsChangedSincePriorFire = false;
            case Outcome.RulesFired(var ignored1, var ignored2, boolean limitReached, var ignored3) ->
                    factsChangedSincePriorFire = limitReached;
            case Outcome.FireFailed ignored -> factsChangedSincePriorFire = true;
            default -> { /* every other Outcome leaves the flag unchanged, see method Javadoc */ }
        }
    }

    /**
     * US-35: called once, by {@code ScriptDriver}, before the first line of a non-interactive
     * run — never by {@code OpenCommand} (`docs/tasks/M6/us-30.adoc`'s own "out of scope"
     * entry: `/open`'s behaviour is unchanged by this story). Once set, a command that would
     * otherwise pause on {@code D-21}'s own pending-confirmation mechanism is refused outright
     * instead — see {@link #handleCommand}, the one place this flag is read.
     */
    void disableConfirmations() {
        confirmationsDisabled = true;
    }

    /**
     * Registers the action a confirming command (US-27's {@code DropCommand}) will run once
     * the pending question is answered "yes" — {@code D-21}'s own callback, resolved by the
     * very next call to {@link #execute}, never blocking this one.
     */
    void requestConfirmation(Supplier<Outcome> onConfirmed) {
        pendingConfirmation = Optional.of(onConfirmed);
    }

    public FactType factType(String name) {
        return ruleBase.factType(name).orElse(null);
    }

    /**
     * The live rule base — the one holder D-22 makes replaceable. Every collaborator that needs
     * a rule base reaches it through this method, never through the field: a reference captured
     * at construction would go on addressing whichever rule base happened to be live that
     * moment, which is the entire defect D-22 exists to remove.
     */
    private RuleBase ruleBase() {
        return ruleBase;
    }

    /**
     * The only place a {@code RuleBase} is constructed, so there is exactly one place its
     * per-instance configuration lives. US-06 gave a rule base one such piece — the active
     * import list C-7's {@code extends} pre-check resolves a supertype through — and a
     * replacement that forgot it would start rejecting {@code declare X extends Y} for an
     * imported {@code Y} only after a reset, which is precisely the class of bug that is found
     * months later.
     */
    private RuleBase newRuleBase() {
        RuleBase created = new RuleBase();
        created.importsInForce(this::activeImportedTypeNames);
        return created;
    }

    /**
     * The live {@code KieSession}, exposed for the same reason {@link #factType} is: until
     * {@code /insert} and {@code /fire} (US-16, US-21) exist as commands, a test needs a way
     * to insert a fact and fire the engine directly to observe a rule's effect (US-08 task
     * T9), the same seam T7's engine-level contract tests already use.
     */
    public KieSession session() {
        return ruleBase.session();
    }

    /**
     * Whether a multi-line snippet is being buffered, or a confirmation is pending (US-27) —
     * lets a driver switch its prompt. The two states can never coexist: a pending
     * confirmation is checked first by {@link #execute}, and a pending snippet already
     * refuses every {@code /}-command, so a confirming command is never even reached while
     * one is buffering.
     */
    public boolean isPending() {
        return buffer.isPending() || pendingConfirmation.isPresent();
    }

    /**
     * US-31: every complete input unit recorded so far, for {@code HistoryCommand}/
     * {@code BangCommand} (via {@code this::historyEntries}, the same bound-reference pattern
     * every other command reaching a {@code Shell} capability already uses) and for {@code
     * InteractiveDriver}'s own mirroring into JLine's history (task T5) — exposed rather than
     * {@link HistoryStore} itself, so neither caller can reach past the read-only view.
     */
    List<HistoryStore.Entry> historyEntries() {
        return historyStore.entries();
    }

    /**
     * The swap {@code /reset} performs (US-03), promoted from the test seam D-22 built it as so
     * the session-supplier indirection could be exercised before anything called it for real.
     * D-22 is explicit that the only check worth anything here is "every command driven
     * <em>after</em> a swap", never a reading of the constructor — a supplier dereferenced once
     * at construction is indistinguishable from a value until the day it matters.
     *
     * <p>Replays the discarded rule base's classpath entries onto the fresh one's classloader
     * <em>before</em> closing anything — US-03's own "the session classpath is preserved"
     * (D-11's escape hatch stays an escape hatch for the build queue, not for the classpath
     * itself). Building the replacement first, only closing the old rule base once the new one
     * exists, means a replay failure (a classpath entry removed from disk since it was added —
     * no story covers this, and nothing else in this project guards against it either) leaves
     * the live session as the one still working, rather than the shell holding a disposed rule
     * base while finding out.
     *
     * <p>Closes the old rule base rather than dropping it, and that is load-bearing rather than
     * tidy: a merely-dropped session goes on accepting inserts and reporting counts, silently,
     * on a session nothing reads any more (C-21). A disposed one answers every call with
     * {@code IllegalStateException}, so a command left holding a value fails at once instead of
     * diverging quietly.
     *
     * <p><b>The state this deliberately does not repair.</b> {@link FactHandleRegistry} and
     * {@link SnippetStore} still describe the session that was discarded after this method
     * alone returns — a {@code $1} from before the swap reads as {@code null} and <em>throws a
     * raw {@code NullPointerException} out of {@code drools-core}</em> if deleted (C-21,
     * measured). {@link #resetSession()}, this method's one production caller, is what repairs
     * both; a test that calls this method directly, as {@code ShellTest}'s own indirection suite
     * does, must re-establish whatever it intends to address afterwards.
     */
    void replaceRuleBase() {
        List<String> classpath = ruleBase.classLoader().entries();
        RuleBase fresh = newRuleBase();
        for (String entry : classpath) {
            fresh.classLoader().append(Path.of(entry));
        }
        ruleBase.close();
        ruleBase = fresh;
    }

    /**
     * {@code /reset} with no argument (US-03): {@link #replaceRuleBase()}'s classpath-preserving
     * swap, plus clearing exactly the two stores that swap deliberately leaves untouched (C-21)
     * — {@link SnippetStore#reset()} is the story's own "all snippets are discarded", {@link
     * FactHandleRegistry#reset()} its own "fact handle ids restart at $1". Package-private only
     * because nothing outside {@code Shell} needs it directly; {@code ResetCommand} reaches it
     * through {@code this::resetSession}, a bound reference to {@code Shell} itself rather than
     * to {@code ruleBase} — safe under D-22's own rule, since {@code Shell} is never the thing a
     * swap replaces.
     */
    private Outcome resetSession() {
        replaceRuleBase();
        snippetStore.reset();
        factHandleRegistry.reset();
        return new Outcome.SessionReset();
    }

    /**
     * {@code /reset --facts} (US-03): retracts every live fact and restarts fact-handle ids at
     * $1, leaving the rule base and every definition untouched. Cheaper and safer than a full
     * reset — nothing is rebuilt, so none of C-14's "a genuine redefinition regenerates every
     * declared type's class" applies here; this deletes facts, it never resubmits a resource.
     *
     * <p>{@code getFactHandles()} is copied into a plain list before any {@code delete} runs —
     * deleting while iterating the session's own live collection is not the measured-safe
     * order (US-03's own task plan).
     */
    private Outcome resetFacts() {
        List<FactHandle> handles = List.copyOf(ruleBase.session().getFactHandles());
        for (FactHandle handle : handles) {
            ruleBase.session().delete(handle);
        }
        factHandleRegistry.reset();
        return new Outcome.AllRetracted(handles.size());
    }

    /**
     * The startup seam {@code DrlShell.call()} uses once, after reading the real terminal's
     * width — never reached through {@code /set}'s own {@code Outcome} plumbing, since nothing
     * was typed (US-11a).
     */
    void primeTableMaxWidth(int width) {
        settings.primeTableMaxWidth(width);
    }

    /**
     * The live table width — read fresh on every render (D-22's own "read through, never
     * capture" discipline, applied to a value rather than an object), so a {@code /set
     * table.max-width} typed mid-session reaches the very next line {@link InteractiveDriver}
     * renders.
     */
    int tableMaxWidth() {
        return settings.tableMaxWidth();
    }

    /**
     * US-29: the package {@code /save} writes, read fresh on every call (the same "read
     * through, never capture" discipline {@link #tableMaxWidth} already establishes) so a
     * {@code /set package} typed mid-session reaches the very next {@code /save}.
     */
    String packageName() {
        return settings.packageName();
    }

    /**
     * US-21: whether `/fire`'s own failure report includes the thrown exception's stack
     * trace, read fresh on every render for the identical reason {@link #tableMaxWidth} is.
     */
    boolean stackTraceOnRequest() {
        return settings.stackTraceOnRequest();
    }

    /** {@code /set} with no argument (US-11a): every shell setting, current value and default. */
    private Outcome listSettings() {
        List<Outcome.SettingRow> rows = new ArrayList<>();
        for (String name : settings.names()) {
            rows.add(new Outcome.SettingRow(name, settings.valueOf(name), settings.defaultOf(name)));
        }
        return new Outcome.SettingsListed(rows);
    }

    /**
     * {@code /set <name> <value>} (US-11a): refused, naming every known setting, when {@code
     * name} is not one {@link Settings} holds; refused as a plain {@link Outcome.NoOp} — the
     * same shape {@code ResetCommand}/{@code ClasspathCommand} already use for a malformed
     * argument no story specifies the wording of — when the value does not parse.
     */
    private Outcome changeSetting(String name, String value) {
        if (!settings.has(name)) {
            return new Outcome.UnknownSetting(name, settings.names());
        }
        Optional<String> error = settings.set(name, value);
        if (error.isPresent()) {
            return new Outcome.NoOp(error.get());
        }
        return new Outcome.SettingChanged(name, settings.valueOf(name));
    }

    @Override
    public void close() {
        ruleBase.close();
    }

    // --------------------------------------------------------------------------- classification

    private Optional<Outcome> classifyFresh(String line) {
        if (isIgnorable(line)) {
            return Optional.empty();
        }
        return switch (InputClassifier.classify(line)) {
            case InputClassifier.Classification.Command ignored -> {
                // /cancel is never recorded, pending or not (continueBuffering's own "/cancel"
                // branch is the pending half of the identical rule) — nothing was ever built,
                // so there is nothing here worth replaying (US-31 task T3).
                if (!line.strip().equals("/cancel")) {
                    historyStore.record(line);
                }
                yield Optional.of(handleCommand(line));
            }
            case InputClassifier.Classification.Complete(var kind) -> {
                historyStore.record(line);
                yield Optional.of(submit(kind, line));
            }
            case InputClassifier.Classification.Incomplete(var kind) -> {
                buffer.start(kind, line);
                yield Optional.empty();
            }
            // US-09: replaces the earlier "not a command or a recognized definition" NoOp,
            // which was suppressible by --quiet and silent on what to do instead. Honest only
            // because /eval now exists (P-11).
            case InputClassifier.Classification.Unknown ignored -> {
                historyStore.record(line);
                yield Optional.of(new Outcome.NotADefinition(line.strip()));
            }
        };
    }

    /**
     * US-30: a blank line, a line comment ({@code //} or {@code #}), a block comment opener
     * ({@code /*}), or a {@code package} declaration — none of them a command or a DRL
     * construct, so none of them worth reporting {@link Outcome.NotADefinition} for. Stated
     * once, here, at the one point every fresh line passes through regardless of caller
     * (`docs/user-stories.adoc`'s own US-30 amendment): {@code /open} (US-30), a later
     * script/pipe path (US-35) and the interactive prompt all reach this the same way, so a
     * {@code // note to self} typed at {@code drl> } is now silently accepted exactly as
     * it would be inside a loaded file — one rule, not three.
     *
     * <p>Checked only for a <em>fresh</em> line, never while {@link #buffer} is pending — a
     * comment or a blank line inside a multi-line snippet is part of the definition's own
     * text and must reach the buffer unchanged; see {@link #continueBuffering}'s own narrowed
     * guard for the mid-snippet half of this same story.
     */
    private static boolean isIgnorable(String line) {
        String stripped = line.strip();
        return stripped.isEmpty()
                || stripped.startsWith("//")
                || stripped.startsWith("#")
                || stripped.startsWith("/*")
                || PACKAGE_STATEMENT.matcher(stripped).matches();
    }

    private Optional<Outcome> continueBuffering(String line) {
        String stripped = line.strip();
        if (stripped.equals("/cancel")) {
            buffer.clear();
            return Optional.of(new Outcome.NoOp("Cancelled pending snippet."));
        }
        // US-13: bare "/edit" mid-snippet is not a genuine command attempt to refuse below —
        // it is the story's own "Edit a pending snippet" scenario, and EditCommand itself
        // reads the still-pending buffer (pendingSnippetText()) and decides whether to clear
        // it, exactly as /cancel's own branch just above does directly. "/edit <id>" is not
        // carved out here: editing a *different*, already-recorded snippet while a new one is
        // still being typed is not a scenario this story describes, so it falls through to the
        // ordinary refusal below like any other mid-snippet command attempt.
        if (stripped.equals("/edit")) {
            // Recorded here for the same reason classifyFresh's own Command branch records
            // every command but /cancel: this is a genuine unit of input, unlike /cancel's own
            // pure discard, which has nothing worth replaying.
            historyStore.record(line);
            return Optional.of(handleCommand(line));
        }
        // US-30 (milestone plan's own reproduced defect, callout 7): a "//" line comment or
        // a "/*"-opened block comment is legitimate DRL the author typed as part of the
        // pending definition, not an attempted command — both start with '/' but neither is
        // one. Refusing them here, as an earlier version of this guard did, silently deleted
        // the comment from the stored snippet: the definition went on to compile
        // successfully, just without the line the author typed. A genuine command mid-
        // snippet (US-12's own "commands are refused mid-snippet") never starts with "//" or
        // "/*", so this narrowing changes nothing about that scenario.
        if (stripped.startsWith("/") && !stripped.startsWith("//") && !stripped.startsWith("/*")) {
            return Optional.of(new Outcome.NoOp("Cannot process '" + stripped
                    + "' while a snippet is pending. Finish it, or use /cancel to discard it."));
        }

        buffer.append(line);
        return switch (InputClassifier.classify(buffer.contents())) {
            case InputClassifier.Classification.Incomplete ignored -> Optional.empty();
            case InputClassifier.Classification.Complete(var kind) -> {
                String contents = buffer.contents();
                buffer.clear();
                historyStore.record(contents);
                yield Optional.of(submit(kind, contents));
            }
            // Command and Unknown cannot occur here: the buffer already starts with the
            // recognized leading keyword that put it in Incomplete state, and appending
            // never removes that head. Handled rather than assumed, per T8's own "execute
            // never throws" — a change to InputClassifier's rules would degrade, not crash.
            case InputClassifier.Classification.Command ignored -> {
                String contents = buffer.contents();
                buffer.clear();
                historyStore.record(contents);
                yield Optional.of(new Outcome.NoOp("could not complete the pending snippet"));
            }
            case InputClassifier.Classification.Unknown ignored -> {
                String contents = buffer.contents();
                buffer.clear();
                historyStore.record(contents);
                yield Optional.of(new Outcome.NoOp("could not complete the pending snippet"));
            }
        };
    }

    /**
     * US-27, D-21: the same pause {@link #continueBuffering} already gives a multi-line
     * snippet, for a pending confirmation instead. {@code "yes"}/{@code "y"} runs the
     * deferred action and returns whatever {@link Outcome} it produces; {@code "no"}/
     * {@code "n"}/{@code /cancel} abandons it; anything else is refused with
     * {@link #continueBuffering}'s own "finish it, or use /cancel" wording, adapted.
     */
    private Optional<Outcome> continueConfirmation(String line) {
        String stripped = line.strip();
        if (stripped.equals("/cancel") || stripped.equalsIgnoreCase("no") || stripped.equalsIgnoreCase("n")) {
            pendingConfirmation = Optional.empty();
            return Optional.of(new Outcome.NoOp("Cancelled."));
        }
        if (stripped.equalsIgnoreCase("yes") || stripped.equalsIgnoreCase("y")) {
            Supplier<Outcome> action = pendingConfirmation.orElseThrow();
            pendingConfirmation = Optional.empty();
            return Optional.of(action.get());
        }
        return Optional.of(new Outcome.NoOp("Cannot process '" + stripped
                + "' while a confirmation is pending. Type 'yes' to proceed, 'no' or /cancel to abandon it."));
    }

    private Outcome handleCommand(String line) {
        String stripped = line.strip();
        if (stripped.equals("/cancel")) {
            return new Outcome.NoOp("Nothing to cancel.");
        }

        Optional<String> name = commandName(stripped);
        // A bare "/" — nothing followed the slash, so there is no attempted command name
        // to look up or suggest against (US-05's own unknown-command handling, below,
        // needs a name).
        return name.map(s -> commandRegistry.find(s)
                .map(command -> refuseIfNonInteractiveConfirmation(command.execute(argumentsOf(stripped))))
                // US-05: replaces the earlier "is not implemented in this version" fallback,
                // which falsely claimed every unrecognized token named a real, merely-unbuilt
                // command (milestone plan's own reproduced defect, callout 3).
                .orElseGet(() -> new Outcome.UnknownCommand(s, commandRegistry.suggest(s)))).orElseGet(() -> new Outcome.NoOp("no command given after '/'"));
    }

    /**
     * US-35: if the command just run asked {@code D-21}'s own pending question — {@code
     * pendingConfirmation} is now present — and {@link #confirmationsDisabled} says nobody is
     * there to answer it, clear it immediately and substitute a refusal for whatever the
     * command itself returned, rather than leaving the question pending for the next line to
     * (mis)answer. Reads {@code outcome} structurally, not by asking the command; neither
     * {@code DropCommand} nor {@code SaveCommand} knows this mode exists.
     */
    private Outcome refuseIfNonInteractiveConfirmation(Outcome outcome) {
        if (!confirmationsDisabled || pendingConfirmation.isEmpty()) {
            return outcome;
        }
        pendingConfirmation = Optional.empty();
        String question = switch (outcome) {
            case Outcome.ConfirmationRequired confirmationRequired -> confirmationRequired.action();
            case Outcome.OverwriteConfirmationRequired overwrite -> "overwrite " + overwrite.path();
            default -> "this action";
        };
        return new Outcome.NonInteractiveConfirmationRefused(question);
    }

    /** The token right after the leading {@code /}, up to the first space — {@code CommandRegistry}'s key. */
    private static Optional<String> commandName(String stripped) {
        if (stripped.length() < 2) {
            return Optional.empty();
        }
        String withoutSlash = stripped.substring(1);
        int spaceIndex = withoutSlash.indexOf(' ');
        return Optional.of(spaceIndex == -1 ? withoutSlash : withoutSlash.substring(0, spaceIndex));
    }

    /** Everything after the command name, unparsed (T2: no argument-parsing framework here). */
    private static String argumentsOf(String stripped) {
        int spaceIndex = stripped.indexOf(' ');
        return spaceIndex == -1 ? "" : stripped.substring(spaceIndex + 1).strip();
    }

    // ------------------------------------------------------------------------------- submission

    private Outcome submit(SnippetKind kind, String verbatimSource) {
        return switch (kind) {
            case IMPORT -> submitImport(verbatimSource);
            case DECLARE -> submitDeclaration(verbatimSource);
            case RULE -> submitRule(verbatimSource);
            case FUNCTION -> submitFunction(verbatimSource);
            case QUERY -> submitQuery(verbatimSource);
            // US-11: every SnippetKind now has a case — no default branch left to fall
            // through to, and none is written (P-12): a seventh kind cannot compile without
            // its own case here.
            case GLOBAL -> submitGlobal(verbatimSource);
        };
    }

    /**
     * US-06. An import is the cheapest snippet this shell installs: one line, its own resource,
     * and nothing to invalidate — {@code C-1}'s correction, measured, is that an import declared
     * in any resource is visible to every resource, so no rule, query or function is rebuilt
     * when one arrives.
     *
     * <p><b>The one pre-check this project makes against the compiler's own judgement.</b>
     * {@code C-20}: a simple name, once bound by an import, is bound for the life of the
     * session — the binding outlives the resource, so replacing or dropping the import does not
     * release it. The engine accepts a second, conflicting import <em>silently</em> and then
     * rejects whatever rule first uses the name, blaming a resource the author has just written
     * for a mistake made earlier. Refusing here turns a deferred, misattributed failure into an
     * immediate, accurate one. {@code D-6}'s "the shell does not second-guess the compiler"
     * still holds everywhere the compiler reports accurately — including the unresolvable-import
     * case just below, which is left entirely to the engine.
     *
     * <p>The check reads every import ever installed, not only the active ones
     * ({@link SnippetStore#everByKind}), because a dropped import still holds its binding.
     * Static imports are exempt: measured, two static imports of the same member name do not
     * collide, so there is no binding to protect.
     */
    private Outcome submitImport(String verbatimSource) {
        Matcher matcher = IMPORT_STATEMENT.matcher(verbatimSource.strip());
        if (!matcher.matches()) {
            return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    null, "cannot read a type name from this import",
                    1, null, verbatimSource.strip())));
        }
        boolean staticImport = matcher.group(1) != null;
        String fullyQualifiedName = matcher.group(2);
        String simpleName = simpleNameOf(fullyQualifiedName);

        if (!staticImport) {
            Optional<Outcome> refusal = refuseRebinding(simpleName, fullyQualifiedName);
            if (refusal.isPresent()) {
                return refusal.get();
            }
        }

        PreambleBuilder.Preamble preamble = declarePreamble();
        String content = preamble.text() + verbatimSource;

        // Keyed on the full name, not the simple one — see SnippetStore.installImport. For a
        // non-static import the two coincide (C-20 refused any other case above); for a static
        // one they must not, or Math.max and Integer.max would evict each other.
        Optional<Snippet> previousActive = snippetStore.activeImportOf(fullyQualifiedName);
        String path = ResourceNamer.path(snippetStore.previewNextId());

        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success ignored -> {
                SnippetStore.InstallResult install = snippetStore.installImport(
                        simpleName, fullyQualifiedName, staticImport, verbatimSource, path);
                yield previousActive
                        .map(previous -> (Outcome) new Outcome.Reimported(
                                install.installed().id().value(), previous.id().value(),
                                simpleName, fullyQualifiedName))
                        .orElseGet(() -> new Outcome.Imported(install.installed().id().value(),
                                simpleName, fullyQualifiedName, staticImport));
            }
            case RuleBase.BuildResult.Rejected(var failures) ->
                    rejected(failures, preamble.lineCount(), verbatimSource);
        };
    }

    /**
     * {@code C-20}: refuses if {@code simpleName} was ever bound to a different type in this
     * session. Empty — proceed — when the name is unbound, or when it is bound to this very
     * type, which is an ordinary, idempotent re-import (measured clean).
     */
    private Optional<Outcome> refuseRebinding(String simpleName, String fullyQualifiedName) {
        return snippetStore.everByKind(SnippetKind.IMPORT).stream()
                .filter(Snippet.Import.class::isInstance)
                .map(Snippet.Import.class::cast)
                .filter(existing -> !existing.staticImport())
                .filter(existing -> existing.definedName().equals(simpleName))
                .filter(existing -> !existing.fullyQualifiedName().equals(fullyQualifiedName))
                .findFirst()
                .map(bound -> new Outcome.ImportRebindingRefused(simpleName,
                        bound.fullyQualifiedName(), bound.id().value(), fullyQualifiedName));
    }

    /**
     * The fully-qualified names of the non-static imports currently in force (US-06) — what
     * {@code RuleBase}'s C-7 pre-check resolves a simple-named supertype through, and what
     * {@code TypesCommand} lists as {@code IMPORTED}. Static imports are excluded: they name a
     * member, not a type, and neither caller has any use for one.
     */
    List<String> activeImportedTypeNames() {
        return snippetStore.activeByKind(SnippetKind.IMPORT).stream()
                .filter(Snippet.Import.class::isInstance)
                .map(Snippet.Import.class::cast)
                .filter(imported -> !imported.staticImport())
                .map(Snippet.Import::fullyQualifiedName)
                .toList();
    }

    /**
     * Every active {@code global} declaration's own line, each normalized to end in {@code ;}
     * (DRL's own terminator — the classifier accepts the line with or without one, {@code
     * IMPORT_STATEMENT}'s own precedent, US-06) — what {@link #rulePreamble()} prepends to
     * every rule and query resource (US-11, closing the claim {@code rulePreamble}'s own
     * Javadoc has made since US-08 task T4). Mirrors {@link #activeImportedTypeNames()}'s own
     * shape exactly, one kind over.
     */
    private List<String> activeGlobalDeclarations() {
        return snippetStore.activeByKind(SnippetKind.GLOBAL).stream()
                .map(Snippet::verbatimSource)
                .map(String::strip)
                .map(line -> line.endsWith(";") ? line : line + ";")
                .toList();
    }

    /** The last dot-separated segment — the name an import introduces into scope (US-06). */
    private static String simpleNameOf(String fullyQualifiedName) {
        int lastDot = fullyQualifiedName.lastIndexOf('.');
        return lastDot == -1 ? fullyQualifiedName : fullyQualifiedName.substring(lastDot + 1);
    }

    private Outcome submitDeclaration(String verbatimSource) {
        Optional<String> definedName = declaredName(verbatimSource);
        if (definedName.isEmpty()) {
            return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    null, "cannot find a type name after 'declare'",
                    1, null, "")));
        }

        PreambleBuilder.Preamble preamble = declarePreamble();
        String content = preamble.text() + verbatimSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(definedName.get());
        SnippetId candidateId = snippetStore.previewNextId();
        String path = ResourceNamer.path(candidateId);

        // Open Question 12 (solution-design.adoc), bounded retirement of D-5's P-6 deviation:
        // prove a redefinition compiles off to the side, retracting nothing, before C-13 forces
        // the live session to retract anything for it. A broken redefinition now costs nothing
        // (US-14, as amended) — nothing below this block runs when the probe itself is
        // rejected, so the ordinary Rejected outcome below is a true statement. Skipped for a
        // brand-new declare (previousActive empty): C-14's own "an add never regenerates an
        // existing type" means there is nothing yet for a candidate build to protect.
        if (previousActive.isPresent()) {
            RuleBase.BuildResult probe = ruleBase.probeReplacement(
                    List.of(previousActive.get().resourcePath()), path, content);
            if (probe instanceof RuleBase.BuildResult.Rejected(var failures)) {
                return rejected(failures, preamble.lineCount(), verbatimSource);
            }
        }

        // C-13 (solution-design.adoc): a stale fact handle's retraction is a silent no-op, so
        // every live fact of this type must be collected, rendered and retracted *before* the
        // replace is attempted, never after — regardless of whether the attempt goes on to
        // succeed. Reached now only once the probe above has already proven the redefinition
        // compiles, so this can fail to honor P-6 only on the narrow residual path where the
        // candidate and the live build disagree (D-5's own declared, narrow deviation, US-14,
        // as amended).
        //
        // C-14: a genuine redefinition regenerates every currently declared type's class, not
        // only the one named — RuleBase.replace rebuilds the whole rule base from scratch on
        // every submission (forced by C-8) — so every declared type is swept here, not only
        // definedName. A brand-new declare (previousActive empty) never triggers this: it is
        // an add, not a replace, and C-14's own spikes confirm an add never regenerates an
        // existing type.
        List<Outcome.FactRow> retracted =
                previousActive.isPresent() ? retractFactsOfAllDeclaredTypes() : List.of();

        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success ignored -> {
                SnippetStore.InstallResult install =
                        snippetStore.installDeclaration(definedName.get(), verbatimSource, path);
                yield declareOutcome(install, definedName.get(), fieldsOf(definedName.get()), previousActive.orElse(null), retracted);
            }
            case RuleBase.BuildResult.Rejected(var failures) -> {
                Outcome.Rejected rejectedOutcome = rejected(failures, preamble.lineCount(), verbatimSource);
                yield retracted.isEmpty()
                        ? rejectedOutcome
                        : new Outcome.TypeRedefinitionFailed(
                                rejectedOutcome.diagnostics(), definedName.get(), retracted);
            }
        };
    }

    /**
     * Every live fact of every currently declared type, retracted and released — {@code C-14}
     * (solution-design.adoc): a genuine {@code declare} redefinition regenerates every
     * declared type's class, not only the one named, so every one of them needs the same
     * treatment {@link #retractFactsOfType} already gives the redefined type itself.
     * {@code snippetStore.activeByKind(DECLARE)} is read before the replace runs, so it still
     * includes the type currently being redefined — its old snippet is not marked
     * {@code OVERWRITTEN} until {@code installDeclaration} runs, later in this same call.
     */
    private List<Outcome.FactRow> retractFactsOfAllDeclaredTypes() {
        List<Outcome.FactRow> retracted = new ArrayList<>();
        for (Snippet declared : snippetStore.activeByKind(SnippetKind.DECLARE)) {
            retracted.addAll(retractFactsOfType(declared.definedName()));
        }
        return retracted;
    }

    /**
     * Every live fact whose runtime type's simple name is {@code typeName}, retracted and
     * released from {@link FactHandleRegistry} — {@code /delete}'s own primitive (US-18),
     * reused here rather than a second implementation. Composed from {@link #factsOfType}
     * (the read) and {@link #retractByIds} (the mutation) — split apart for US-27, whose own
     * {@code DropCommand} needs the read alone, before a type's removal is even attempted,
     * and the retraction alone, only after that removal has already succeeded (C-16: unlike
     * C-13's redefinition case, a plain removal leaves facts retractable afterward, but their
     * fields become unreadable once the {@code FactType} is gone).
     */
    private List<Outcome.FactRow> retractFactsOfType(String typeName) {
        List<Outcome.FactRow> rows = factsOfType(typeName);
        retractByIds(rows.stream().map(Outcome.FactRow::handleId).toList());
        return rows;
    }

    /**
     * Every live fact whose runtime type's simple name is {@code typeName}, read and
     * rendered — never retracted (US-27's own pre-removal read, C-16: fields must be read
     * before a type's removal, since {@code FactCodec} can no longer resolve a matching
     * declared type afterward). Reconciles the registry against the live session first (the
     * same discipline {@code FactsCommand} already applies before reading), so a fact a
     * rule's own consequence inserted is not missed.
     */
    List<Outcome.FactRow> factsOfType(String typeName) {
        factHandleRegistry.reconcile(ruleBase.session().getFactHandles());
        return factHandleRegistry.entries().stream()
                .filter(entry -> {
                    Object fact = ruleBase.session().getObject(entry.handle());
                    return fact != null && fact.getClass().getSimpleName().equals(typeName);
                })
                .map(this::toFactRow)
                .toList();
    }

    /**
     * Retracts exactly the fact handles named by {@code ids}, resolved fresh through {@link
     * FactHandleRegistry} — no re-render (US-27: by the time this runs, the declared type
     * that would resolve a fact's fields may already be gone, C-16). An id that no longer
     * resolves to a live handle is silently skipped, not an error — the same tolerance
     * {@link FactHandleRegistry#release} already has for a handle already gone.
     */
    void retractByIds(List<Integer> ids) {
        for (int id : ids) {
            factHandleRegistry.release("$" + id).ifPresent(handle -> ruleBase.session().delete(handle));
        }
    }

    private Outcome.FactRow toFactRow(FactHandleRegistry.Entry entry) {
        Object fact = ruleBase.session().getObject(entry.handle());
        List<Outcome.FieldValue> fields = factCodec.fieldsOf(fact).stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        return new Outcome.FactRow(entry.id(), fact.getClass().getSimpleName(), fields);
    }

    /**
     * Mirrors {@link #ruleOutcome}, but for {@code DECLARE}: a redefinition reports {@link
     * Outcome.TypeRedefined} (US-14, carrying whatever {@link #retractFactsOfType} retracted)
     * rather than the generic {@link Outcome.Replaced} {@code submitRule} still uses — the two
     * diverged once a type redefinition needed to report more than a rule's ever does.
     */
    private Outcome declareOutcome(SnippetStore.InstallResult install, String definedName,
            List<Outcome.FieldSpec> fields, Snippet previousActive,
            List<Outcome.FactRow> retracted) {
        return Optional.ofNullable(previousActive)
                .map(prev -> (Outcome) new Outcome.TypeRedefined(install.installed().id().value(),
                        prev.id().value(), definedName, fields, retracted))
                .orElseGet(() -> new Outcome.Defined(
                        install.installed().id().value(), SnippetKind.DECLARE, definedName, fields));
    }

    /**
     * Mirrors {@link #submitDeclaration}: build the rule policy's preamble (task T4), resolve
     * whether this is a redefinition, submit under {@link RuleBase}'s two-phase commit, and
     * install on success. Differs only where a rule genuinely differs from a declaration — its
     * name may be absent from the user's own text, and it carries no fields.
     */
    private Outcome submitRule(String verbatimSource) {
        SnippetId candidateId = snippetStore.previewNextId();
        Optional<String> parsedName = ruleName(verbatimSource);
        String definedName = parsedName.orElseGet(
                () -> ANONYMOUS_RULE_PREFIX + candidateId.value());
        // The generated name is injected only into what RuleBase compiles, never into
        // Snippet.verbatimSource (C-9, D-1) — the user's own text is preserved byte for byte
        // regardless of whether a name had to be invented for it.
        String contentSource =
                parsedName.isPresent() ? verbatimSource : withGeneratedRuleName(verbatimSource, definedName);

        PreambleBuilder.Preamble preamble = rulePreamble();
        String content = preamble.text() + contentSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(definedName);
        String path = ResourceNamer.path(candidateId);

        primeAgendaIfSafe();
        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success(var remapped) -> {
                SnippetStore.InstallResult install =
                        snippetStore.installRule(definedName, verbatimSource, path);
                Outcome outcome = ruleOutcome(install, definedName, previousActive.orElse(null));
                // US-22: non-empty only when this submission carried agenda-group/
                // ruleflow-group and RuleBase replaced the live session for it (C-11) — every
                // other rule submission's remapped is always empty, so this never fires for
                // the common case.
                if (!remapped.isEmpty()) {
                    factHandleRegistry.remapAfterSessionReplacement(remapped);
                    yield new Outcome.SessionRefreshed(outcome, remapped.size());
                }
                yield outcome;
            }
            case RuleBase.BuildResult.Rejected(var failures) ->
                    rejected(failures, preamble.lineCount(), verbatimSource);
        };
    }

    /**
     * US-09. A function is cheap in exactly the way an import is (`C-1` does not reach it,
     * measured with a control in {@code FunctionContractTest}), and cheaper still: unlike an
     * import, a function body cannot reference a global under any arrangement — {@code
     * declarePreamble()} (package line alone) is reused as-is rather than a third near-identical
     * method, since a function's preamble policy is identical to a {@code declare} resource's
     * for a different reason (a {@code declare} is excluded because rewriting it is destructive,
     * {@code D-13}; a function is excluded because it cannot see a global regardless).
     *
     * <p>No {@link #primeAgendaIfSafe()} call: verified directly (task T3's own spike, folded
     * into the milestone's measurements) that adding a function resource with an unfired fact
     * already present and an existing rule matching it does not retrigger {@code C-10} — a
     * function introduces no new left-hand side for a fact to be matched against, so there is
     * nothing for {@code C-10}'s mechanism to reach. Calling it here anyway would guard against
     * a defect that cannot occur (`P-4`).
     *
     * <p>No pre-emptive duplicate-name check either: {@code snippetStore.activeByName} is
     * kind-agnostic and checked exactly as {@link #submitRule} checks it, so a second submission
     * of an existing function's name always reaches {@code RuleBase.replace}, never a second
     * {@code RuleBase.add} of a live name — the only way the engine's own raw, misattributed
     * duplicate-function diagnostic (`FunctionContractTest`'s own pinned case) is ever produced.
     * The existing redefinition path already closes this, the same way it already closes it for
     * {@code RULE}.
     */
    private Outcome submitFunction(String verbatimSource) {
        Matcher matcher = FUNCTION_HEADER.matcher(verbatimSource);
        if (!matcher.find()) {
            return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    null, "cannot read a function signature from this definition",
                    1, null, verbatimSource.strip())));
        }
        String definedName = matcher.group(1);
        List<Outcome.FieldSpec> parameters = QuerySignature.parseParameterList(matcher.group(2));

        PreambleBuilder.Preamble preamble = declarePreamble();
        String content = preamble.text() + verbatimSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(definedName);
        SnippetId candidateId = snippetStore.previewNextId();
        String path = ResourceNamer.path(candidateId);

        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success ignored -> {
                SnippetStore.InstallResult install =
                        snippetStore.installFunction(definedName, verbatimSource, path);
                yield definedOrReplacedOutcome(
                        SnippetKind.FUNCTION, install, definedName, parameters, previousActive.orElse(null));
            }
            case RuleBase.BuildResult.Rejected(var failures) ->
                    rejected(failures, preamble.lineCount(), verbatimSource);
        };
    }

    /**
     * US-10. A query needs the *rule* preamble, not the package-line-only one a function gets
     * — measured with a control (`docs/tasks/M5/milestone-a-complete-rule-language.adoc`'s own
     * `<<query-columns>>`): a query referencing a global compiles only with the active-globals
     * copy in its own resource, rejected identically without it. `C-1` reaches queries exactly
     * as it reaches rules.
     *
     * <p><b>Unlike a function, this calls {@link #primeAgendaIfSafe()}.</b> Verified directly
     * (`NamedQueryContractTest`): a fact inserted but never fired over, then a named query
     * installed with no priming, reports the fact <em>twice</em> in the query's own results —
     * and a rule added afterward matching the same fact then double-fires too. This is `C-10`
     * reaching a named query's own installation, not only the ad-hoc synthetic query {@code
     * QueryRunner} already primes for.
     *
     * <p>Only the quoted name form is parsed — {@link QuerySignature}'s own precedent is {@link
     * #RULE_NAME}: DRL accepts a bare, unquoted query name too (measured), but no {@code
     * US-10} scenario exercises one, so none is built (`P-4`).
     */
    private Outcome submitQuery(String verbatimSource) {
        Optional<QuerySignature> signature = QuerySignature.parse(verbatimSource);
        if (signature.isEmpty()) {
            return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    null, "cannot read a query name from this definition",
                    1, null, verbatimSource.strip())));
        }
        String definedName = signature.get().definedName();
        List<Outcome.FieldSpec> parameters = signature.get().parameters();

        PreambleBuilder.Preamble preamble = rulePreamble();
        String content = preamble.text() + verbatimSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(definedName);
        SnippetId candidateId = snippetStore.previewNextId();
        String path = ResourceNamer.path(candidateId);

        primeAgendaIfSafe();
        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success ignored -> {
                SnippetStore.InstallResult install =
                        snippetStore.installQuery(definedName, verbatimSource, path);
                yield definedOrReplacedOutcome(
                        SnippetKind.QUERY, install, definedName, parameters, previousActive.orElse(null));
            }
            case RuleBase.BuildResult.Rejected(var failures) ->
                    rejected(failures, preamble.lineCount(), verbatimSource);
        };
    }

    /**
     * US-11: the story's own centre of gravity. A global's own resource is cheap in isolation
     * (`declarePreamble()`'s own shape — a `global` line never needs to see another global), but
     * {@code C-1} makes every active rule and query resource carry its own copy of the full
     * global set, so declaring or redefining one means <em>rewriting every one of them</em>
     * under a new preamble — and that rewrite must be proven to compile, as a whole batch,
     * before any of it — including the global's own resource — touches the live session.
     * Sequentially committing live and hoping would leave a dependent's stale preamble behind on
     * any failure partway through, reintroducing the exact "two live resources, conflicting
     * declarations" hazard `<<probe-first>>` exists to close (`docs/tasks/M5/us-11.adoc`'s own
     * `<<why-this-story-next>>`, third finding).
     *
     * <p>Redefinition is by name (`snippetStore.activeByName`), the same kind-agnostic
     * mechanism `submitRule`/`submitFunction`/`submitQuery` already use — never a second,
     * `installImport`-style sticky binding: `C-20`'s own contrast, measured, is that a global
     * genuinely can be redefined, even to a different type, as long as nothing that depends on
     * it breaks (checked by the probe below, not pre-judged here).
     *
     * <p>No {@link #primeAgendaIfSafe()} call anywhere in this method: {@code C-10} is about a
     * <em>never-fired</em> fact being matched twice by a <em>newly installed</em> left-hand
     * side, and rewriting a rule's preamble introduces no new LHS for any rule — the re-fire
     * `<<refire>>` measures is a different, desired phenomenon (an already-fired fact
     * re-matching a rule whose preamble changed), reported below via the invalidation counts,
     * never suppressed by priming.
     */
    private Outcome submitGlobal(String verbatimSource) {
        Matcher matcher = GLOBAL_STATEMENT.matcher(verbatimSource.strip());
        if (!matcher.matches()) {
            return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    null, "cannot read a type and name from this global declaration",
                    1, null, verbatimSource.strip())));
        }
        String declaredType = matcher.group(1);
        String definedName = matcher.group(2);
        String normalizedLine = normalizedGlobalLine(verbatimSource);

        Optional<Snippet> previousActive = snippetStore.activeByName(definedName);
        PreambleBuilder.Preamble newRulePreamble =
                PreambleBuilder.build(List.of(), globalDeclarationsWith(definedName, normalizedLine));

        List<Snippet> rulesToRewrite = snippetStore.activeByKind(SnippetKind.RULE);
        List<Snippet> queriesToRewrite = snippetStore.activeByKind(SnippetKind.QUERY);

        // Every candidate path is allocated up front, in the exact order the commit phase below
        // installs them — previewNextId() only peeks (D-1's own "no reservation" contract), so
        // the sequence nextId, nextId + 1, ... is predicted here and then reproduced exactly,
        // safe only because the shell is single-threaded (SnippetStore's own class Javadoc) and
        // nothing else can call an install* method in between.
        int nextValue = snippetStore.previewNextId().value();
        SnippetId globalId = new SnippetId(nextValue++);
        String globalPath = ResourceNamer.path(globalId);
        List<String> rulePaths = new ArrayList<>();
        for (int i = 0; i < rulesToRewrite.size(); i++) {
            rulePaths.add(ResourceNamer.path(new SnippetId(nextValue++)));
        }
        List<String> queryPaths = new ArrayList<>();
        for (int i = 0; i < queriesToRewrite.size(); i++) {
            queryPaths.add(ResourceNamer.path(new SnippetId(nextValue++)));
        }

        List<String> pathsToRemove = new ArrayList<>();
        Map<String, String> newContentByPath = new LinkedHashMap<>();
        // Every candidate path's own currently-active snippet, if it stands in for a rewrite
        // rather than the global's own new content — a rejected probe's failures name a
        // candidate path that will never be installed, so mapping a failure back to something
        // the author can actually look up means mapping it back to *this*, not to SnippetStore
        // (DiagnosticMapper.mapAgainstSnippet's own reasoning).
        Map<SnippetId, Snippet> rewriteTargetsByNewId = new LinkedHashMap<>();
        String globalContent = declarePreamble().text() + normalizedLine + "\n";
        previousActive.ifPresent(prev -> pathsToRemove.add(prev.resourcePath()));
        newContentByPath.put(globalPath, globalContent);
        for (int i = 0; i < rulesToRewrite.size(); i++) {
            Snippet rule = rulesToRewrite.get(i);
            pathsToRemove.add(rule.resourcePath());
            newContentByPath.put(rulePaths.get(i), newRulePreamble.text() + rule.verbatimSource());
            rewriteTargetsByNewId.put(
                    ResourceNamer.idFor(rulePaths.get(i)).orElseThrow(), rule);
        }
        for (int i = 0; i < queriesToRewrite.size(); i++) {
            Snippet query = queriesToRewrite.get(i);
            pathsToRemove.add(query.resourcePath());
            newContentByPath.put(queryPaths.get(i), newRulePreamble.text() + query.verbatimSource());
            rewriteTargetsByNewId.put(
                    ResourceNamer.idFor(queryPaths.get(i)).orElseThrow(), query);
        }

        RuleBase.BuildResult probe = ruleBase.probeMultiReplacement(pathsToRemove, newContentByPath);
        if (probe instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return rejectedGlobalBatch(failures, globalId, rewriteTargetsByNewId,
                    declarePreamble().lineCount(), newRulePreamble.lineCount(), verbatimSource);
        }

        // The probe above already proved the whole batch compiles together (C-8's own
        // "candidate's verdict is the live build's verdict", confirmed a third time for this
        // caller by RuleBaseTest's own MultiResourceProbe) — committed sequentially below with
        // no further disagreement check, the same trust submitDeclaration's own Open Question
        // 12 probe already places in a single-resource version of this exact guarantee.
        build(globalPath, globalContent, previousActive.orElse(null));
        SnippetStore.InstallResult globalInstall =
                snippetStore.installGlobal(definedName, declaredType, verbatimSource, globalPath);

        for (int i = 0; i < rulesToRewrite.size(); i++) {
            Snippet rule = rulesToRewrite.get(i);
            ruleBase.replace(rule.resourcePath(), rulePaths.get(i),
                    newRulePreamble.text() + rule.verbatimSource());
            snippetStore.installRule(rule.definedName(), rule.verbatimSource(), rulePaths.get(i));
        }
        for (int i = 0; i < queriesToRewrite.size(); i++) {
            Snippet query = queriesToRewrite.get(i);
            ruleBase.replace(query.resourcePath(), queryPaths.get(i),
                    newRulePreamble.text() + query.verbatimSource());
            snippetStore.installQuery(query.definedName(), query.verbatimSource(), queryPaths.get(i));
        }

        int rulesInvalidated = rulesToRewrite.size();
        int queriesInvalidated = queriesToRewrite.size();
        return previousActive
                .map(prev -> (Outcome) new Outcome.GlobalRedeclared(globalInstall.installed().id().value(),
                        prev.id().value(), definedName, declaredType, rulesInvalidated, queriesInvalidated))
                .orElseGet(() -> new Outcome.GlobalDeclared(globalInstall.installed().id().value(),
                        definedName, declaredType, rulesInvalidated, queriesInvalidated));
    }

    /**
     * Every currently active global's own line, {@code definedName}'s own current one excluded
     * (it is being superseded, whether this is a first declaration or a redefinition — either
     * way {@code normalizedNewLine} is its replacement), plus {@code normalizedNewLine} itself —
     * what the <em>new</em> {@code rulePreamble()} must reflect before it has actually been
     * installed anywhere, since the probe needs to see the post-change world before any of it is
     * live.
     */
    private List<String> globalDeclarationsWith(String definedName, String normalizedNewLine) {
        List<String> lines = new ArrayList<>();
        for (Snippet global : snippetStore.activeByKind(SnippetKind.GLOBAL)) {
            if (!global.definedName().equals(definedName)) {
                lines.add(normalizedGlobalLine(global.verbatimSource()));
            }
        }
        lines.add(normalizedNewLine);
        return lines;
    }

    /** {@code global <type> <name>} normalized to end in {@code ;} — see {@link #activeGlobalDeclarations()}. */
    private static String normalizedGlobalLine(String verbatimSource) {
        String stripped = verbatimSource.strip();
        return stripped.endsWith(";") ? stripped : stripped + ";";
    }

    /**
     * Maps every failure from a rejected invalidation batch to a located {@link
     * Outcome.Diagnostic} — the global's own new resource maps through the ordinary {@link
     * DiagnosticMapper#map} (the caller already holds that exact text), but a failure against
     * any <em>other</em> candidate path in the batch is against a pre-existing rule or query the
     * user did not just type — never installed under that candidate path either, since the whole
     * batch is refused — so it maps through {@link DiagnosticMapper#mapAgainstSnippet} instead,
     * named by {@code rewriteTargetsByNewId} rather than derived from the failing path itself.
     * This is the attributable "which dependent broke" naming `docs/tasks/M5/us-11.adoc`'s own
     * DoD calls for, in place of the milestone plan's own predicted (and, on inspection,
     * unneeded) dedicated rejection variant (`P-4`: the existing {@code Rejected}/
     * {@code Diagnostic} shape already covers it, once it can name a snippet other than the one
     * just submitted).
     */
    private Outcome.Rejected rejectedGlobalBatch(List<RuleBase.BuildFailure> failures, SnippetId globalId,
            Map<SnippetId, Snippet> rewriteTargetsByNewId, int declarePreambleLineCount,
            int rulePreambleLineCount, String verbatimSource) {
        List<Outcome.Diagnostic> diagnostics = failures.stream()
                .map(failure -> {
                    Optional<SnippetId> failureId = ResourceNamer.idFor(failure.path());
                    if (failureId.isPresent() && failureId.get().equals(globalId)) {
                        return DiagnosticMapper.map(failure, declarePreambleLineCount, verbatimSource);
                    }
                    Snippet target = failureId.map(rewriteTargetsByNewId::get).orElseThrow(
                            () -> new IllegalStateException(
                                    "engine reported a failure against a path outside this batch: "
                                            + failure.path()));
                    return DiagnosticMapper.mapAgainstSnippet(failure, rulePreambleLineCount, target);
                })
                .toList();
        return new Outcome.Rejected(diagnostics);
    }

    /**
     * Mirrors {@link #ruleOutcome}, generalised to a {@code kind} and a parameter/field list —
     * {@code Outcome.Defined}/{@code Outcome.Replaced} already carry {@code List<FieldSpec>},
     * and a function's parameter list and a query's are the same shape, so both kinds share
     * this one construction rather than a third near-identical copy.
     */
    private Outcome definedOrReplacedOutcome(SnippetKind kind, SnippetStore.InstallResult install,
            String definedName, List<Outcome.FieldSpec> fields, @Nullable Snippet previousActive) {
        return Optional.ofNullable(previousActive)
                .map(prev -> (Outcome) new Outcome.Replaced(install.installed().id().value(),
                        prev.id().value(), kind, definedName, fields))
                .orElseGet(() -> new Outcome.Defined(
                        install.installed().id().value(), kind, definedName, fields));
    }

    // ------------------------------------------------------------------------------ C-10's fix

    /**
     * Closes {@code solution-design.adoc}'s {@code C-10}: a fact inserted but never fired over
     * is matched <em>twice</em> by the first rule — or, found spiking {@code US-24} task
     * {@code T2}, the first ad-hoc query — later added for it, unless {@code fireAllRules()}
     * runs at least once, as a no-op, between the insert and that addition. Called immediately
     * before every rule installation ({@code add} or {@code replace}), and passed to {@link
     * QueryCommand} as a {@code Runnable} for {@link dev.kierat.drlshell.memory.QueryRunner}
     * to call immediately before installing a transient query — before the new construct ever
     * reaches {@code RuleBase} either way, which the fix requires:
     * spiking this empirically found that priming <em>after</em> a matching rule already exists
     * does not merely fail to help, it silently discards the very match it was meant to
     * preserve (confirmed against a real, unfiltered {@code fireAllRules()} call made after
     * installation — the rule's own genuine first match vanished rather than surviving for a
     * later real fire).
     *
     * <p><b>Why this is gated, not unconditional.</b> A real, unfiltered {@code
     * fireAllRules()} is the only mechanism found that actually closes the defect — an {@code
     * AgendaFilter} that rejects every match was tried first, on the theory that a call
     * structurally incapable of executing a consequence must be safe by construction. Spiking
     * it proved the opposite: a rejected match is not preserved for a later real fire, it is
     * discarded outright, silently — worse than {@code C-10} itself, which at least
     * double-counts a match rather than erasing one. A real fire, by contrast, only risks
     * firing something the user has not asked for yet, which is visible (console output,
     * mutated facts), not a silent loss.
     *
     * <p>That residual risk — firing a genuine, unrelated, already-pending activation early —
     * is why this method checks {@link #safeToPrimeUnconditionally()} first: it only primes
     * when no live fact could possibly match any rule already installed, which makes the call
     * provably a true no-op for every existing rule, not merely a no-op in the one scenario
     * tried. When it is not safe — some other rule genuinely has unfired work pending — priming
     * is skipped and {@code C-10} is left open for that specific, narrow overlap (an unrelated
     * new rule's own first match may still be double-counted). No side-effect-free way to
     * detect "is anything currently pending" exists in the public {@code kie-api} — verified,
     * not assumed: {@code AgendaGroup} exposes no size, and a {@code matchCreated} listener that
     * calls {@code KieSession.halt()} the instant a match appears does not prevent that match's
     * own consequence from running first. Reaching into {@code kie-internal}'s {@code
     * InternalAgenda} for a precise pending-count was considered and rejected as
     * disproportionate to this gap for a REPL feature, echoing {@code D-2}'s own stated
     * wariness of {@code kie-internal} as a liability. "Never fire without being asked" is
     * judged the more important invariant to hold unconditionally; "the fired count is exactly
     * right in every interleaving" is not — see {@code docs/tasks/M1/us-21.adoc} task T2.
     */
    private void primeAgendaIfSafe() {
        if (safeToPrimeUnconditionally()) {
            ruleBase.session().fireAllRules();
        }
    }

    /**
     * True only when no live fact in working memory could possibly match any rule already
     * installed — checked by testing each live fact's simple class name against every active
     * rule's own verbatim source, the same lightweight whole-word text scan {@link
     * #declaredName}/{@link #ruleName} already use elsewhere in this class rather than a real
     * parse (D-6 reserves structural parsing for {@code drools-drl-parser}, not needed for this
     * narrow a check). This can only ever be conservative in the safe direction: a live fact
     * whose type is merely <em>mentioned</em> in a rule that does not actually match that
     * instance's field values (e.g. {@code Order(fired == false)} against an {@code Order} that
     * already has {@code fired == true}) is treated as unsafe even though priming would truly
     * be harmless — over-cautious, never over-eager.
     */
    private boolean safeToPrimeUnconditionally() {
        List<Snippet> activeRules = snippetStore.activeByKind(SnippetKind.RULE);
        if (activeRules.isEmpty()) {
            return true;
        }
        for (Object fact : ruleBase.session().getObjects()) {
            String simpleName = fact.getClass().getSimpleName();
            for (Snippet rule : activeRules) {
                if (mentionsTypeName(rule.verbatimSource(), simpleName)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean mentionsTypeName(String source, String typeName) {
        return Pattern.compile("\\b" + Pattern.quote(typeName) + "\\b").matcher(source).find();
    }

    /** The two-phase commit itself (D-2): identical for every kind, per {@code RuleBase}'s own design. */
    private RuleBase.BuildResult build(String path, String content, Snippet previousActive) {
        return previousActive != null
                ? ruleBase.replace(previousActive.resourcePath(), path, content)
                : ruleBase.add(path, content);
    }

    /**
     * Whether this install is a fresh definition or a redefinition, per {@code SnippetStore}'s
     * bookkeeping. {@code RULE}-only since US-14: a {@code DECLARE} redefinition reports
     * {@link Outcome.TypeRedefined} via {@link #declareOutcome} instead, which also carries
     * whatever facts had to be retracted first (D-5) — {@code Outcome.Replaced} is never again
     * constructed with {@code SnippetKind.DECLARE}.
     */
    private Outcome ruleOutcome(SnippetStore.InstallResult install, String definedName,
            @Nullable Snippet previousActive) {
        return Optional.ofNullable(previousActive)
                .map(prev -> (Outcome) new Outcome.Replaced(install.installed().id().value(),
                        prev.id().value(), SnippetKind.RULE, definedName, List.of()))
                .orElseGet(() -> new Outcome.Defined(
                        install.installed().id().value(), SnippetKind.RULE, definedName, List.of()));
    }

    private Outcome.Rejected rejected(List<RuleBase.BuildFailure> failures, int preambleLineCount,
            String verbatimSource) {
        List<Outcome.Diagnostic> diagnostics = failures.stream()
                .map(failure -> DiagnosticMapper.map(failure, preambleLineCount, verbatimSource))
                .toList();
        return new Outcome.Rejected(diagnostics);
    }

    private List<Outcome.FieldSpec> fieldsOf(String definedName) {
        return ruleBase.factType(definedName)
                .map(type -> type.getFields().stream()
                        .map(field -> new Outcome.FieldSpec(field.getName(), field.getType().getSimpleName()))
                        .toList())
                .orElse(List.of());
    }

    private static Optional<String> declaredName(String verbatimSource) {
        Matcher matcher = DECLARE_NAME.matcher(verbatimSource);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /**
     * The quoted form only (US-08 task T1: no story exercises a bare rule name). An empty
     * quoted name (C-9: {@code rule ""} compiles, naming the rule {@code ""}) is treated the
     * same as no name at all — neither is a name any tooling could later resolve or display.
     */
    private static Optional<String> ruleName(String verbatimSource) {
        Matcher matcher = RULE_NAME.matcher(verbatimSource);
        if (!matcher.find() || matcher.group(1).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(matcher.group(1));
    }

    /**
     * Rewrites the buffer's own leading {@code rule} keyword to carry a generated name (C-9:
     * DRL rejects a rule with no name token at all, so one must be supplied before the
     * resource ever reaches the compiler). {@code verbatimSource} is guaranteed to start with
     * {@code rule} — {@link InputClassifier} would not have classified it {@code RULE}
     * otherwise — so the leading match always succeeds.
     */
    private static String withGeneratedRuleName(String verbatimSource, String generatedName) {
        Matcher matcher = LEADING_RULE_KEYWORD.matcher(verbatimSource);
        if (!matcher.find()) {
            throw new IllegalStateException(
                    "not a rule snippet, contradicting InputClassifier: " + verbatimSource);
        }
        return verbatimSource.substring(0, matcher.end()) + " \"" + generatedName + "\""
                + verbatimSource.substring(matcher.end());
    }

    // ------------------------------------------------------------------------- preamble policy

    /**
     * A declare resource's preamble (D-13): the package line alone, never rebuilt once
     * written. D-13's original "one-time snapshot of imports" was narrowed on 2026-08-30 —
     * a declared type's field resolves a simple name from an import in any resource, so
     * there is nothing to snapshot. Kept as its own call site, never shared with
     * {@link #rulePreamble}, so the two policies can diverge the moment `US-11` gives them
     * something to diverge on (US-08 task T4).
     */
    private PreambleBuilder.Preamble declarePreamble() {
        return PreambleBuilder.build(List.of(), List.of());
    }

    /**
     * A rule resource's preamble (C-1): every active global, rebuilt whenever one changes,
     * since a rule can see a global only in its own resource. Imports are <em>not</em> here
     * — C-1's own correction, measured 2026-08-30. Wired for real by US-11: this method's own
     * value was identical to {@link #declarePreamble}'s until then only because {@link
     * #activeGlobalDeclarations()} was always empty, never because the two shared a policy —
     * kept as its own call site precisely so this day would not require revisiting that one
     * (US-08 task T4). Called by {@code submitRule}/{@code submitQuery}, and by {@code
     * submitGlobal}'s own invalidation batch for every resource it rewrites (US-11).
     */
    private PreambleBuilder.Preamble rulePreamble() {
        return PreambleBuilder.build(List.of(), activeGlobalDeclarations());
    }
}
