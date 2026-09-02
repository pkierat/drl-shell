package dev.kierat.drlshell;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.command.CommandRegistry;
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
 * The single entry point of the shell's core - the test seam this project is built around.
 * Feed it one line, or one whole snippet, at a time; it returns the resulting {@link Outcome}
 * once a complete definition or command has been submitted, and {@link Optional#empty()}
 * while a multi-line snippet is still being buffered by {@link SnippetBuffer}.
 *
 * <p>Composes classification ({@link InputClassifier}), buffering while incomplete, then on
 * completion resolves a resource path ({@link ResourceNamer}), assembles its content
 * ({@link PreambleBuilder}), submits it under {@link RuleBase}'s two-phase commit, records
 * success in {@link SnippetStore}, and maps any failure through {@link DiagnosticMapper}.
 * Every branch returns an {@link Outcome}; none throws for user input - a construct this
 * shell does not support becomes {@link Outcome.NoOp}, never an exception.
 *
 * <p>Every {@link SnippetKind} reaches {@link RuleBase}, and {@link #submit}'s own
 * {@code switch} is exhaustive over the enum: a new kind cannot compile without a case here.
 *
 * <p><b>{@link #execute} carries a backstop, {@link Outcome.InternalError}, added by the
 * post-M7 code review (R3) after a fourth distinct raw throwable was found escaping this
 * method in a shipped release.</b> Every {@code throw} site reachable from {@code execute} is
 * still expected to carry its own argument for why it cannot fire - the backstop is not a
 * licence to stop making that argument for a new one. It exists because every argument made so
 * far has been sound right up until the day it was not, and on that day the alternative is not
 * "a slightly wrong answer", it is the whole session: every definition and every fact, gone
 * with the process. See {@code docs/tasks/M8/post-M7-code-review.adoc}, R3.
 */
public final class Shell implements AutoCloseable {

    // [ \t]+, not \s+: the name must follow "declare" on the same line. A newline right after
    // "declare" (a nameless block, e.g. "declare\nend") must not let the terminating "end" -
    // or a field line's leading identifier - be mistaken for the type name.
    private static final Pattern DECLARE_NAME = Pattern.compile("\\bdeclare[ \\t]+([A-Za-z_][\\w.]*)");

    // Quoted form only. Same-line requirement as DECLARE_NAME, for the same reason: a rule
    // name is always written on the "rule" keyword's own line.
    private static final Pattern RULE_NAME = Pattern.compile("\\brule[ \\t]+\"([^\"]*)\"");
    private static final Pattern LEADING_RULE_KEYWORD = Pattern.compile("^[ \\t]*\\brule\\b");

    // Captures the optional `static` and the dotted name, with the trailing ';' optional -
    // DRL does not require it, and InputClassifier does not either. A trailing line comment
    // is tolerated because the classifier already masks it.
    private static final Pattern IMPORT_STATEMENT =
            Pattern.compile("^\\s*import\\s+(static\\s+)?([\\w.$]+(?:\\.\\*)?)\\s*;?\\s*$");
    private static final String ANONYMOUS_RULE_PREFIX = "$anon$";

    // A file's own package declaration (what /save always writes first) is read and skipped,
    // never installed - every resource this shell builds carries the fixed internal package
    // `shell`, which is not a user-facing setting for a loaded file's own package to be
    // reconciled against. Same anchored-line shape as IMPORT_STATEMENT, trailing ';' optional
    // for the same reason.
    private static final Pattern PACKAGE_STATEMENT = Pattern.compile("^\\s*package\\s+[\\w.]+\\s*;?\\s*$");

    // Single-line like IMPORT_STATEMENT, trailing ';' optional for the same reason
    // (InputClassifier's own GLOBAL completion rule, mirroring IMPORT's). The type's character
    // class is FUNCTION_HEADER's own ([\w.\[\]<>]+) - a global's declared type is written the
    // same way a function's return type is (dotted name, optional generic argument, optional
    // array brackets). Group 1 is the type, group 2 the name.
    private static final Pattern GLOBAL_STATEMENT =
            Pattern.compile("^\\s*global\\s+([\\w.\\[\\]<>]+)\\s+([A-Za-z_]\\w*)\\s*;?\\s*$");

    // Same-line requirement as DECLARE_NAME/RULE_NAME, for the same reason: a function's
    // name always follows "function" on that construct's own opening line. Group 1 is the
    // name; group 2 is the raw, unparsed parameter list text between the matching parens.
    private static final Pattern FUNCTION_HEADER =
            Pattern.compile("\\bfunction\\s+[\\w.\\[\\]<>]+\\s+([A-Za-z_]\\w*)\\s*\\(([^)]*)\\)");

    private final SnippetStore snippetStore = new SnippetStore();
    // Every complete input unit, never touched by replaceRuleBase()/resetSession() - "the
    // shell's own memory of what was typed" survives a /reset exactly as command history
    // survives in any REPL, the same reasoning Settings already established for a different
    // kind of state that isn't rule-base state.
    private final HistoryStore historyStore = new HistoryStore();
    // Not final: every other collaborator in this class can be built once, but the rule base
    // must be replaceable or /reset cannot exist. Read through ruleBase(), never captured -
    // see newRuleBase and replaceRuleBase.
    private RuleBase ruleBase = newRuleBase();
    private final SnippetBuffer buffer = new SnippetBuffer();
    // A pending confirmation is a second SnippetBuffer-shaped pause, not a blocking read:
    // Shell.execute stays a pure function of one line either way. Holds the deferred action
    // a confirming command (DropCommand) supplied at the point it asked - the one place in
    // this project a "command" is data rather than executable code. null when nothing is
    // pending, rather than Optional.empty() - a field, never wrapped for its own sake; every
    // caller sees Optional only at the method boundaries that already returned one.
    private @Nullable Supplier<Outcome> pendingConfirmation = null;
    // False until ScriptDriver calls disableConfirmations() - interactive behaviour (a
    // confirmation resolves on the next typed line) is therefore unchanged unless a caller
    // explicitly opts out of it.
    private boolean confirmationsDisabled = false;
    private final FactCodec factCodec = new FactCodec(name -> ruleBase().factType(name),
            () -> ruleBase().declaredTypeClassLoader());
    private final FactHandleRegistry factHandleRegistry = new FactHandleRegistry();
    // Never touched by replaceRuleBase()/resetSession() - that omission, not a guard inside
    // either method, is what makes a setting survive /reset while a global does not.
    private final Settings settings = new Settings();
    private final CommandRegistry commandRegistry;
    // Promoted from a constructor-local variable so ruleBaseInspector() (ShellCompleter's own
    // seam - a JLine-aware class outside this one) reads the identical instance the
    // constructor already wires into ClasspathCommand/RulesCommand/TypesCommand, rather than a
    // second one built fresh against the same Supplier<Optional<KiePackage>>.
    private final RuleBaseInspector ruleBaseInspector;
    // "Facts have changed since the last /fire" - a shell-level flag, deliberately not an
    // engine query. Reaching into kie-internal's InternalAgenda would work technically but is
    // rejected in favor of consistency with the same trade already made for the identical
    // question elsewhere in this class (see primeAgendaIfSafe's own Javadoc). Updated
    // centrally in execute(), never per command (see updatePendingFlag).
    private boolean factsChangedSincePriorFire = false;
    // Empty until DrlShell.runInteractive calls enableInteractiveEditing, after it has a
    // real Terminal to hand off to - a script, a startup option, or a Shell never handed one
    // stays empty for its whole lifetime. EditCommand tells this apart from a real,
    // interactive launch attempt that failed (EditResult.Unavailable, from a wired
    // TerminalEditorInvoker): "no session to edit in at all" degrades cleanly as a skipped
    // warning, never a script-halting error, while "a launch was attempted and nothing could
    // be started" is reported as an error naming what to configure. Read fresh by EditCommand
    // on every call (this::editorInvoker), the same "supplier, never a captured value"
    // discipline established for RuleBase. null, not Optional.empty(), for the same reason
    // pendingConfirmation is: the wrapper belongs at the editorInvoker() accessor, not the
    // field it reads.
    private @Nullable EditorInvoker editorInvoker = null;

    public Shell() {
        // this.ruleBaseInspector must exist before CommandRegistry's constructor runs: it
        // builds every command in the dev.kierat.drlshell.command package, several
        // of which read it back out through ruleBaseInspector() immediately. The registration
        // list itself, and the reasoning behind its order, live in CommandRegistry's own
        // constructor now - the one place that actually assembles it.
        //
        // Every command's constructor takes exactly one argument - this Shell itself - and
        // derives whatever it needs from it via public accessors, rather than being handed a
        // bag of pre-bound collaborators. Nothing a command derives from `this` captures a
        // RuleBase or a KieSession by value - every one is read through a method reference
        // (`shell::ruleBase`, `shell::session`) resolved afresh on every call, so that replacing
        // the holder replaces what every command addresses. A *bound* method reference on the
        // rule base itself (ruleBase::kiePackage) would be no better than a value: it fixes the
        // receiver here, at construction. Only a plain value collaborator that is never
        // replaced - FactCodec, SnippetStore, RuleBaseInspector - is read once, directly, via
        // its own accessor.
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
        this.commandRegistry = new CommandRegistry(this);
    }

    /** Test seam: inject a registry pre-populated with test doubles. */
    Shell(CommandRegistry commandRegistry) {
        this.commandRegistry = commandRegistry;
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
    }

    /**
     * Test seam: the registry {@code new Shell()} actually builds, for a test that inspects the
     * real commands rather than an injected stub - {@code CommandRegistryTest}'s own metadata
     * check would otherwise run only against test doubles, never against {@code InsertCommand}/
     * {@code FactsCommand}/{@code FireCommand}/{@code QueryCommand} themselves.
     */
    public CommandRegistry commandRegistry() {
        return commandRegistry;
    }

    /**
     * The same read {@code RuleBaseInspector}/{@code FactCodec}/{@code SnippetStore} already
     * give every {@code ShellCommand}, exposed for {@code ShellCompleter} - a JLine-aware,
     * driver-layer class living outside {@code Shell} on purpose: nothing below
     * {@code Shell.execute} may know a terminal exists, and a {@code Completer}-typed method
     * here would violate that as surely as a {@code Terminal}-typed one would. Mirrors
     * {@link #commandRegistry()}'s existing shape exactly.
     */
    public RuleBaseInspector ruleBaseInspector() {
        return ruleBaseInspector;
    }

    public FactCodec factCodec() {
        return factCodec;
    }

    public FactHandleRegistry factHandleRegistry() {
        return factHandleRegistry;
    }

    public SnippetStore snippetStore() {
        return snippetStore;
    }

    /**
     * The classloader an <em>imported</em> type resolves through - never the declared-type one
     * {@code FactCodec}'s own constructor captured, which is not the same classloader and does
     * not see the session classpath. The identical value {@code TypesCommand} already receives
     * as a bound supplier, exposed here for {@code ShellCompleter}'s own field-name completion.
     */
    public ClassLoader sessionClassLoader() {
        return ruleBase().classLoader();
    }

    /** Whether anything is possibly pending - see {@link #factsChangedSincePriorFire}'s own field Javadoc. */
    boolean hasPendingWork() {
        return factsChangedSincePriorFire;
    }

    /** The pending snippet's own raw text, for {@code EditCommand} - empty if nothing is buffered. */
    public Optional<String> pendingSnippetText() {
        return buffer.isPending() ? Optional.of(buffer.contents()) : Optional.empty();
    }

    public Optional<EditorInvoker> editorInvoker() {
        return Optional.ofNullable(editorInvoker);
    }

    /**
     * {@code DrlShell.runInteractive}'s own call, once, after it has a real {@code Terminal}
     * to build a {@code TerminalEditorInvoker} from - the same "primed once, from outside
     * {@code /set}'s own plumbing" shape {@link #primeTableMaxWidth} already established for a
     * different piece of terminal-derived state. Never called by {@code ScriptDriver} or by
     * startup-option composition, so {@code /edit} keeps degrading cleanly in both.
     */
    void enableInteractiveEditing(EditorInvoker invoker) {
        this.editorInvoker = invoker;
    }

    public Optional<Outcome> execute(String line) {
        Optional<Outcome> result;
        try {
            result = pendingConfirmation != null
                    ? continueConfirmation(line)
                    : (buffer.isPending() ? continueBuffering(line) : classifyFresh(line));
        } catch (RuntimeException e) {
            // The backstop (R3, post-M7 code review) for every throw site on this path argued
            // unreachable and, at least once, wrong - see the class Javadoc above. Not a
            // licence to stop making that argument for a new throw site; see it made at each
            // one still below.
            result = Optional.of(new Outcome.InternalError(line.strip(), e));
        }
        result.ifPresent(this::updatePendingFlag);
        return result;
    }

    /**
     * The single choke point every {@link #execute} caller passes through - interactive,
     * script, {@code /open}, {@code /!} replay - the same "one recording point" discipline
     * history recording already established, reused here for a second cross-cutting concern
     * rather than re-derived per call site. A conservative, presence-only signal: a
     * working-memory mutation sets it, a fully-consumed fire clears it, and a rule/query
     * definition alone leaves it unchanged - extending it to cover "a new rule now matches a
     * pre-existing fact" would fire on every rule definition regardless of whether any live
     * fact could ever match it, worse noise than the gap it would close, the same trade-off
     * {@link #primeAgendaIfSafe()}'s own residual gap already accepts.
     *
     * <p><b>{@code Outcome.SessionRefreshed} is a dedicated case, not the {@code default}
     * arm (post-M8 review S10).</b> It wraps whatever construct triggered a session
     * replacement ({@code Defined}/{@code Replaced} from {@code submitRule}, {@code
     * GlobalDeclared}/{@code GlobalRedeclared} from {@code submitGlobal}), none of which the
     * switch below otherwise treats as pending-setting - so falling through to {@code default}
     * left the flag exactly as a fully-consumed {@code /fire} had just left it, even though
     * {@code C-19}'s own re-armed agenda means every carried-over fact is freshly eligible to
     * fire again. {@code Outcome.EditSubmitted}/{@code Outcome.FireInterrupted}, the switch's
     * other two wrappers, need no case: each already-replayed unit inside an {@code
     * EditSubmitted} passed through this exact method on its own when it was originally
     * executed, and {@code FireInterrupted} is built by {@code InteractiveDriver} only after
     * {@code execute} has already returned, so this method never sees one.
     */
    private void updatePendingFlag(Outcome outcome) {
        switch (outcome) {
            case Outcome.Inserted ignored -> factsChangedSincePriorFire = true;
            case Outcome.InsertedMany ignored -> factsChangedSincePriorFire = true;
            case Outcome.FactReplaced ignored -> factsChangedSincePriorFire = true;
            case Outcome.FactReplacedMany ignored -> factsChangedSincePriorFire = true;
            case Outcome.Retracted ignored -> factsChangedSincePriorFire = true;
            case Outcome.RetractedMany ignored -> factsChangedSincePriorFire = true;
            // post-M9 review T10: workingMemoryFullyCleared tells a genuine /delete --all or
            // /reset --facts (true - working memory really is empty, so the marker really can
            // clear) apart from /delete --all <pattern> (false - only the matched facts were
            // retracted, and an unrelated, still-pending activation elsewhere must not be
            // reported as settled).
            case Outcome.AllRetracted(var ignored, boolean workingMemoryFullyCleared) -> {
                if (workingMemoryFullyCleared) {
                    factsChangedSincePriorFire = false;
                }
            }
            case Outcome.SessionReset ignored -> factsChangedSincePriorFire = false;
            case Outcome.RulesFired(var ignored1, var ignored2, boolean limitReached, var ignored3) ->
                    factsChangedSincePriorFire = limitReached;
            case Outcome.FireFailed ignored -> factsChangedSincePriorFire = true;
            case Outcome.SessionRefreshed(var inner, int refiredEligibleCount) -> {
                if (refiredEligibleCount > 0) {
                    factsChangedSincePriorFire = true;
                } else {
                    updatePendingFlag(inner);
                }
            }
            default -> { /* every other Outcome leaves the flag unchanged, see method Javadoc */ }
        }
    }

    /**
     * Called once, by {@code ScriptDriver}, before the first line of a non-interactive run, and
     * by {@code DrlShell.call()} before {@code --classpath}/{@code --drl} startup
     * composition runs (post-M9 review T7) - never by {@code OpenCommand} on its own: {@code
     * /open}'s own behaviour, called mid-session, is unaffected. Once set, a command that would
     * otherwise pause on the pending-confirmation mechanism is refused outright instead - see
     * {@link #handleCommand}, the one place this flag is read.
     */
    void disableConfirmations() {
        confirmationsDisabled = true;
    }

    /**
     * Reverses {@link #disableConfirmations()} - {@code DrlShell.call()}'s own call, once,
     * after startup composition has run with confirmations disabled and interactive mode is
     * about to begin, where a confirmation must resolve on the next <em>typed</em> line exactly
     * as {@code D-21} specifies (post-M9 review T7). Never called by {@code ScriptDriver}: its
     * own disablement must last the whole non-interactive run.
     */
    void enableConfirmations() {
        confirmationsDisabled = false;
    }

    /**
     * Registers the action a confirming command (e.g. {@code DropCommand}) will run once the
     * pending question is answered "yes" - a callback resolved by the very next call to
     * {@link #execute}, never blocking this one.
     */
    public void requestConfirmation(Supplier<Outcome> onConfirmed) {
        pendingConfirmation = onConfirmed;
    }

    // R13 (post-M7 code review): @Nullable is documentation-only in this codebase (no
    // @NullMarked package, no checker wired into the build - see solution-design.adoc's own
    // JSpecify disposition note) but is applied consistently, so a reader can trust an
    // unannotated reference/return is never null without re-deriving it from the body.
    public @Nullable FactType factType(String name) {
        return ruleBase.factType(name).orElse(null);
    }

    /**
     * The live rule base - the one holder that is replaceable. Every collaborator that needs a
     * rule base reaches it through this method, never through the field: a reference captured
     * at construction would go on addressing whichever rule base happened to be live at that
     * moment.
     */
    public RuleBase ruleBase() {
        return ruleBase;
    }

    /**
     * The only place a {@code RuleBase} is constructed, so there is exactly one place its
     * per-instance configuration lives - the active import list an {@code extends} clause's
     * own pre-check resolves a supertype through. A replacement that forgot it would start
     * rejecting {@code declare X extends Y} for an imported {@code Y} only after a reset, which
     * is precisely the class of bug that is found months later.
     */
    private RuleBase newRuleBase() {
        RuleBase created = new RuleBase();
        created.importsInForce(this::activeImportedTypeNames);
        return created;
    }

    /**
     * The live {@code KieSession}, exposed for the same reason {@link #factType} is: a test
     * needs a way to insert a fact and fire the engine directly to observe a rule's effect,
     * the same seam the engine-level contract tests already use.
     */
    public KieSession session() {
        return ruleBase.session();
    }

    /**
     * Whether a multi-line snippet is being buffered, or a confirmation is pending - lets a
     * driver switch its prompt. The two states can never coexist: a pending confirmation is
     * checked first by {@link #execute}, and a pending snippet already refuses every
     * {@code /}-command, so a confirming command is never even reached while one is buffering.
     */
    public boolean isPending() {
        return buffer.isPending() || pendingConfirmation != null;
    }

    /**
     * Every complete input unit recorded so far, for {@code HistoryCommand}/{@code BangCommand}
     * (via {@code this::historyEntries}, the same bound-reference pattern every other command
     * reaching a {@code Shell} capability already uses) and for {@code InteractiveDriver}'s own
     * mirroring into JLine's history - exposed rather than {@link HistoryStore} itself, so
     * neither caller can reach past the read-only view.
     */
    public List<HistoryStore.Entry> historyEntries() {
        return historyStore.entries();
    }

    /**
     * The swap {@code /reset} performs. Every collaborator that needs a rule base reaches it
     * through a supplier, never a captured reference, precisely so this swap is safe: the only
     * property that matters is "every command driven <em>after</em> a swap sees the new rule
     * base", never a reading taken at construction - a supplier dereferenced once at
     * construction is indistinguishable from a value until the day it matters.
     *
     * <p>Replays the discarded rule base's classpath entries onto the fresh one's classloader
     * <em>before</em> closing anything, so the session classpath is preserved across a reset -
     * a classloader itself cannot be handed to a second {@code RuleBase}, so each entry is
     * re-appended one at a time. Building the replacement first, only closing the old rule base
     * once the new one exists, means a replay failure (a classpath entry removed from disk
     * since it was added - nothing in this project guards against that separately) leaves the
     * live session as the one still working, rather than the shell holding a disposed rule base
     * while finding out.
     *
     * <p>Closes the old rule base rather than dropping it, and that is load-bearing rather than
     * tidy: a merely-dropped session goes on accepting inserts and reporting counts, silently,
     * on a session nothing reads any more. A disposed one answers every call with
     * {@code IllegalStateException}, so a command left holding a value fails at once instead of
     * diverging quietly.
     *
     * <p><b>The state this deliberately does not repair.</b> {@link FactHandleRegistry} and
     * {@link SnippetStore} still describe the session that was discarded after this method
     * alone returns - a {@code $1} from before the swap reads as {@code null} and <em>throws a
     * raw {@code NullPointerException} out of {@code drools-core}</em> if deleted.
     * {@link #resetSession()}, this method's one production caller, is what repairs both; a
     * test that calls this method directly must re-establish whatever it intends to address
     * afterwards.
     */
    void replaceRuleBase() {
        List<String> classpath = ruleBase.classLoader().entries();
        RuleBase fresh = newRuleBase();
        try {
            for (String entry : classpath) {
                fresh.classLoader().append(Path.of(entry));
            }
        } catch (RuntimeException e) {
            // A classpath entry can vanish from disk between being appended and being
            // replayed here - SessionClassLoader.append's own backstop throws when that
            // happens. fresh is a live KieSession and an open URLClassLoader that nothing
            // else will ever reach once this method returns; leaving it unclosed leaks both.
            // The live session (this.ruleBase) is untouched above, so it stays the one
            // still working, exactly as this method's own class Javadoc promises.
            fresh.close();
            throw e;
        }
        ruleBase.close();
        ruleBase = fresh;
    }

    /**
     * {@code /reset} with no argument: {@link #replaceRuleBase()}'s classpath-preserving swap,
     * plus clearing exactly the two stores that swap deliberately leaves untouched -
     * {@link SnippetStore#reset()} discards all snippets, {@link FactHandleRegistry#reset()}
     * restarts fact-handle ids at {@code $1}. Package-private only because nothing outside
     * {@code Shell} needs it directly; {@code ResetCommand} reaches it through
     * {@code this::resetSession}, a bound reference to {@code Shell} itself rather than to
     * {@code ruleBase} - safe, since {@code Shell} is never the thing a swap replaces.
     */
    public Outcome resetSession() {
        replaceRuleBase();
        snippetStore.reset();
        factHandleRegistry.reset();
        return new Outcome.SessionReset();
    }

    /**
     * {@code /reset --facts}: retracts every live fact and restarts fact-handle ids at
     * {@code $1}, leaving the rule base and every definition untouched. Cheaper and safer than
     * a full reset - nothing is rebuilt, so "a genuine redefinition regenerates every declared
     * type's class" does not apply here; this deletes facts, it never resubmits a resource.
     *
     * <p>{@code getFactHandles()} is copied into a plain list before any {@code delete} runs -
     * deleting while iterating the session's own live collection is not safe.
     */
    public Outcome resetFacts() {
        List<FactHandle> handles = List.copyOf(ruleBase.session().getFactHandles());
        for (FactHandle handle : handles) {
            ruleBase.session().delete(handle);
        }
        factHandleRegistry.reset();
        return new Outcome.AllRetracted(handles.size());
    }

    /**
     * The startup seam {@code DrlShell.call()} uses once, after reading the real terminal's
     * width - never reached through {@code /set}'s own {@code Outcome} plumbing, since nothing
     * was typed.
     */
    void primeTableMaxWidth(int width) {
        settings.primeTableMaxWidth(width);
    }

    /**
     * The live table width - read fresh on every render ("read through, never capture",
     * applied to a value rather than an object), so a {@code /set table.max-width} typed
     * mid-session reaches the very next line {@link InteractiveDriver} renders.
     */
    int tableMaxWidth() {
        return settings.tableMaxWidth();
    }

    /**
     * The package {@code /save} writes, read fresh on every call (the same "read through,
     * never capture" discipline {@link #tableMaxWidth} already establishes) so a
     * {@code /set package} typed mid-session reaches the very next {@code /save}.
     */
    public String packageName() {
        return settings.packageName();
    }

    /**
     * Whether {@code /fire}'s own failure report includes the thrown exception's stack trace,
     * read fresh on every render for the identical reason {@link #tableMaxWidth} is.
     */
    boolean stackTraceOnRequest() {
        return settings.stackTraceOnRequest();
    }

    /** {@code /set} with no argument: every shell setting, current value and default. */
    public Outcome listSettings() {
        List<Outcome.SettingRow> rows = new ArrayList<>();
        for (String name : settings.names()) {
            rows.add(new Outcome.SettingRow(name, settings.valueOf(name), settings.defaultOf(name)));
        }
        return new Outcome.SettingsListed(rows);
    }

    /**
     * {@code /set <name> <value>}: refused, naming every known setting, when {@code name} is
     * not one {@link Settings} holds; refused as a plain {@link Outcome.NoOp} - the same shape
     * {@code ResetCommand}/{@code ClasspathCommand} already use for a malformed argument with
     * no fixed wording - when the value does not parse.
     */
    public Outcome changeSetting(String name, String value) {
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
                // branch is the pending half of the identical rule) - nothing was ever built,
                // so there is nothing here worth replaying.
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
            // Reported explicitly as NotADefinition rather than a suppressible NoOp: a line
            // that is neither a command nor a recognized definition is worth surfacing, not
            // silently discarding.
            case InputClassifier.Classification.Unknown ignored -> {
                historyStore.record(line);
                yield Optional.of(new Outcome.NotADefinition(line.strip()));
            }
        };
    }

    /**
     * A blank line, a line comment ({@code //} or {@code #}), a block comment opener
     * ({@code /*}), or a {@code package} declaration - none of them a command or a DRL
     * construct, so none of them worth reporting {@link Outcome.NotADefinition} for. Stated
     * once, here, at the one point every fresh line passes through regardless of caller:
     * {@code /open}, a script/pipe path and the interactive prompt all reach this the same
     * way, so a {@code // note to self} typed at {@code drl> } is silently accepted exactly
     * as it would be inside a loaded file - one rule, not three.
     *
     * <p>Checked only for a <em>fresh</em> line, never while {@link #buffer} is pending - a
     * comment or a blank line inside a multi-line snippet is part of the definition's own text
     * and must reach the buffer unchanged; see {@link #continueBuffering}'s own narrowed guard
     * for the mid-snippet half of this same rule.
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
        // Bare "/edit" mid-snippet is not a genuine command attempt to refuse below - it edits
        // the pending snippet itself, and EditCommand reads the still-pending buffer
        // (pendingSnippetText()) and decides whether to clear it, exactly as /cancel's own
        // branch just above does directly. "/edit <id>" is not carved out here: editing a
        // *different*, already-recorded snippet while a new one is still being typed falls
        // through to the ordinary refusal below like any other mid-snippet command attempt.
        if (stripped.equals("/edit")) {
            // Recorded here for the same reason classifyFresh's own Command branch records
            // every command but /cancel: this is a genuine unit of input, unlike /cancel's own
            // pure discard, which has nothing worth replaying.
            historyStore.record(line);
            return Optional.of(handleCommand(line));
        }
        // A "//" line comment or a "/*"-opened block comment is legitimate DRL the author
        // typed as part of the pending definition, not an attempted command - both start with
        // '/' but neither is one. Refusing them here, as an earlier version of this guard did,
        // silently deleted the comment from the stored snippet: the definition went on to
        // compile successfully, just without the line the author typed. A genuine command
        // typed mid-snippet never starts with "//" or "/*", so this narrowing changes nothing
        // about refusing those.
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
            // never removes that head. Handled rather than assumed - "execute never throws" -
            // so a change to InputClassifier's rules would degrade, not crash.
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
     * The same pause {@link #continueBuffering} already gives a multi-line snippet, for a
     * pending confirmation instead. {@code "yes"}/{@code "y"} runs the deferred action and
     * returns whatever {@link Outcome} it produces; {@code "no"}/{@code "n"}/{@code /cancel}
     * abandons it; anything else is refused with {@link #continueBuffering}'s own "finish it,
     * or use /cancel" wording, adapted.
     */
    private Optional<Outcome> continueConfirmation(String line) {
        String stripped = line.strip();
        if (stripped.equals("/cancel") || stripped.equalsIgnoreCase("no") || stripped.equalsIgnoreCase("n")) {
            pendingConfirmation = null;
            return Optional.of(new Outcome.NoOp("Cancelled."));
        }
        if (stripped.equalsIgnoreCase("yes") || stripped.equalsIgnoreCase("y")) {
            Supplier<Outcome> action = Objects.requireNonNull(pendingConfirmation);
            pendingConfirmation = null;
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
        // A bare "/" - nothing followed the slash, so there is no attempted command name to
        // look up or suggest against (the unknown-command handling below needs a name).
        return name.map(s -> commandRegistry.find(s)
                .map(command -> refuseIfNonInteractiveConfirmation(command.execute(argumentsOf(stripped))))
                // Replaces an earlier "is not implemented in this version" fallback, which
                // falsely claimed every unrecognized token named a real, merely-unbuilt
                // command.
                .orElseGet(() -> new Outcome.UnknownCommand(s, commandRegistry.suggest(s)))).orElseGet(() -> new Outcome.NoOp("no command given after '/'"));
    }

    /**
     * If the command just run asked its own pending question - {@code pendingConfirmation} is
     * now present - and {@link #confirmationsDisabled} says nobody is there to answer it, clear
     * it immediately and substitute a refusal for whatever the command itself returned, rather
     * than leaving the question pending for the next line to (mis)answer. Reads {@code outcome}
     * structurally, not by asking the command; neither {@code DropCommand} nor {@code
     * SaveCommand} knows this mode exists.
     */
    private Outcome refuseIfNonInteractiveConfirmation(Outcome outcome) {
        if (!confirmationsDisabled || pendingConfirmation == null) {
            return outcome;
        }
        pendingConfirmation = null;
        String question = switch (outcome) {
            case Outcome.ConfirmationRequired confirmationRequired -> confirmationRequired.action();
            case Outcome.OverwriteConfirmationRequired(var path) -> "overwrite " + path;
            default -> "this action";
        };
        return new Outcome.NonInteractiveConfirmationRefused(question);
    }

    /** The token right after the leading {@code /}, up to the first space - {@code CommandRegistry}'s key. */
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
            // Every SnippetKind has a case - no default branch left to fall through to, and
            // none is written: a new kind cannot compile without its own case here.
            case GLOBAL -> submitGlobal(verbatimSource);
        };
    }

    /**
     * An import is the cheapest snippet this shell installs: one line, its own resource, and
     * nothing to invalidate - an import declared in any resource is visible to every resource,
     * so no rule, query or function is rebuilt when one arrives.
     *
     * <p><b>The one pre-check this project makes against the compiler's own judgement.</b>
     * A simple name, once bound by an import, is bound for the life of the session - the
     * binding outlives the resource, so replacing or dropping the import does not release it.
     * The engine accepts a second, conflicting import <em>silently</em> and then rejects
     * whatever rule first uses the name, blaming a resource the author has just written for a
     * mistake made earlier. Refusing here turns a deferred, misattributed failure into an
     * immediate, accurate one. This shell otherwise never second-guesses the compiler,
     * including for the unresolvable-import case just below, which is left entirely to the
     * engine.
     *
     * <p>The check reads every import ever installed, not only the active ones
     * ({@link SnippetStore#everByKind}), because a dropped import still holds its binding.
     * Static imports are exempt: two static imports of the same member name do not collide, so
     * there is no binding to protect.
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

        // Keyed on the full name, not the simple one - see SnippetStore.installImport. For a
        // non-static import the two coincide (any other case was refused above); for a static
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
                    rejected(failures, path, preamble.lineCount(), verbatimSource);
        };
    }

    /**
     * Refuses if {@code simpleName} was ever bound to a different type in this session. Empty
     * - proceed - when the name is unbound, or when it is bound to this very type, which is an
     * ordinary, idempotent re-import.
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
     * The fully-qualified names of the non-static imports currently in force - what
     * {@code RuleBase}'s {@code extends}-clause pre-check resolves a simple-named supertype
     * through, and what {@code TypesCommand} lists as {@code IMPORTED}. Static imports are
     * excluded: they name a member, not a type, and neither caller has any use for one.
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
     * (DRL's own terminator - the classifier accepts the line with or without one, the same
     * precedent {@code IMPORT_STATEMENT} sets) - what {@link #rulePreamble()} prepends to
     * every rule and query resource. Mirrors {@link #activeImportedTypeNames()}'s own shape
     * exactly, one kind over.
     */
    private List<String> activeGlobalDeclarations() {
        return snippetStore.activeByKind(SnippetKind.GLOBAL).stream()
                .map(Snippet::verbatimSource)
                .map(String::strip)
                .map(line -> line.endsWith(";") ? line : line + ";")
                .toList();
    }

    /** The last dot-separated segment - the name an import introduces into scope. */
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

        // Prove a redefinition compiles off to the side, retracting nothing, before the live
        // session is forced to retract anything for it. A broken redefinition now costs
        // nothing - nothing below this block runs when the probe itself is rejected, so the
        // ordinary Rejected outcome below is a true statement. Skipped for a brand-new declare
        // (previousActive empty): an add never regenerates an existing type, so there is
        // nothing yet for a candidate build to protect.
        if (previousActive.isPresent()) {
            RuleBase.BuildResult probe = ruleBase.probeReplacement(
                    List.of(previousActive.get().resourcePath()), path, content);
            if (probe instanceof RuleBase.BuildResult.Rejected(var failures)) {
                return rejected(failures, path, preamble.lineCount(), verbatimSource);
            }
        }

        // A stale fact handle's retraction is a silent no-op, so every live fact of this type
        // must be collected, rendered and retracted *before* the replace is attempted, never
        // after - regardless of whether the attempt goes on to succeed. Reached now only once
        // the probe above has already proven the redefinition compiles, so this can leave the
        // session inconsistent only on the narrow residual path where the candidate and the
        // live build disagree.
        //
        // A genuine redefinition regenerates every currently declared type's class, not only
        // the one named - RuleBase.replace rebuilds the whole rule base from scratch on every
        // submission - so every declared type is swept here, not only definedName. A brand-new
        // declare (previousActive empty) never triggers this: it is an add, not a replace, and
        // an add never regenerates an existing type.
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
                Outcome.Rejected rejectedOutcome = rejected(failures, path, preamble.lineCount(), verbatimSource);
                yield retracted.isEmpty()
                        ? rejectedOutcome
                        : new Outcome.TypeRedefinitionFailed(
                                rejectedOutcome.diagnostics(), definedName.get(), retracted);
            }
        };
    }

    /**
     * Every live fact of every currently declared type, retracted and released - a genuine
     * {@code declare} redefinition regenerates every declared type's class, not only the one
     * named, so every one of them needs the same treatment {@link #retractFactsOfType} already
     * gives the redefined type itself. {@code snippetStore.activeByKind(DECLARE)} is read
     * before the replace runs, so it still includes the type currently being redefined - its
     * old snippet is not marked {@code OVERWRITTEN} until {@code installDeclaration} runs,
     * later in this same call.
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
     * released from {@link FactHandleRegistry} - {@code /delete}'s own primitive, reused here
     * rather than a second implementation. Composed from {@link #factsOfType} (the read) and
     * {@link #retractByIds} (the mutation) - split apart because {@code DropCommand} needs the
     * read alone, before a type's removal is even attempted, and the retraction alone, only
     * after that removal has already succeeded (unlike a redefinition, a plain removal leaves
     * facts retractable afterward, but their fields become unreadable once the {@code
     * FactType} is gone).
     */
    private List<Outcome.FactRow> retractFactsOfType(String typeName) {
        List<Outcome.FactRow> rows = factsOfType(typeName);
        retractByIds(rows.stream().map(Outcome.FactRow::handleId).toList());
        return rows;
    }

    /**
     * Every live fact whose runtime type's simple name is {@code typeName}, read and
     * rendered - never retracted. Fields must be read before a type's removal, since
     * {@code FactCodec} can no longer resolve a matching declared type afterward. Reconciles
     * the registry against the live session first (the same discipline {@code FactsCommand}
     * already applies before reading), so a fact a rule's own consequence inserted is not
     * missed.
     */
    public List<Outcome.FactRow> factsOfType(String typeName) {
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
     * FactHandleRegistry} - no re-render, since by the time this runs the declared type that
     * would resolve a fact's fields may already be gone. An id that no longer resolves to a
     * live handle is silently skipped, not an error - the same tolerance
     * {@link FactHandleRegistry#release} already has for a handle already gone.
     */
    public void retractByIds(List<Integer> ids) {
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
     * Outcome.TypeRedefined} (carrying whatever {@link #retractFactsOfType} retracted) rather
     * than the generic {@link Outcome.Replaced} {@code submitRule} still uses - the two
     * diverged once a type redefinition needed to report more than a rule's ever does.
     */
    private Outcome declareOutcome(SnippetStore.InstallResult install, String definedName,
            List<Outcome.FieldSpec> fields, @Nullable Snippet previousActive,
            List<Outcome.FactRow> retracted) {
        return Optional.ofNullable(previousActive)
                .map(prev -> (Outcome) new Outcome.TypeRedefined(install.installed().id().value(),
                        prev.id().value(), definedName, fields, retracted))
                .orElseGet(() -> new Outcome.Defined(
                        install.installed().id().value(), SnippetKind.DECLARE, definedName, fields));
    }

    /**
     * Mirrors {@link #submitDeclaration}: build the rule policy's preamble, resolve whether
     * this is a redefinition, submit under {@link RuleBase}'s two-phase commit, and install on
     * success. Differs only where a rule genuinely differs from a declaration - its name may be
     * absent from the user's own text, and it carries no fields.
     */
    private Outcome submitRule(String verbatimSource) {
        SnippetId candidateId = snippetStore.previewNextId();
        Optional<String> parsedName = ruleName(verbatimSource);
        String definedName = parsedName.orElseGet(
                () -> ANONYMOUS_RULE_PREFIX + candidateId.value());
        // The generated name is injected only into what RuleBase compiles, never into
        // Snippet.verbatimSource - the user's own text is preserved byte for byte regardless
        // of whether a name had to be invented for it.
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
                // Non-empty only when this submission carried agenda-group/ruleflow-group and
                // RuleBase replaced the live session for it - every other rule submission's
                // remapped is always empty, so this never fires for the common case.
                if (!remapped.isEmpty()) {
                    factHandleRegistry.remapAfterSessionReplacement(remapped);
                    yield new Outcome.SessionRefreshed(outcome, remapped.size());
                }
                yield outcome;
            }
            case RuleBase.BuildResult.Rejected(var failures) -> {
                // post-M9 review T12: this rule resource could have carried agenda-group/
                // ruleflow-group and reached installCarryingAgendaGroup's own failure-path
                // recovery, which re-inserts every fact into a fresh session without ever
                // going through Success.remapped() - repaired here, silently (nothing was
                // accepted for Outcome to report), a no-op when the list is empty, which it
                // always is unless that exact path just ran.
                factHandleRegistry.remapAfterSessionReplacement(ruleBase.lastRejectionRecoveryRemap());
                yield rejected(failures, path, preamble.lineCount(), verbatimSource);
            }
        };
    }

    /**
     * A function is cheap in exactly the way an import is (a global declared elsewhere does
     * not reach it), and cheaper still: unlike an import, a function body cannot reference a
     * global under any arrangement - {@code declarePreamble()} (package line alone) is reused
     * as-is rather than a third near-identical method, since a function's preamble policy is
     * identical to a {@code declare} resource's for a different reason (a {@code declare} is
     * excluded because rewriting it is destructive; a function is excluded because it cannot
     * see a global regardless).
     *
     * <p>No {@link #primeAgendaIfSafe()} call: adding a function resource with an unfired fact
     * already present and an existing rule matching it does not require priming - a function
     * introduces no new left-hand side for a fact to be matched against, so there is nothing
     * for the double-match defect's mechanism to reach. Calling it here anyway would guard
     * against a defect that cannot occur.
     *
     * <p>No pre-emptive duplicate-name check either: {@code snippetStore.activeByName} is
     * kind-agnostic and checked exactly as {@link #submitRule} checks it, so a second
     * submission of an existing function's name always reaches {@code RuleBase.replace}, never
     * a second {@code RuleBase.add} of a live name - the only way the engine's own raw,
     * misattributed duplicate-function diagnostic is ever produced. The existing redefinition
     * path already closes this, the same way it already closes it for {@code RULE}.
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
                    rejected(failures, path, preamble.lineCount(), verbatimSource);
        };
    }

    /**
     * A query needs the <em>rule</em> preamble, not the package-line-only one a function gets:
     * a query referencing a global compiles only with the active-globals copy in its own
     * resource, rejected identically without it. A global declared elsewhere reaches queries
     * exactly as it reaches rules.
     *
     * <p><b>Unlike a function, this calls {@link #primeAgendaIfSafe()}.</b> A fact inserted
     * but never fired over, then a named query installed with no priming, reports the fact
     * <em>twice</em> in the query's own results - and a rule added afterward matching the same
     * fact then double-fires too. This is the double-match defect reaching a named query's own
     * installation, not only the ad-hoc synthetic query {@code QueryRunner} already primes for.
     *
     * <p>Only the quoted name form is parsed - {@link QuerySignature}'s own precedent is
     * {@link #RULE_NAME}: DRL accepts a bare, unquoted query name too, but that form is not
     * built here.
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
                    rejected(failures, path, preamble.lineCount(), verbatimSource);
        };
    }

    /**
     * A global's own resource is cheap in isolation ({@code declarePreamble()}'s own shape -
     * a {@code global} line never needs to see another global), but every active rule and
     * query resource carries its own copy of the full global set, so declaring or redefining
     * one means <em>rewriting every one of them</em> under a new preamble - and that rewrite
     * must be proven to compile, as a whole batch, before any of it - including the global's
     * own resource - touches the live session. Sequentially committing live and hoping would
     * leave a dependent's stale preamble behind on any failure partway through, reintroducing
     * the exact "two live resources, conflicting declarations" hazard this probe-first approach
     * exists to close.
     *
     * <p>Redefinition is by name ({@code snippetStore.activeByName}), the same kind-agnostic
     * mechanism {@code submitRule}/{@code submitFunction}/{@code submitQuery} already use -
     * never a second, {@code installImport}-style sticky binding: unlike an import binding, a
     * global genuinely can be redefined, even to a different type, as long as nothing that
     * depends on it breaks (checked by the probe below, not pre-judged here).
     *
     * <p>No {@link #primeAgendaIfSafe()} call anywhere in this method: priming exists to stop
     * a <em>never-fired</em> fact being matched twice by a <em>newly installed</em> left-hand
     * side, and rewriting a rule's preamble introduces no new LHS for any rule - the re-fire
     * that does happen here is a different, desired phenomenon (an already-fired fact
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
        // installs them - previewNextId() only peeks, it does not reserve, so the sequence
        // nextId, nextId + 1, ... is predicted here and then reproduced exactly, safe only
        // because the shell is single-threaded (see SnippetStore's own class Javadoc) and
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
        // rather than the global's own new content - a rejected probe's failures name a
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
                    declarePreamble().lineCount(), verbatimSource);
        }

        // The probe above already proved the whole batch compiles together - committed
        // sequentially below, the same trust submitDeclaration's own probe already places in a
        // single-resource version of this exact guarantee. R9 (post-M7 code review): each
        // commit's own result is still captured rather than discarded - if C-5's own
        // never-reproduced phase-1-vs-phase-2 disagreement ever did strike partway through this
        // sequence, the earlier version of this code would report GlobalDeclared/GlobalRedeclared
        // regardless, with SnippetStore recording an install RuleBase never actually made. This
        // does not restore whatever the loop already committed before the disagreement - that
        // would need the same session-replacement machinery installCarryingAgendaGroup's own R9
        // fix uses, disproportionate for a trigger no test has ever produced - but it stops
        // silently reporting success over it.
        RuleBase.BuildResult globalBuild = build(globalPath, globalContent, previousActive.orElse(null));
        if (globalBuild instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return rejectedGlobalBatch(failures, globalId, rewriteTargetsByNewId,
                    declarePreamble().lineCount(), verbatimSource);
        }
        SnippetStore.InstallResult globalInstall =
                snippetStore.installGlobal(definedName, declaredType, verbatimSource, globalPath);

        // post-M8 review S1: a rewritten rule that still carries agenda-group/ruleflow-group
        // routes through RuleBase.installCarryingAgendaGroup exactly as a fresh submission does
        // (US-22, C-11) - the live session is disposed and replaced, and every live FactHandle
        // is reissued. submitRule already reads BuildResult.Success's own remapped and calls
        // FactHandleRegistry.remapAfterSessionReplacement; this loop reaches the identical
        // RuleBase.replace path and, until now, never read remapped at all - every handle the
        // shell held went stale silently (C-21: null to every later read) while the fact
        // itself stayed live under a new handle nothing here re-addressed it to. Remapped
        // immediately, inside the loop, so a second grouped rewrite in the same batch composes
        // correctly on top of the first (RuleBase.HandleRemap pairs are by list position within
        // one swap, matched here by the IdentityHashMap S11 fixed reconcile to use too).
        int refiredEligibleCount = 0;
        for (int i = 0; i < rulesToRewrite.size(); i++) {
            Snippet rule = rulesToRewrite.get(i);
            RuleBase.BuildResult ruleBuild = ruleBase.replace(rule.resourcePath(), rulePaths.get(i),
                    newRulePreamble.text() + rule.verbatimSource());
            if (ruleBuild instanceof RuleBase.BuildResult.Rejected(var failures)) {
                // post-M9 review T12: this rewrite could have carried agenda-group/
                // ruleflow-group and reached installCarryingAgendaGroup's own failure-path
                // recovery - repaired silently, a no-op unless that exact path just ran.
                factHandleRegistry.remapAfterSessionReplacement(ruleBase.lastRejectionRecoveryRemap());
                return rejectedGlobalBatch(failures, globalId, rewriteTargetsByNewId,
                        declarePreamble().lineCount(), verbatimSource);
            }
            List<RuleBase.HandleRemap> remapped = switch (ruleBuild) {
                case RuleBase.BuildResult.Success(var r) -> r;
                // Unreachable: the Rejected case already returned above. List.of() rather than
                // a throw - this is a graceful fallback for a branch that cannot run, not an
                // assertion this method needs to make.
                case RuleBase.BuildResult.Rejected ignored -> List.of();
            };
            if (!remapped.isEmpty()) {
                factHandleRegistry.remapAfterSessionReplacement(remapped);
                refiredEligibleCount += remapped.size();
            }
            snippetStore.installRule(rule.definedName(), rule.verbatimSource(), rulePaths.get(i));
        }
        for (int i = 0; i < queriesToRewrite.size(); i++) {
            Snippet query = queriesToRewrite.get(i);
            RuleBase.BuildResult queryBuild = ruleBase.replace(query.resourcePath(), queryPaths.get(i),
                    newRulePreamble.text() + query.verbatimSource());
            if (queryBuild instanceof RuleBase.BuildResult.Rejected(var failures)) {
                return rejectedGlobalBatch(failures, globalId, rewriteTargetsByNewId,
                        declarePreamble().lineCount(), verbatimSource);
            }
            // A query never carries agenda-group/ruleflow-group - RuleBase.hasAgendaGroupAttribute
            // is scoped to the text before a rule's own "when", which a query has none of - so
            // remapped is always empty here. Read anyway, symmetrically with the rule loop
            // above, rather than assumed: the same "state what's needed, never assumed" trade
            // this project already makes elsewhere.
            List<RuleBase.HandleRemap> remapped = switch (queryBuild) {
                case RuleBase.BuildResult.Success(var r) -> r;
                case RuleBase.BuildResult.Rejected ignored -> List.of();
            };
            if (!remapped.isEmpty()) {
                factHandleRegistry.remapAfterSessionReplacement(remapped);
                refiredEligibleCount += remapped.size();
            }
            snippetStore.installQuery(query.definedName(), query.verbatimSource(), queryPaths.get(i));
        }

        int rulesInvalidated = rulesToRewrite.size();
        int queriesInvalidated = queriesToRewrite.size();
        Outcome outcome = previousActive
                .map(prev -> (Outcome) new Outcome.GlobalRedeclared(globalInstall.installed().id().value(),
                        prev.id().value(), definedName, declaredType, rulesInvalidated, queriesInvalidated))
                .orElseGet(() -> new Outcome.GlobalDeclared(globalInstall.installed().id().value(),
                        definedName, declaredType, rulesInvalidated, queriesInvalidated));
        // Non-empty only when this batch rewrote a rule that carries agenda-group/
        // ruleflow-group and RuleBase replaced the live session for it - Outcome.SessionRefreshed
        // is submitRule's own wrapper (US-22), reused rather than a second, near-identical shape:
        // the cost this reports (C-19's re-armed agenda) is identical regardless of which
        // submission triggered the swap.
        return refiredEligibleCount == 0 ? outcome : new Outcome.SessionRefreshed(outcome, refiredEligibleCount);
    }

    /**
     * Every currently active global's own line, {@code definedName}'s own current one excluded
     * (it is being superseded, whether this is a first declaration or a redefinition - either
     * way {@code normalizedNewLine} is its replacement), plus {@code normalizedNewLine} itself -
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

    /** {@code global <type> <name>} normalized to end in {@code ;} - see {@link #activeGlobalDeclarations()}. */
    private static String normalizedGlobalLine(String verbatimSource) {
        String stripped = verbatimSource.strip();
        return stripped.endsWith(";") ? stripped : stripped + ";";
    }

    /**
     * {@code /drop global <name>}: the mirror image of {@link #submitGlobal}'s own
     * invalidation batch (post-M8 review S5, {@code US-27}'s own amendment). The general
     * {@code /drop} mechanism relies on {@code RuleBase.remove}'s own rejection as its
     * dependency check, which is structurally blind for a global - a rule does not depend on
     * the global's own resource, it carries its own embedded copy of the declaration in its
     * preamble ({@code D-3}, since {@code C-1} means a rule cannot see a global declared in a
     * sibling resource at all) - so removing only the standalone global snippet left every
     * dependent still compiling and still working against its own unchanged copy, silently.
     *
     * <p>This rewrites every active rule's and query's own preamble to exclude the global,
     * proven as one batch before anything live changes - the same probe-before-mutating
     * discipline {@code C-18}/Open Question 12/{@code US-11} already established - so a
     * dependent whose own body still names the global fails that probe, and the compiler's
     * own refusal is what {@link #dropGlobalRefused} reports back, by snippet: never a second,
     * independently-maintained dependency graph.
     *
     * <p>Committed sequentially once the probe is clean, the same trust {@code submitGlobal}'s
     * own commit loop already places in an identical guarantee - unreproduced, and, per that
     * method's own R9 note, not restored if it ever disagreed anyway.
     */
    public Outcome dropGlobal(Snippet globalSnippet) {
        String definedName = globalSnippet.definedName();
        PreambleBuilder.Preamble strippedPreamble =
                PreambleBuilder.build(List.of(), globalDeclarationsWithout(definedName));

        List<Snippet> rulesToRewrite = snippetStore.activeByKind(SnippetKind.RULE);
        List<Snippet> queriesToRewrite = snippetStore.activeByKind(SnippetKind.QUERY);

        int nextValue = snippetStore.previewNextId().value();
        List<String> rulePaths = new ArrayList<>();
        for (int i = 0; i < rulesToRewrite.size(); i++) {
            rulePaths.add(ResourceNamer.path(new SnippetId(nextValue++)));
        }
        List<String> queryPaths = new ArrayList<>();
        for (int i = 0; i < queriesToRewrite.size(); i++) {
            queryPaths.add(ResourceNamer.path(new SnippetId(nextValue++)));
        }

        List<String> pathsToRemove = new ArrayList<>();
        pathsToRemove.add(globalSnippet.resourcePath());
        Map<String, String> newContentByPath = new LinkedHashMap<>();
        Map<SnippetId, Snippet> rewriteTargetsByNewId = new LinkedHashMap<>();
        for (int i = 0; i < rulesToRewrite.size(); i++) {
            Snippet rule = rulesToRewrite.get(i);
            pathsToRemove.add(rule.resourcePath());
            newContentByPath.put(rulePaths.get(i), strippedPreamble.text() + rule.verbatimSource());
            rewriteTargetsByNewId.put(ResourceNamer.idFor(rulePaths.get(i)).orElseThrow(), rule);
        }
        for (int i = 0; i < queriesToRewrite.size(); i++) {
            Snippet query = queriesToRewrite.get(i);
            pathsToRemove.add(query.resourcePath());
            newContentByPath.put(queryPaths.get(i), strippedPreamble.text() + query.verbatimSource());
            rewriteTargetsByNewId.put(ResourceNamer.idFor(queryPaths.get(i)).orElseThrow(), query);
        }

        RuleBase.BuildResult probe = ruleBase.probeMultiReplacement(pathsToRemove, newContentByPath);
        if (probe instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return dropGlobalRefused(globalSnippet, failures, rewriteTargetsByNewId);
        }

        RuleBase.BuildResult removeResult = ruleBase.remove(globalSnippet.resourcePath());
        if (removeResult instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return dropGlobalRefused(globalSnippet, failures, rewriteTargetsByNewId);
        }
        snippetStore.drop(globalSnippet.id());

        // post-M9 review T11: mirrors submitGlobal's own commit loop (S1) - a rewritten rule
        // can still carry agenda-group/ruleflow-group, routing through
        // installCarryingAgendaGroup exactly as a fresh submission does (US-22, C-11), and
        // until now this loop remapped FactHandleRegistry (closing S1's own silent-ghost
        // hazard) but never accumulated or reported the cost: C-19's re-armed agenda was
        // incurred and never disclosed. Read the identical way submitGlobal's own two loops
        // already do, "symmetrically... rather than assumed".
        int refiredEligibleCount = 0;
        for (int i = 0; i < rulesToRewrite.size(); i++) {
            Snippet rule = rulesToRewrite.get(i);
            RuleBase.BuildResult ruleBuild = ruleBase.replace(rule.resourcePath(), rulePaths.get(i),
                    strippedPreamble.text() + rule.verbatimSource());
            if (ruleBuild instanceof RuleBase.BuildResult.Rejected(var failures)) {
                // post-M9 review T12: see submitGlobal's own identical note above.
                factHandleRegistry.remapAfterSessionReplacement(ruleBase.lastRejectionRecoveryRemap());
                return dropGlobalRefused(globalSnippet, failures, rewriteTargetsByNewId);
            }
            List<RuleBase.HandleRemap> remapped = switch (ruleBuild) {
                case RuleBase.BuildResult.Success(var r) -> r;
                case RuleBase.BuildResult.Rejected ignored -> List.of();
            };
            if (!remapped.isEmpty()) {
                factHandleRegistry.remapAfterSessionReplacement(remapped);
                refiredEligibleCount += remapped.size();
            }
            snippetStore.installRule(rule.definedName(), rule.verbatimSource(), rulePaths.get(i));
        }
        for (int i = 0; i < queriesToRewrite.size(); i++) {
            Snippet query = queriesToRewrite.get(i);
            RuleBase.BuildResult queryBuild = ruleBase.replace(query.resourcePath(), queryPaths.get(i),
                    strippedPreamble.text() + query.verbatimSource());
            if (queryBuild instanceof RuleBase.BuildResult.Rejected(var failures)) {
                return dropGlobalRefused(globalSnippet, failures, rewriteTargetsByNewId);
            }
            // A query never carries agenda-group/ruleflow-group (RuleBase.hasAgendaGroupAttribute
            // is scoped to a rule's own header, which a query has none of), so remapped is
            // always empty here - read anyway, symmetrically with the rule loop above and with
            // submitGlobal's own query loop, rather than assumed.
            List<RuleBase.HandleRemap> remapped = switch (queryBuild) {
                case RuleBase.BuildResult.Success(var r) -> r;
                case RuleBase.BuildResult.Rejected ignored -> List.of();
            };
            if (!remapped.isEmpty()) {
                factHandleRegistry.remapAfterSessionReplacement(remapped);
                refiredEligibleCount += remapped.size();
            }
            snippetStore.installQuery(query.definedName(), query.verbatimSource(), queryPaths.get(i));
        }

        Outcome outcome = new Outcome.Dropped(globalSnippet.id().value(), SnippetKind.GLOBAL, definedName, List.of());
        // Outcome.SessionRefreshed is submitGlobal's own wrapper (US-22) - reused rather than a
        // second, near-identical shape: the cost this reports (C-19's re-armed agenda) is
        // identical regardless of which submission triggered the swap.
        return refiredEligibleCount == 0 ? outcome : new Outcome.SessionRefreshed(outcome, refiredEligibleCount);
    }

    /** {@link #globalDeclarationsWith}, without a replacement line - {@link #dropGlobal}'s own shape. */
    private List<String> globalDeclarationsWithout(String definedName) {
        List<String> lines = new ArrayList<>();
        for (Snippet global : snippetStore.activeByKind(SnippetKind.GLOBAL)) {
            if (!global.definedName().equals(definedName)) {
                lines.add(normalizedGlobalLine(global.verbatimSource()));
            }
        }
        return lines;
    }

    /**
     * {@code DropCommand.describeDependency}'s own wording, reused rather than re-derived,
     * except a failure's path may name a rewrite candidate not yet in {@code snippetStore} at
     * all - {@code rewriteTargetsByNewId} is checked first, falling back to {@code
     * snippetStore} for any unaffected, pre-existing resource the batch's own full rebuild
     * happened to also report against.
     */
    private Outcome.DropRefused dropGlobalRefused(Snippet globalSnippet, List<RuleBase.BuildFailure> failures,
            Map<SnippetId, Snippet> rewriteTargetsByNewId) {
        Set<String> dependents = new LinkedHashSet<>();
        for (RuleBase.BuildFailure failure : failures) {
            ResourceNamer.idFor(failure.path())
                    .flatMap(id -> Optional.ofNullable(rewriteTargetsByNewId.get(id)).or(() -> snippetStore.byId(id)))
                    .ifPresent(dependent -> dependents.add(dependent.kind().label() + " \""
                            + dependent.definedName() + "\" (snippet " + dependent.id().value() + ")"));
        }
        String reason;
        if (dependents.isEmpty()) {
            reason = "still referenced elsewhere - drop the dependent first";
        } else {
            List<String> ordered = new ArrayList<>(dependents);
            String joined = String.join(", ", ordered);
            reason = joined + (ordered.size() == 1 ? " uses it" : " use it") + " - drop "
                    + (ordered.size() == 1 ? "it" : "them") + " first";
        }
        return new Outcome.DropRefused(globalSnippet.definedName(), reason);
    }

    /**
     * Maps every failure from a rejected invalidation batch to a located {@link
     * Outcome.Diagnostic} - the global's own new resource maps through the ordinary {@link
     * DiagnosticMapper#map} (the caller already holds that exact text), but a failure against
     * any <em>other</em> candidate path in the batch is against a pre-existing rule or query
     * the user did not just type - never installed under that candidate path either, since the
     * whole batch is refused - so it maps through {@link DiagnosticMapper#mapAgainstSnippet}
     * instead, named by {@code rewriteTargetsByNewId} rather than derived from the failing path
     * itself. This attributes "which dependent broke" using the existing {@code Rejected}/
     * {@code Diagnostic} shape, which already covers this once it can name a snippet other than
     * the one just submitted, rather than a dedicated rejection variant.
     *
     * <p><b>Falls back to {@code snippetStore} for a path outside the batch (post-M9 review
     * T14), mirroring {@link #mapFailure}'s own S6 discovery rather than throwing for it.</b>
     * The whole-project {@code buildAll()} behind this batch can report a failure against a
     * sibling resource the batch never rewrote at all (a {@code declare}/{@code function}/
     * {@code import} whose own preamble policy this batch's {@code rulePreambleLineCount} does
     * not apply to) - located against that snippet's own text and kind, via {@link
     * #preambleLineCountFor}, rather than raising an internal invariant violation for a shape
     * {@code mapFailure} already treats as ordinary. A failure naming no snippet at all
     * (empty path - {@code RuleBase.probeContent}'s own internal-error fallback, which blames
     * no one resource) degrades to an unlocated diagnostic instead, the same treatment {@link
     * DiagnosticMapper#map} itself now gives the identical shape.
     */
    private Outcome.Rejected rejectedGlobalBatch(List<RuleBase.BuildFailure> failures, SnippetId globalId,
            Map<SnippetId, Snippet> rewriteTargetsByNewId, int declarePreambleLineCount, String verbatimSource) {
        List<Outcome.Diagnostic> diagnostics = failures.stream()
                .map(failure -> {
                    Optional<SnippetId> failureId = ResourceNamer.idFor(failure.path());
                    if (failureId.isPresent() && failureId.get().equals(globalId)) {
                        return DiagnosticMapper.map(failure, declarePreambleLineCount, verbatimSource);
                    }
                    Optional<Snippet> target = failureId.flatMap(id -> Optional
                            .ofNullable(rewriteTargetsByNewId.get(id)).or(() -> snippetStore.byId(id)));
                    if (target.isPresent()) {
                        return DiagnosticMapper.mapAgainstSnippet(
                                failure, preambleLineCountFor(target.get().kind()), target.get());
                    }
                    return new Outcome.Diagnostic(null, failure.message(), 0, null, "");
                })
                .toList();
        return new Outcome.Rejected(diagnostics);
    }

    /**
     * Mirrors {@link #ruleOutcome}, generalised to a {@code kind} and a parameter/field list -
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

    // ---------------------------------------------------------- priming the agenda before install

    /**
     * Works around an engine quirk: a fact inserted but never fired over is matched
     * <em>twice</em> by the first rule - or the first ad-hoc query - later added for it, unless
     * {@code fireAllRules()} runs at least once, as a no-op, between the insert and that
     * addition. Called immediately before every rule installation ({@code add} or
     * {@code replace}), and passed to {@link QueryCommand} as a {@code Runnable} for {@link
     * dev.kierat.drlshell.memory.QueryRunner} to call immediately before
     * installing a transient query - before the new construct ever reaches {@code RuleBase}
     * either way, which the fix requires: priming <em>after</em> a matching rule already
     * exists does not merely fail to help, it silently discards the very match it was meant to
     * preserve (a real, unfiltered {@code fireAllRules()} call made after installation loses
     * the rule's own genuine first match rather than letting it survive for a later real fire).
     *
     * <p><b>Why this is gated, not unconditional.</b> A real, unfiltered {@code
     * fireAllRules()} is the only mechanism that actually closes the defect - an {@code
     * AgendaFilter} that rejects every match looks safer, on the theory that a call
     * structurally incapable of executing a consequence must be safe by construction, but does
     * the opposite: a rejected match is not preserved for a later real fire, it is discarded
     * outright, silently - worse than the double-match defect itself, which at least
     * double-counts a match rather than erasing one. A real fire, by contrast, only risks
     * firing something the user has not asked for yet, which is visible (console output,
     * mutated facts), not a silent loss.
     *
     * <p>That residual risk - firing a genuine, unrelated, already-pending activation early -
     * is why this method checks {@link #safeToPrimeUnconditionally()} first: it only primes
     * when no live fact could possibly match any rule already installed, which makes the call
     * provably a true no-op for every existing rule, not merely a no-op in the one scenario
     * tried. When it is not safe - some other rule genuinely has unfired work pending - priming
     * is skipped and the double-match defect is left open for that specific, narrow overlap (an
     * unrelated new rule's own first match may still be double-counted). No side-effect-free
     * way to detect "is anything currently pending" exists in the public {@code kie-api}:
     * {@code AgendaGroup} exposes no size, and a {@code matchCreated} listener that calls
     * {@code KieSession.halt()} the instant a match appears does not prevent that match's own
     * consequence from running first. Reaching into {@code kie-internal}'s {@code
     * InternalAgenda} for a precise pending-count is disproportionate to this gap for a REPL
     * feature. "Never fire without being asked" is judged the more important invariant to hold
     * unconditionally; "the fired count is exactly right in every interleaving" is not.
     */
    public void primeAgendaIfSafe() {
        if (safeToPrimeUnconditionally()) {
            ruleBase.session().fireAllRules();
        }
    }

    /**
     * True only when no live fact in working memory could possibly match any rule already
     * installed - checked by testing each live fact's simple class name against every active
     * rule's own verbatim source, the same lightweight whole-word text scan {@link
     * #declaredName}/{@link #ruleName} already use elsewhere in this class rather than a real
     * parse. This can only ever be conservative in the safe direction: a live fact whose type
     * is merely <em>mentioned</em> in a rule that does not actually match that instance's field
     * values (e.g. {@code Order(fired == false)} against an {@code Order} that already has
     * {@code fired == true}) is treated as unsafe even though priming would truly be harmless
     * - over-cautious, never over-eager.
     */
    private boolean safeToPrimeUnconditionally() {
        List<Snippet> activeRules = snippetStore.activeByKind(SnippetKind.RULE);
        if (activeRules.isEmpty()) {
            return true;
        }
        for (Object fact : ruleBase.session().getObjects()) {
            String simpleName = fact.getClass().getSimpleName();
            // R12 (post-M7 code review): compiled once per fact - the pattern depends only on
            // simpleName, not on which rule is being checked - and reused across every active
            // rule below, rather than recompiling an identical pattern once per fact x rule.
            Pattern pattern = WordBoundaryMatcher.wholeWordPattern(simpleName);
            for (Snippet rule : activeRules) {
                if (pattern.matcher(rule.verbatimSource()).find()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The two-phase commit itself: identical for every kind, per {@code RuleBase}'s own design. */
    private RuleBase.BuildResult build(String path, String content, @Nullable Snippet previousActive) {
        return previousActive != null
                ? ruleBase.replace(previousActive.resourcePath(), path, content)
                : ruleBase.add(path, content);
    }

    /**
     * Whether this install is a fresh definition or a redefinition, per {@code SnippetStore}'s
     * bookkeeping. {@code RULE}-only: a {@code DECLARE} redefinition reports {@link
     * Outcome.TypeRedefined} via {@link #declareOutcome} instead, which also carries whatever
     * facts had to be retracted first - {@code Outcome.Replaced} is never constructed with
     * {@code SnippetKind.DECLARE}.
     */
    private Outcome ruleOutcome(SnippetStore.InstallResult install, String definedName,
            @Nullable Snippet previousActive) {
        return Optional.ofNullable(previousActive)
                .map(prev -> (Outcome) new Outcome.Replaced(install.installed().id().value(),
                        prev.id().value(), SnippetKind.RULE, definedName, List.of()))
                .orElseGet(() -> new Outcome.Defined(
                        install.installed().id().value(), SnippetKind.RULE, definedName, List.of()));
    }

    /**
     * @param candidatePath the resource path this submission's own content was built under -
     *         what tells {@link #mapFailure} a given failure belongs to the text just typed,
     *         versus some other, already-active resource
     */
    private Outcome.Rejected rejected(List<RuleBase.BuildFailure> failures, String candidatePath,
            int preambleLineCount, String verbatimSource) {
        List<Outcome.Diagnostic> diagnostics = failures.stream()
                .map(failure -> mapFailure(failure, candidatePath, preambleLineCount, verbatimSource))
                .toList();
        return new Outcome.Rejected(diagnostics);
    }

    /**
     * Post-M8 review S6: every build behind {@link #rejected} is a full, whole-project
     * {@code buildAll()} ({@code RuleBase}'s own class Javadoc) - a redefinition need not touch
     * a sibling resource's own content for a rebuild to report a failure against it (a
     * {@code declare} redefinition that drops a field a rule's own consequence still calls a
     * getter for, say). {@link DiagnosticMapper#map} always assumed a failure belonged to the
     * caller's own {@code candidatePath}/{@code preambleLineCount}/{@code verbatimSource}; when
     * {@code failure.path()} names a different, already-active snippet instead, this maps
     * through {@link DiagnosticMapper#mapAgainstSnippet} against <em>that</em> snippet's own
     * text and preamble policy instead - the same primitive {@code submitGlobal}'s own
     * invalidation batch already uses for the identical reason - so the located line and quoted
     * text belong to whichever definition actually has the problem, and the message says which
     * one that is.
     */
    private Outcome.Diagnostic mapFailure(RuleBase.BuildFailure failure, String candidatePath,
            int preambleLineCount, String verbatimSource) {
        if (!failure.path().equals(candidatePath)) {
            Optional<Snippet> owner = ResourceNamer.idFor(failure.path()).flatMap(snippetStore::byId);
            if (owner.isPresent()) {
                Outcome.Diagnostic located = DiagnosticMapper.mapAgainstSnippet(
                        failure, preambleLineCountFor(owner.get().kind()), owner.get());
                String prefixed = "in " + owner.get().kind().label() + " \"" + owner.get().definedName()
                        + "\" (snippet " + owner.get().id().value() + "): " + located.message();
                return new Outcome.Diagnostic(located.snippetId(), prefixed, located.line(),
                        located.column(), located.sourceLine());
            }
        }
        return DiagnosticMapper.map(failure, preambleLineCount, verbatimSource);
    }

    /** The preamble policy {@link #declarePreamble}/{@link #rulePreamble} already apply, by kind. */
    private int preambleLineCountFor(SnippetKind kind) {
        return switch (kind) {
            case DECLARE, FUNCTION, IMPORT, GLOBAL -> declarePreamble().lineCount();
            case RULE, QUERY -> rulePreamble().lineCount();
        };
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
     * The quoted form only - a bare, unquoted rule name is not handled. An empty quoted name
     * ({@code rule ""} compiles, naming the rule {@code ""}) is treated the same as no name at
     * all - neither is a name any tooling could later resolve or display.
     */
    private static Optional<String> ruleName(String verbatimSource) {
        Matcher matcher = RULE_NAME.matcher(verbatimSource);
        if (!matcher.find() || matcher.group(1).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(matcher.group(1));
    }

    /**
     * Rewrites the buffer's own leading {@code rule} keyword to carry a generated name - DRL
     * rejects a rule with no name token at all, so one must be supplied before the resource
     * ever reaches the compiler. {@code verbatimSource} is guaranteed to start with
     * {@code rule} - {@link InputClassifier} would not have classified it {@code RULE}
     * otherwise - so the leading match always succeeds.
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
     * A declare resource's preamble: the package line alone, never rebuilt once written. A
     * declared type's field resolves a simple name from an import in any resource, so there is
     * nothing to snapshot. Kept as its own call site, never shared with {@link #rulePreamble},
     * so the two policies can diverge whenever something gives them reason to.
     */
    private PreambleBuilder.Preamble declarePreamble() {
        return PreambleBuilder.build(List.of(), List.of());
    }

    /**
     * A rule resource's preamble: every active global, rebuilt whenever one changes, since a
     * rule can see a global only in its own resource. Imports are <em>not</em> here - a rule
     * resolves an import from any resource in the session, not only its own. This method's
     * value was identical to {@link #declarePreamble}'s only because {@link
     * #activeGlobalDeclarations()} was empty before any global existed, never because the two
     * shared a policy - kept as its own call site precisely so the two could diverge without
     * revisiting that one. Called by {@code submitRule}/{@code submitQuery}, and by
     * {@code submitGlobal}'s own invalidation batch for every resource it rewrites.
     */
    public PreambleBuilder.Preamble rulePreamble() {
        return PreambleBuilder.build(List.of(), activeGlobalDeclarations());
    }
}
