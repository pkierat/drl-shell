package dev.kierat.drlshell;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.command.ClasspathCommand;
import dev.kierat.drlshell.command.CommandAvailability;
import dev.kierat.drlshell.command.CommandRegistry;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.command.WatchBlockRunner;
import dev.kierat.drlshell.definitions.DiagnosticMapper;
import dev.kierat.drlshell.memory.QuerySignature;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.LocalEngine;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.DeclaredFactCapture;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactHandleRegistry;
import dev.kierat.drlshell.memory.TypeFit;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.TypeDescriptor;
import dev.kierat.drlshell.spi.EngineCancelledException;
import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.EngineStaleReferenceException;
import dev.kierat.drlshell.spi.EngineUnavailableException;
import dev.kierat.drlshell.spi.IncompatibleEngineException;

/**
 * The single entry point of the shell's core, and the test seam this project is built around.
 * Feed it one line, or one whole snippet, at a time; it returns the resulting {@link Outcome}
 * once a complete definition or command has been submitted, and nothing while a multi-line
 * snippet is still being buffered.
 *
 * <p>Composes classification, buffering while incomplete, then on completion resolves a resource
 * path, assembles its content, submits it under the rule base's two-phase commit, records
 * success in the snippet store, and maps any failure to a located diagnostic. Every branch
 * returns an outcome; none throws for user input - a construct this shell does not support
 * becomes a warning, never an exception.
 *
 * <p>Every construct kind reaches the rule base, and {@link #submit}'s own {@code switch} is
 * exhaustive over the enum: a new kind cannot compile without a case here.
 *
 * <p><b>{@link #execute} carries a backstop, {@link Outcome.InternalError}.</b> Every throw site
 * reachable from it is still expected to carry its own argument for why it cannot fire - the
 * backstop is not a license to stop making that argument for a new one. It exists because every
 * argument made so far has been sound right up until the day it was not, and on that day the
 * alternative is not a slightly wrong answer, it is the whole session: every definition and every
 * fact, gone with the process. Five raw throwables have escaped this method in a shipped release.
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

    // A package declaration (what /save always writes first) is installed as a wildcard import
    // of that package, never as the resource's package - every resource this shell builds
    // carries the fixed internal package `shell`. The import is what lets a loaded file name
    // the classes of its own package without importing them, as it could in its own project.
    // Same anchored-line shape as IMPORT_STATEMENT, trailing ';' optional for the same reason.
    private static final Pattern PACKAGE_STATEMENT = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;?\\s*$");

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
    // Shell-wide, not session-wide - hoisted out to ShellContext so a
    // registry holding several Shells can hand every one of them the same instance.
    // See that class's own Javadoc for why these four fields and no others.
    private final ShellContext context;
    // Not final: every other collaborator in this class can be built once, but the rule base
    // must be replaceable or /reset cannot exist. Read through ruleBase(), never captured -
    // see newRuleBase and replaceRuleBase. Null exactly for an attached session -
    // Shell gains no rule base at all rather than one nobody addresses (disposal duties
    // attached to a KieSession this shell would then own for nothing). Every
    // local constructor sets this explicitly, in its own body, rather than a field initializer -
    // a field initializer cannot answer "which kind of session is this" per constructor.
    private @Nullable RuleBase ruleBase;
    // Empty/empty (CommandAvailability.ModeContext.NONE) for every local session - the mode
    // is data on the attachment, never on Shell in general, and this default is what keeps
    // a local session's refusal wording exactly as it was before this field existed.
    private CommandAvailability.ModeContext modeContext = CommandAvailability.ModeContext.NONE;
    // Completion's own cached copy of a remote engine's declared types,
    // for an attached session only - a local session's completion keeps reading
    // ruleBaseInspector() live, unaffected by this field, which stays empty for it. Populated
    // once, by refreshCompletionSnapshot(), never by ShellCompleter itself calling Engine.types()
    // - "completion never makes a round trip" is what that split enforces structurally: nothing
    // in the completion path can reach the engine at all, attached or not.
    private List<TypeDescriptor> completionTypesSnapshot = List.of();
    private final SnippetBuffer buffer = new SnippetBuffer();
    // A pending confirmation is a second SnippetBuffer-shaped pause, not a blocking read:
    // Shell.execute stays a pure function of one line either way. Holds the deferred action
    // a confirming command (DropCommand) supplied at the point it asked - the one place in
    // this project a "command" is data rather than executable code. null when nothing is
    // pending, rather than Optional.empty() - a field, never wrapped for its own sake; every
    // caller sees Optional only at the method boundaries that already returned one.
    private @Nullable Supplier<Outcome> pendingConfirmation = null;
    // A third SnippetBuffer-shaped pause, the mirror image of buffer - it
    // accepts only /command lines and refuses DRL, where buffer accepts DRL and refuses
    // /command lines. A field of Shell, like buffer and pendingConfirmation, never
    // ShellContext - CLAUDE.md's own session-layer rule names exactly this hazard.
    private @Nullable WatchBlock watchBlock = null;
    private final FactCodec factCodec = new FactCodec(name -> ruleBase().factType(name),
            () -> ruleBase().declaredTypeClassLoader(), this::activeImportedTypeNames);
    private final FactHandleRegistry factHandleRegistry = new FactHandleRegistry();
    private final CommandRegistry commandRegistry;
    // Promoted from a constructor-local variable so ruleBaseInspector() (ShellCompleter's own
    // seam - a JLine-aware class outside this one) reads the identical instance the
    // constructor already wires into ClasspathCommand/RulesCommand/TypesCommand, rather than a
    // second one built fresh against the same Supplier<Optional<KiePackage>>.
    private final RuleBaseInspector ruleBaseInspector;
    // Same construction discipline as ruleBaseInspector just above, and for the identical
    // reason: LocalEngine takes factCodec/factHandleRegistry/ruleBaseInspector by reference
    // - a second, independent set inside it would fork the $N id space the moment a
    // flipped command inserted a fact through it - so it cannot be built until all three exist.
    private final Engine engine;
    // "Facts have changed since the last /fire" - a shell-level flag, deliberately not an engine
    // query. Reaching into the engine's internal agenda would work technically and is rejected
    // for the reason the completer's own pending-work signal rejected it: an approximate signal
    // is not worth an internal dependency. Updated centrally in execute(), never per command.
    private boolean factsChangedSincePriorFire = false;

    public Shell() {
        this(new ShellContext());
    }

    /**
     * The constructor a caller handing several {@link Shell}s the same shell-wide state uses
     * (a {@code SessionRegistry}) - {@link #Shell()} is sugar for {@code
     * this(new ShellContext())}, which is what keeps a single-session shell's behavior
     * unaffected by this constructor's existence.
     */
    public Shell(ShellContext context) {
        this.context = context;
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
        // (`shell::ruleBase`) or an engine reference (`shell::engine`) resolved afresh on every
        // call, so that replacing the holder replaces what every command addresses. A *bound*
        // method reference on the rule base itself (ruleBase::kiePackage) would be no better
        // than a value: it fixes the receiver here, at construction. Only a plain value
        // collaborator that is never replaced - FactCodec, SnippetStore, RuleBaseInspector - is
        // read once, directly, via its own accessor.
        this.ruleBase = newRuleBase();
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
        this.engine = new GuardedEngine(
                new LocalEngine(this::ruleBase, factCodec, factHandleRegistry, ruleBaseInspector));
        this.commandRegistry = new CommandRegistry(this);
    }

    /** Test seam: inject a registry pre-populated with test doubles. */
    Shell(CommandRegistry commandRegistry) {
        this.context = new ShellContext();
        this.ruleBase = newRuleBase();
        this.commandRegistry = commandRegistry;
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
        this.engine = new GuardedEngine(
                new LocalEngine(this::ruleBase, factCodec, factHandleRegistry, ruleBaseInspector));
    }

    /**
     * Test seam: a registry of test doubles dispatched against a caller-supplied
     * {@link Engine} rather than {@link LocalEngine} - the capability gate's
     * {@link CommandAvailability.Result.UnsupportedPrimitives} arm has no other way to be driven
     * before a real {@code Connector} exists. Still builds a real local rule base, so
     * {@link #hasLocalContent()} answers {@code true} - only {@link ShellCommand#requires()}
     * gating is reachable through this seam, never {@link ShellCommand#needsLocalContent()}'s.
     */
    Shell(CommandRegistry commandRegistry, Engine engineOverride) {
        this.context = new ShellContext();
        this.ruleBase = newRuleBase();
        this.commandRegistry = commandRegistry;
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
        this.engine = new GuardedEngine(engineOverride);
    }

    /**
     * Test seam: the real 23 registered commands - {@code HelpCommand} among them -
     * dispatched against a caller-supplied {@link Engine} rather than {@link LocalEngine}, so
     * {@code /help}'s own marking can be exercised against a restrictive engine before a real
     * {@code Connector} exists, with local content still present. Mirrors
     * {@link #Shell(ShellContext)}'s own construction order exactly, substituting only the
     * engine.
     */
    Shell(Engine engineOverride) {
        this.context = new ShellContext();
        this.ruleBase = newRuleBase();
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
        this.engine = new GuardedEngine(engineOverride);
        this.commandRegistry = new CommandRegistry(this);
    }

    /**
     * An attached session: a session {@code SessionRegistry.attach} mints - a {@link Shell}
     * with an {@link Engine} and <em>no</em> rule base of its own ({@link #ruleBase} stays
     * {@code null}). {@link #ruleBase()} throws if anything ever reaches it; {@link
     * #hasLocalContent()} answers {@code false}; {@link #submit} refuses every bare DRL
     * construct before touching the null field. Nothing above this constructor may special-case
     * "attached" - {@link CommandAvailability}'s gate is what keeps every one of the ten
     * local-content commands from ever calling in.
     *
     * <p><b>Corrected by a code review.</b> This once said that everything
     * else - the eight SPI commands, {@code /help}, {@code /history}, {@code /!}, {@code /set} -
     * "works exactly as it does on a local session, addressing {@link #engine} the identical
     * way". That was not true of four of them: {@code /insert} constructed its value through a
     * {@link dev.kierat.drlshell.memory.FactCodec} bound to this field, and
     * {@code /delete}/{@code /update}'s {@code <pattern>} and {@code --all} forms resolved
     * through {@code PatternAddress}, which takes a {@code RuleBase} - so each reached {@link
     * #ruleBase()} and answered {@code Outcome.InternalError}. They now degrade instead:
     * a pattern is matched by this shell over {@code Engine#facts}, and a
     * value is constructed by {@code Engine#insert}. A command declaring only SPI primitives may
     * not read local content on <em>any</em> of its branches - the gate cannot see a branch.
     */
    Shell(ShellContext context, Engine engineOverride) {
        this(context, engineOverride, CommandAvailability.ModeContext.NONE);
    }

    /**
     * An attached session, with its mode: {@code modeContext} is what {@link
     * CommandAvailability#reasonFor(CommandAvailability.Result, CommandAvailability.ModeContext)}
     * needs to word a read-only refusal as "reconnect in read-write" rather than a bare
     * "unsupported" - {@code SessionRegistry.attach} is the real caller; the two-argument form
     * above is sugar for a mode-less attachment, used by tests that predate modes and by any future
     * caller that genuinely has no mode to report.
     */
    Shell(ShellContext context, Engine engineOverride, CommandAvailability.ModeContext modeContext) {
        this.context = context;
        this.ruleBaseInspector = new RuleBaseInspector(() -> ruleBase().kiePackage());
        // Found by a code review: an attached session's $N ids are the engine's own, so the
        // generation each was seen under arrives with the snapshot and is kept here - otherwise
        // every FactRef this shell builds for a typed $N reads engineGeneration() fresh, always
        // looks current, and a restarted service answers "no such fact" where it must answer
        // "belongs to a session that no longer exists". A local session passes
        // no observer: FactHandleRegistry.assign already records that, and a read must not
        // overwrite it (stale-id detection relies on the generation assign recorded).
        this.engine = new GuardedEngine(engineOverride, factHandleRegistry::rememberGeneration);
        this.commandRegistry = new CommandRegistry(this);
        this.modeContext = modeContext;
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

    /**
     * The local engine, as an {@link Engine} - what the commands moved onto the SPI
     * address instead of {@link #ruleBase()}/{@link
     * #factCodec()}/{@link #factHandleRegistry()} directly. One instance for this shell's whole
     * lifetime, backed by {@link #ruleBase()} through a {@code Supplier} so it keeps addressing
     * whichever {@code RuleBase} is currently live across a {@code /reset} or a {@code /classpath
     * remove} generation replacement, exactly as every other {@code RuleBase}-dependent
     * collaborator here already does.
     */
    public Engine engine() {
        return engine;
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

    /**
     * The session classpath as {@code /classpath} itself lists it, for {@code ShellCompleter} -
     * which must be able to offer exactly the entries {@code /classpath remove} would accept,
     * and cannot reach {@link #sessionClassLoader()}'s {@code ClassLoader} for that. Read-only,
     * like every other accessor the completer uses: completion never mutates the session.
     */
    public List<String> classpathEntries() {
        return ruleBase().classLoader().entries();
    }

    /**
     * The connectors discovered at startup, for {@code
     * ShellCompleter}'s own {@code --connector} value completion - reads {@link ShellContext}'s
     * own registry rather than a second copy, and never attaches to anything, the same "read
     * what is already known" discipline {@link #completionTypesSnapshot()} already established.
     */
    List<dev.kierat.drlshell.spi.Connector> connectors() {
        return context.connectors();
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
        return context.editorInvoker();
    }

    /**
     * {@code DrlShell.runInteractive}'s own call, once, after it has a real {@code Terminal}
     * to build a {@code TerminalEditorInvoker} from - the same "primed once, from outside
     * {@code /set}'s own plumbing" shape {@link #primeTableMaxWidth} already established for a
     * different piece of terminal-derived state. Never called by {@code ScriptDriver} or by
     * startup-option composition, so {@code /edit} keeps degrading cleanly in both.
     */
    void enableInteractiveEditing(EditorInvoker invoker) {
        context.enableInteractiveEditing(invoker);
    }

    /** {@code DrlShell.runInteractive}'s own call, mirroring {@link #enableInteractiveEditing} exactly. */
    void enableWaitAnnouncements(WaitAnnouncer announcer) {
        context.enableWaitAnnouncements(announcer);
    }

    /**
     * Shows an author a wait is starting - a no-op wherever {@link
     * #enableWaitAnnouncements} was never called (a script, or startup composition), the
     * identical degradation {@link #editorInvoker()} already has. {@code command.Waits} is the
     * one caller, reached through this public method rather than {@code context} directly, the
     * same seam every other {@code command}-package collaborator reaches {@code Shell} through.
     */
    public void announceWaiting(String message) {
        context.waitAnnouncer().ifPresent(announcer -> announcer.announce(message));
    }

    public Optional<Outcome> execute(String line) {
        Optional<Outcome> result;
        try {
            result = pendingConfirmation != null ? continueConfirmation(line)
                    : watchBlock != null ? continueWatching(line)
                    : buffer.isPending() ? continueBuffering(line)
                    : classifyFresh(line);
        } catch (EngineRefusedException e) {
            // The guarded call site's generic half: GlobalCommand and UpdateCommand
            // already translate this into their own Outcome.Rejected for their specific
            // wording, but every other engine-reading command does not, and an uncaught
            // refusal must never fall through to the generic backstop below and be rendered as
            // an internal error - it is the engine answering, not this shell failing.
            result = Optional.of(Outcome.Rejected.of(e.getMessage(), line.strip()));
        } catch (EngineUnavailableException e) {
            result = Optional.of(new Outcome.EngineUnavailable(e.getMessage()));
        } catch (IncompatibleEngineException e) {
            result = Optional.of(new Outcome.IncompatibleEngine(e.getMessage()));
        } catch (EngineCancelledException e) {
            // The author asked to stop waiting, which is neither the engine refusing nor the
            // service being idle - and must not reach the backstop below and be reported as a
            // shell bug. Rendered as an ordinary rejection: waiting for a service made this
            // reachable - Ctrl-C now calls Shell.haltFiring() -> Engine.cancel() for an attached
            // session, and every interactive attached wait is interruptible by construction.
            result = Optional.of(Outcome.Rejected.of(e.getMessage(), line.strip()));
        } catch (EngineIdleException e) {
            result = Optional.of(new Outcome.EngineIdle(e.getMessage()));
        } catch (EngineStaleReferenceException e) {
            result = Optional.of(new Outcome.StaleReference(e.getMessage()));
        } catch (RuntimeException | StackOverflowError | UnsupportedClassVersionError e) {
            // The backstop for every throw site on this path argued unreachable and, at least
            // once, wrong - see the class Javadoc. Not a license to stop making that argument for
            // a new throw site; see it made at each one still below.
            //
            // A stack overflow is caught alongside runtime exceptions because a DRL function that
            // recurses without a base case is ordinary authoring, and an Error is not an
            // Exception, so it walked past this backstop and ended the process. Deliberately this
            // one Error and not Error generally: a stack overflow is raised at a known boundary
            // and leaves the JVM usable once the stack unwinds, which is not something to assume
            // of an out-of-memory error or a linkage failure in general.
            //
            // A class compiled for a newer Java is the one linkage failure caught here, for the
            // same reason: the JVM refuses it at definition, before anything of the class exists,
            // and nothing is left half-built. RuleBase reports it properly wherever it builds;
            // this is for a class first loaded anywhere else, such as a consequence at fire time.
            result = Optional.of(new Outcome.InternalError(line.strip(), e));
        }
        result.ifPresent(this::updatePendingFlag);
        return result;
    }

    /**
     * The single choke point every {@link #execute} caller passes through - interactive, script,
     * {@code /open}, replay - reusing the same "one recording point" discipline history recording
     * already established, rather than re-deriving the decision per call site.
     *
     * <p>A conservative, presence-only signal: a working-memory mutation sets it, a fully
     * consumed fire clears it, and a rule or query definition alone leaves it unchanged.
     * Extending it to cover "a new rule now matches a pre-existing fact" would fire on every rule
     * definition regardless of whether any live fact could match it - worse noise than the gap it
     * would close.
     *
     * <p><b>A session refresh is a dedicated case, not the default arm.</b> It wraps whatever
     * construct triggered a session replacement, none of which the switch otherwise treats as
     * pending-setting, so falling through left the flag exactly as a fully consumed fire had just
     * left it - even though every carried-over fact is freshly eligible to fire again. The
     * switch's other two wrappers need no case: each already-replayed unit inside an edit
     * submission passed through this method on its own when it was originally executed, and an
     * interrupted fire is built after {@code execute} has already returned, so this method never
     * sees one.
     *
     * <p><b>Both agenda-group fire outcomes are cases too, and deliberately do nothing.</b> They
     * were absent entirely until a review found them, and the reason it went unnoticed is that
     * the default arm's behavior happened to be right. Written out anyway, so a reader can tell
     * "considered and left alone" from "never noticed".
     */
    private void updatePendingFlag(Outcome outcome) {
        switch (outcome) {
            case Outcome.Inserted ignored -> factsChangedSincePriorFire = true;
            case Outcome.InsertedMany ignored -> factsChangedSincePriorFire = true;
            case Outcome.FactReplaced ignored -> factsChangedSincePriorFire = true;
            case Outcome.FactReplacedMany ignored -> factsChangedSincePriorFire = true;
            case Outcome.Retracted ignored -> factsChangedSincePriorFire = true;
            case Outcome.RetractedMany ignored -> factsChangedSincePriorFire = true;
            // Tells a genuine /delete --all or /reset --facts, where working memory really is
            // empty so the marker really can clear, apart from a pattern-scoped /delete --all,
            // where only the matched facts were retracted and an unrelated, still-pending
            // activation elsewhere must not be reported as settled.
            case Outcome.AllRetracted(var ignored, boolean workingMemoryFullyCleared, var ignoredNote) -> {
                if (workingMemoryFullyCleared) {
                    factsChangedSincePriorFire = false;
                }
            }
            case Outcome.SessionReset ignored -> factsChangedSincePriorFire = false;
            case Outcome.RulesFired(var ignored1, var ignored2, boolean limitReached, var ignored3) ->
                    factsChangedSincePriorFire = limitReached;
            case Outcome.FireFailed ignored -> factsChangedSincePriorFire = true;
            case Outcome.WorkingMemoryRefreshed(var inner, int refiredEligibleCount, var ignored) -> {
                if (refiredEligibleCount > 0) {
                    factsChangedSincePriorFire = true;
                } else {
                    updatePendingFlag(inner);
                }
            }
            // Both are cases rather than default arms, and both deliberately leave the flag
            // alone - the distinction is being recorded, not the behavior changed. Unlike an
            // unbounded fire, a grouped fire never drains the whole agenda by construction: it
            // stops the instant its own group empties, so it cannot conclude that nothing is
            // pending. It can leave the marker set over an agenda that is in fact empty, which
            // over-reports a hint - the safe direction. Asking the engine would answer it
            // exactly and is deliberately not done: this flag's own field comment rejects engine
            // queries, and reversing that is a story's decision, not a review's.
            case Outcome.AgendaGroupFired ignored -> { }
            case Outcome.AgendaGroupFireFailed ignored -> { }
            default -> { /* every other Outcome leaves the flag unchanged, see method Javadoc */ }
        }
    }

    /**
     * Called once by script mode before its first line, and by the startup path before the
     * classpath and DRL options are composed - never by {@code /open} on its own, whose
     * mid-session behavior is unaffected. Once set, a command that would otherwise pause on a
     * confirmation is refused outright instead - the same predicate the wait settings
     * read for "nobody is present to interrupt an unbounded wait." Public rather than
     * package-private so an acceptance fixture outside this package can simulate script mode's
     * own "nobody is present" condition without standing up a real {@code ScriptDriver}.
     */
    public void disableConfirmations() {
        context.disableConfirmations();
    }

    /**
     * Reverses {@link #disableConfirmations()} - called once, after startup composition has run
     * with confirmations disabled and an interactive session is about to begin, where a
     * confirmation must resolve on the next <em>typed</em> line. Never called by script mode,
     * whose disablement must last the whole run.
     */
    public void enableConfirmations() {
        context.enableConfirmations();
    }

    /**
     * What {@code HistoryCommand}/{@code BangCommand} replay a history entry's text through -
     * {@code SessionRouter.execute} once one is wired over this shell's registry (so a replayed
     * {@code --session}-addressed entry is re-addressed, not misread as an ordinary argument
     * string), this shell's own {@link #execute} otherwise. Read fresh on every replay, never
     * cached in the command - the same discipline {@link #editorInvoker()} already established,
     * since a session's commands are built before any router exists to wire one in.
     */
    public Function<String, Optional<Outcome>> replayExecutor() {
        return context.replayExecutor(this::execute);
    }

    /**
     * Registers the action a confirming command (e.g. {@code DropCommand}) will run once the
     * pending question is answered "yes" - a callback resolved by the very next call to
     * {@link #execute}, never blocking this one.
     */
    public void requestConfirmation(Supplier<Outcome> onConfirmed) {
        pendingConfirmation = onConfirmed;
    }

    /**
     * The live rule base - the one holder that is replaceable. Every collaborator that needs a
     * rule base reaches it through this method, never through the field: a reference captured
     * at construction would go on addressing whichever rule base happened to be live at that
     * moment.
     *
     * <p>Stays public although every command that could was moved onto {@link #engine}
     * instead: {@code ClasspathCommand}, {@code DropCommand}, {@code QueryCommand} and {@code
     * EvalCommand} are deliberately outside that plan's own nine, and still address {@code
     * RuleBase} directly for reasons the SPI's own primitive set does not yet cover - classpath
     * probing, a snippet's raw removal, the DRL parser {@code QueryRunner} still owns below the
     * boundary. {@code RuleBase} is this project's own class, never {@code org.kie}/{@code
     * org.drools}, so keeping this accessor public costs {@code ImportGuardTest} nothing -
     * unlike {@code session()} and {@code factType(String)}, both gone rather than kept, since
     * every caller that used either reaches the identical value through {@code ruleBase()} now.
     *
     * <p><b>Throws for an attached session.</b> Every one of the four
     * callers named above declares {@link ShellCommand#needsLocalContent()} {@code true}, so
     * {@link CommandAvailability}'s gate refuses them above dispatch before this is ever reached
     * on a session with none - reaching this exception is that gate having failed, not an
     * ordinary, expected outcome the way an unsupported {@link Engine} primitive is.
     */
    public RuleBase ruleBase() {
        if (ruleBase == null) {
            throw new IllegalStateException("this session has no rule base of its own - it is "
                    + "attached to an engine this shell does not own, and the capability check "
                    + "should have refused whatever reached this before it got here");
        }
        return ruleBase;
    }

    /**
     * Halts whatever fire is in progress, from another thread - {@code InteractiveDriver}'s own
     * Ctrl-C handler is the only caller, and the reason {@code session()} is gone rather than
     * kept as a general-purpose accessor: this one operation is all any caller outside this
     * class still needs from the live session directly. Harmless when nothing is firing - the
     * engine's own halt on an idle session does not linger into a later, unrelated fire.
     *
     * <p>For an attached session, routes to {@link Engine#cancel()} instead -
     * whatever this engine is currently waiting on this shell's behalf gives up, the same way a
     * local halt gives up on a fire in progress. Harmless either way when nothing is happening,
     * since both {@link Engine#cancel()}'s own default and a halt on an idle session decline
     * silently.
     */
    public void haltFiring() {
        if (ruleBase == null) {
            engine.cancel();
            return;
        }
        ruleBase.session().halt();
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
     * Whether a multi-line snippet is being buffered, or a confirmation is pending - lets a
     * driver switch its prompt. The two states can never coexist: a pending confirmation is
     * checked first by {@link #execute}, and a pending snippet already refuses every
     * {@code /}-command, so a confirming command is never even reached while one is buffering.
     */
    public boolean isPending() {
        return buffer.isPending() || pendingConfirmation != null || watchBlock != null;
    }

    /**
     * Every complete input unit recorded so far, for {@code HistoryCommand}/{@code BangCommand}
     * (via {@code this::historyEntries}, the same bound-reference pattern every other command
     * reaching a {@code Shell} capability already uses) and for {@code InteractiveDriver}'s own
     * mirroring into JLine's history - exposed rather than {@link HistoryStore} itself, so
     * neither caller can reach past the read-only view.
     */
    public List<HistoryStore.Entry> historyEntries() {
        return context.historyStore().entries();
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
     * once the new one exists, means a replay failure leaves the live session as the one still
     * working, rather than the shell holding a disposed rule base while finding out.
     *
     * <p>An entry that can no longer be replayed - deleted from disk, or made unreadable, since
     * it was added - is checked for and skipped before {@code append} ever sees it, and
     * returned so {@link #resetSession()} can report it; it is never a reason to fail the swap,
     * since {@code /reset} is this project's own documented recovery path for a broken
     * classpath and a reset that can itself fail leaves no route back at all.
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
     *
     * @return every classpath entry skipped because it could no longer be replayed, in
     *     classpath order; empty when every entry replayed cleanly
     */
    List<Outcome.DroppedClasspathEntry> replaceRuleBase() {
        List<String> classpath = ruleBase.classLoader().entries();
        RuleBase fresh = newRuleBase();
        List<Outcome.DroppedClasspathEntry> dropped = new ArrayList<>();
        try {
            for (String entry : classpath) {
                Path path = Path.of(entry);
                if (!Files.exists(path)) {
                    dropped.add(new Outcome.DroppedClasspathEntry(entry, "no longer exists"));
                } else if (!Files.isReadable(path)) {
                    dropped.add(new Outcome.DroppedClasspathEntry(entry, "no longer readable"));
                } else {
                    fresh.classLoader().append(path);
                }
            }
        } catch (RuntimeException e) {
            // The check above owns the vanished/unreadable case; this backstops what it does
            // not cover - SessionClassLoader.append's own throw for a malformed URL. fresh is a
            // live KieSession and an open URLClassLoader that nothing else will ever reach once
            // this method returns; leaving it unclosed leaks both. The live session
            // (this.ruleBase) is untouched above, so it stays the one still working, exactly as
            // this method's own class Javadoc promises.
            fresh.close();
            throw e;
        }
        ruleBase.close();
        ruleBase = fresh;
        return dropped;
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
        List<Outcome.DroppedClasspathEntry> dropped = replaceRuleBase();
        snippetStore.reset();
        factHandleRegistry.reset();
        return new Outcome.SessionReset(dropped);
    }

    /**
     * Adds several classpath entries as one batch - one candidate build, one outcome, all or
     * nothing - for startup composition, where {@code --classpath} can carry many. Not reachable
     * by typing: {@code /classpath add} takes one path and keeps its own single-entry path.
     * Reaches {@code ClasspathCommand} directly rather than through {@link #execute} because a
     * line of text has no spelling for several paths (a path may itself contain a space or a
     * colon), and the one caller is startup, which holds this shell and no typed line.
     */
    public Outcome addClasspathEntries(List<Path> entries) {
        return ((ClasspathCommand) commandRegistry.find("classpath").orElseThrow()).addAll(entries);
    }

    /**
     * {@code /classpath remove <path>}: replaces the current rule-base generation with one built
     * on the same resources and a classpath that no longer carries {@code entry}.
     *
     * <p><b>A removal is a generation replacement, never a subtraction.</b>
     * {@code SessionClassLoader} is append-only within a generation, so there is nothing to
     * take out of the live loader; what happens instead is
     * {@link RuleBase#rebuiltOn}, replaying every resource under its own path so that every
     * snippet id still addresses what it addressed - {@code SnippetStore} is deliberately not
     * touched here.
     *
     * <p>The costs are read by the caller <em>before</em> this runs, never after (a fact's
     * fields become unreadable once its type is gone, and here every declared type's class is
     * regenerated at once). What this method itself must repair is {@link FactHandleRegistry}:
     * the old session is discarded, and a handle from a discarded session answers {@code null}
     * and throws a raw {@code NullPointerException} out of {@code drools-core} when deleted, so
     * fact ids restart at {@code $1} - which the caller reports rather than leaving to be
     * discovered.
     *
     * <p>The old rule base is closed rather than dropped, for the reason {@link
     * #replaceRuleBase()} closes its own: a merely-dropped session goes on accepting inserts and
     * reporting counts, silently, while a disposed one fails at once.
     *
     * @return {@code true} when the swap happened; {@code false} when the replay would not
     *     build, in which case nothing was touched and the live session is still the one that
     *     works. The caller proves the narrower classpath harmless first, so a {@code false}
     *     here is a backstop rather than an expected path.
     */
    public boolean removeClasspathEntry(Path entry) {
        Path resolved = entry.toAbsolutePath().normalize();
        List<Path> remaining = ruleBase.classLoader().entries().stream()
                .map(Path::of)
                .filter(present -> !present.equals(resolved))
                .toList();

        Optional<RuleBase> rebuilt = RuleBase.rebuiltOn(ruleBase, remaining);
        if (rebuilt.isEmpty()) {
            return false;
        }
        ruleBase.close();
        ruleBase = rebuilt.get();
        factHandleRegistry.reset();
        factsChangedSincePriorFire = false;
        return true;
    }

    /**
     * Every live fact, read and rendered - {@link #factsOfType}'s own read without the type
     * filter, for a caller whose operation costs the whole of working memory rather than one
     * type's worth of it. Reconciles the registry against the live session first, the same
     * discipline every other read here follows.
     */
    public List<Outcome.FactRow> allFactRows() {
        factHandleRegistry.reconcile(ruleBase.session().getFactHandles());
        return factHandleRegistry.entries().stream()
                .filter(entry -> ruleBase.session().getObject(entry.handle()) != null)
                .map(this::toFactRow)
                .toList();
    }

    /**
     * The declared globals that currently hold an assigned value - what a rule-base rebuild
     * costs and a replay cannot carry, since {@code /global} sets a value through
     * {@code KieSession.setGlobal} and only the declaration is a snippet.
     *
     * <p>Cross-checked against {@link SnippetStore} rather than read from the engine alone:
     * {@code KiePackage.getGlobalVariables()} goes on reporting a global whose declaring
     * resource was removed, which is the defect {@code GlobalsCommand},
     * {@code RulesCommand} and {@code GlobalCommand} each had to fix in turn.
     */
    public List<String> globalsHoldingAValue() {
        return snippetStore.activeByKind(SnippetKind.GLOBAL).stream()
                .map(Snippet::definedName)
                .filter(name -> ruleBase.session().getGlobal(name) != null)
                .toList();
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
        int retracted = ruleBase.retractAllFacts();
        factHandleRegistry.reset();
        return new Outcome.AllRetracted(retracted);
    }

    /**
     * The startup seam {@code DrlShell.call()} uses once, after reading the real terminal's
     * width - never reached through {@code /set}'s own {@code Outcome} plumbing, since nothing
     * was typed.
     */
    void primeTableMaxWidth(int width) {
        context.settings().primeTableMaxWidth(width);
    }

    /**
     * The live table width - read fresh on every render ("read through, never capture",
     * applied to a value rather than an object), so a {@code /set table.max-width} typed
     * mid-session reaches the very next line {@link InteractiveDriver} renders.
     */
    int tableMaxWidth() {
        return context.settings().tableMaxWidth();
    }

    /**
     * The package {@code /save} writes, read fresh on every call (the same "read through,
     * never capture" discipline {@link #tableMaxWidth} already establishes) so a
     * {@code /set package} typed mid-session reaches the very next {@code /save}.
     */
    public String packageName() {
        return context.settings().packageName();
    }

    /**
     * Whether {@code /fire}'s own failure report includes the thrown exception's stack trace,
     * read fresh on every render for the identical reason {@link #tableMaxWidth} is.
     */
    boolean stackTraceOnRequest() {
        return context.settings().stackTraceOnRequest();
    }

    /**
     * The standing confirmation policy, read fresh on every call - the same
     * "read through, never capture" discipline {@link #tableMaxWidth} already establishes, so a
     * {@code /set ask} typed mid-session reaches the very next mutating command. {@code
     * ConfirmationGate} is the one place this raw value becomes a {@code Policy}; nothing else
     * parses it.
     */
    public String askPolicy() {
        return context.settings().askPolicy();
    }

    /** The standing {@code --wait} default, read fresh on every call - {@link #askPolicy()}'s own reason. */
    public String waitSetting() {
        return context.settings().waitSetting();
    }

    /**
     * The predicate behind refusing an unbounded wait: whether a human is currently able to answer
     * a Ctrl-C - true once an interactive prompt has been reached and startup commands have
     * finished, false in a script and false during startup composition. {@code Waits} is the one
     * reader outside this class and {@link #refuseIfNonInteractiveConfirmation}.
     */
    public boolean confirmationsDisabled() {
        return context.confirmationsDisabled();
    }

    /**
     * {@code ShellCompleter}'s own read of the settings registry, for
     * {@code /set} name and value completion - package-private, since {@link Settings} itself is.
     */
    Settings settings() {
        return context.settings();
    }

    /** {@code /set} with no argument: every shell setting, current value and default. */
    public Outcome listSettings() {
        Settings settings = context.settings();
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
        Settings settings = context.settings();
        if (!settings.has(name)) {
            return new Outcome.UnknownSetting(name, settings.names());
        }
        // Checked before Settings.set ever stores it - a standing default of
        // "forever" is exactly as unanswerable as a --wait forever on one command, and the same
        // predicate refuses both. Settings itself stays free of this: it validates shape, not
        // who is present to answer a Ctrl-C.
        if (name.equals(Settings.WAIT) && value.strip().equalsIgnoreCase("forever")
                && context.confirmationsDisabled()) {
            return new Outcome.NoOp(
                    "'/set wait forever' is refused - nobody is present to interrupt an unbounded wait here");
        }
        Optional<String> error = settings.set(name, value);
        if (error.isPresent()) {
            return new Outcome.NoOp(error.get());
        }
        return new Outcome.SettingChanged(name, settings.valueOf(name));
    }

    @Override
    public void close() {
        if (ruleBase != null) {
            ruleBase.close();
        }
        engine.close();
    }

    // --------------------------------------------------------------------------- classification

    private Optional<Outcome> classifyFresh(String line) {
        if (isIgnorable(line)) {
            return Optional.empty();
        }
        Matcher packageLine = PACKAGE_STATEMENT.matcher(line.strip());
        if (packageLine.matches()) {
            // Stored as the import it stands for, so /list shows and /save writes an import,
            // not a second package line.
            context.historyStore().record(line);
            return Optional.of(submit(SnippetKind.IMPORT, "import " + packageLine.group(1) + ".*;"));
        }
        return switch (InputClassifier.classify(line)) {
            case InputClassifier.Classification.Command ignored -> {
                if (!line.strip().equals("/cancel")) {
                    context.historyStore().record(line);
                }
                yield Optional.ofNullable(handleCommand(line));
            }
            case InputClassifier.Classification.Complete(var kind) -> {
                context.historyStore().record(line);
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
                context.historyStore().record(line);
                yield Optional.of(new Outcome.NotADefinition(line.strip()));
            }
        };
    }

    /**
     * A blank line, a line comment ({@code //} or {@code #}) or a block comment opener
     * ({@code /*}) - none of them a command or a DRL construct, so none of them worth
     * reporting {@link Outcome.NotADefinition} for. Stated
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
                || stripped.startsWith("/*");
    }

    private Optional<Outcome> continueBuffering(String line) {
        String stripped = line.strip();
        if (stripped.equals("/cancel")) {
            context.historyStore().record(buffer.contents());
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
            context.historyStore().record(line);
            return Optional.ofNullable(handleCommand(line));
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
                context.historyStore().record(contents);
                yield Optional.of(submit(kind, contents));
            }
            // Command and Unknown cannot occur here: the buffer already starts with the
            // recognized leading keyword that put it in Incomplete state, and appending
            // never removes that head. Handled rather than assumed - "execute never throws" -
            // so a change to InputClassifier's rules would degrade, not crash.
            case InputClassifier.Classification.Command ignored -> {
                String contents = buffer.contents();
                buffer.clear();
                context.historyStore().record(contents);
                yield Optional.of(new Outcome.NoOp("could not complete the pending snippet"));
            }
            case InputClassifier.Classification.Unknown ignored -> {
                String contents = buffer.contents();
                buffer.clear();
                context.historyStore().record(contents);
                yield Optional.of(new Outcome.NoOp("could not complete the pending snippet"));
            }
        };
    }

    /**
     * {@code /watch}'s own call, once {@code /watch}'s own {@code
     * execute} has resolved {@code --wait} and confirmed nothing else is pending - structurally
     * guaranteed, since {@link #execute} only ever reaches {@code classifyFresh} (and so a
     * fresh {@code /watch} dispatch) when {@link #watchBlock}, {@link #pendingConfirmation} and
     * {@link #buffer} are all already empty.
     */
    public void startWatchBlock(Duration deadline) {
        watchBlock = new WatchBlock(deadline);
    }

    /**
     * {@link #continueBuffering}'s own mirror image, the watch block's buffer mode: accepts
     * only {@code /command} lines, refusing DRL, blank text and anything else - the exact
     * opposite of what a pending snippet accepts. {@code /cancel} discards the whole block, the
     * identical treatment a pending snippet already gets; {@code /end} closes it, delegating the
     * actual validate-arm-confirm-run sequence to {@link WatchBlockRunner}, which needs nothing
     * from this class beyond what its own public surface already offers.
     */
    private Optional<Outcome> continueWatching(String line) {
        String stripped = line.strip();
        context.historyStore().record(line);
        if (stripped.equals("/cancel")) {
            watchBlock = null;
            return Optional.of(new Outcome.NoOp("Cancelled pending watch block."));
        }
        if (stripped.equals("/end")) {
            WatchBlock block = Objects.requireNonNull(watchBlock);
            watchBlock = null;
            return Optional.of(WatchBlockRunner.of(this).close(block.lines(), block.deadline()));
        }
        if (!stripped.startsWith("/")) {
            return Optional.of(new Outcome.NoOp(
                    "only commands may appear inside a /watch block - '" + stripped + "' does not start with '/'"));
        }
        Optional<String> name = commandName(stripped);
        if (name.isEmpty() || commandRegistry.find(name.get()).isEmpty()) {
            return Optional.of(
                    new Outcome.NoOp("unknown command '" + stripped + "' - only commands may appear inside a /watch block"));
        }
        watchBlock.add(stripped);
        return Optional.empty();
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

    private @Nullable Outcome handleCommand(String line) {
        String stripped = line.strip();
        if (stripped.equals("/cancel")) {
            return null;
        }

        Optional<String> name = commandName(stripped);
        // A bare "/" - nothing followed the slash, so there is no attempted command name to
        // look up or suggest against (the unknown-command handling below needs a name).
        return name.map(s -> commandRegistry.find(s)
                .map(command -> dispatch(command, stripped))
                // Replaces an earlier "is not implemented in this version" fallback, which
                // falsely claimed every unrecognized token named a real, merely-unbuilt
                // command.
                .orElseGet(() -> new Outcome.UnknownCommand(s, commandRegistry.suggest(s)))).orElseGet(() -> new Outcome.NoOp("no command given after '/'"));
    }

    /**
     * The capability gate, the one place it is enforced:
     * a command whose own declarations {@link
     * CommandAvailability} finds unsatisfied against this session's engine never reaches {@link
     * ShellCommand#execute}, so it cannot half-change anything and an unsupported
     * primitive is never called merely to discover it is unsupported. Every command evaluates
     * {@link CommandAvailability.Result.Available} and runs exactly as {@code 1.1.0} did -
     * {@link dev.kierat.drlshell.engine.LocalEngine#supports} answers {@code true}
     * unconditionally and {@link #hasLocalContent()} answers {@code true} until an attached
     * session can answer otherwise, so this is unconditionally a no-op for every session
     * this milestone can build today.
     */
    private Outcome dispatch(ShellCommand command, String stripped) {
        CommandAvailability.Result availability =
                CommandAvailability.evaluate(command, engine, hasLocalContent());
        if (isRunnable(availability)) {
            return refuseIfNonInteractiveConfirmation(command.execute(argumentsOf(stripped)));
        }
        String reason = CommandAvailability.reasonFor(availability, modeContext)
                .orElseThrow(() -> new IllegalStateException("a runnable Result is handled above - unreachable"));
        List<String> availableInstead = commandRegistry.all().stream()
                .filter(other -> !other.name().equals(command.name()))
                .filter(other -> isRunnable(CommandAvailability.evaluate(other, engine, hasLocalContent())))
                .map(ShellCommand::name)
                .sorted()
                .toList();
        return new Outcome.CommandUnavailable(command.name(), reason, availableInstead);
    }

    /**
     * Whether this session has content only a session the shell itself built has - its own
     * {@link RuleBase}, {@link SnippetStore}, session classloader. {@code false} exactly for an
     * attached session ({@link #Shell(ShellContext, Engine)}) - {@link
     * #ruleBase} is the one field that tells the two kinds apart, so this reads it directly
     * rather than keeping a second, independently-set flag that could drift from it.
     */
    public boolean hasLocalContent() {
        return ruleBase != null;
    }

    /**
     * The attachment's mode, as data - empty/empty for a local session. {@code /help}
     * reads this the identical way {@link #dispatch} does, so a command's marking and its actual
     * refusal are worded from the same information rather than two independently-read copies.
     */
    public CommandAvailability.ModeContext modeContext() {
        return modeContext;
    }

    /**
     * The completion cache: every declared type this attachment reported, the one time
     * {@link #refreshCompletionSnapshot()} was called for it. Empty for a local session -
     * {@code ShellCompleter} never reads this when {@link #hasLocalContent()} is {@code true},
     * reading {@code ruleBaseInspector()} live instead, exactly as it always has.
     */
    public List<TypeDescriptor> completionTypesSnapshot() {
        return completionTypesSnapshot;
    }

    /**
     * {@code SessionRouter}'s own call, once, right after a successful {@code /connect} - never
     * {@code ShellCompleter}'s, which is what makes "completion never makes a round trip"
     * true by construction rather than by discipline: nothing in
     * the completion path can reach {@link #engine} at all. A later change to what this
     * attachment declares is not observed until the next explicit refresh - there is no command
     * in this milestone that changes an attached session's own declared types, so no such
     * refresh trigger exists yet either.
     */
    void refreshCompletionSnapshot() {
        // Found by a code review: this runs inside SessionRouter.handleConnect,
        // above Shell.execute and therefore outside every catch that turns an SPI exception into
        // an Outcome - so a service that is idle or unreachable at exactly this moment used to
        // throw EngineIdleException/EngineUnavailableException straight past the router and out
        // of the shell. It is a cache for completion and nothing else: failing to fill it costs
        // the author some Tab candidates, and must never cost them the attachment.
        try {
            completionTypesSnapshot = engine.types();
        } catch (RuntimeException e) {
            completionTypesSnapshot = List.of();
        }
    }

    /**
     * {@code Available} and {@code Reduced} both run - the difference between the two is answered
     * inside the command's own {@link ShellCommand#execute}, which reads {@link
     * #hasLocalContent()} itself to decide how. Only {@code NeedsLocalContent} and
     * {@code UnsupportedPrimitives} are refused above dispatch.
     */
    private static boolean isRunnable(CommandAvailability.Result availability) {
        return availability instanceof CommandAvailability.Result.Available
                || availability instanceof CommandAvailability.Result.Reduced;
    }

    /**
     * If the command just run asked its own pending question - {@code pendingConfirmation} is
     * now present - and {@code context.confirmationsDisabled()} says nobody is there to answer
     * it, clear it immediately and substitute a refusal for whatever the command itself
     * returned, rather than leaving the question pending for the next line to (mis)answer.
     * Reads {@code outcome} structurally, not by asking the command; neither {@code
     * DropCommand} nor {@code SaveCommand} knows this mode exists.
     */
    private Outcome refuseIfNonInteractiveConfirmation(Outcome outcome) {
        if (!context.confirmationsDisabled() || pendingConfirmation == null) {
            return outcome;
        }
        pendingConfirmation = null;
        String question = switch (outcome) {
            case Outcome.ConfirmationRequired confirmationRequired -> confirmationRequired.action();
            case Outcome.OverwriteConfirmationRequired(var path) -> "overwrite " + path;
            default -> "this action";
        };
        // Only a ConfirmationRequired is governed by the ask policy - /save's
        // own OverwriteConfirmationRequired takes --force alone, so --ask=none is not a second
        // way out for it and must not be named as though it were.
        boolean policyDriven = outcome instanceof Outcome.ConfirmationRequired;
        return new Outcome.NonInteractiveConfirmationRefused(question, policyDriven);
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

    /** Everything after the command name, unparsed - there is no argument-parsing framework here. */
    private static String argumentsOf(String stripped) {
        int spaceIndex = stripped.indexOf(' ');
        return spaceIndex == -1 ? "" : stripped.substring(spaceIndex + 1).strip();
    }

    // ------------------------------------------------------------------------------- submission

    private Outcome submit(SnippetKind kind, String verbatimSource) {
        // An attached session has no RuleBase of its own, and the capability gate
        // never runs for a bare DRL
        // construct - classifyFresh routes straight here, never through CommandRegistry. Without
        // this check, every branch below reaches the null ruleBase field directly and this
        // shell's own execute() backstop would report it as an internal error, precisely what
        // an ordinary unsupported operation must never be reported as.
        if (ruleBase == null) {
            return Outcome.Rejected.of("this session is attached to an engine this shell does not "
                    + "own - it has no rule base of its own, so a DRL definition cannot be "
                    + "submitted here", verbatimSource.strip());
        }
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
     * there is no binding to protect. Wildcard imports are exempt for the same reason.
     */
    private Outcome submitImport(String verbatimSource) {
        Matcher matcher = IMPORT_STATEMENT.matcher(verbatimSource.strip());
        if (!matcher.matches()) {
            return Outcome.Rejected.of("cannot read a type name from this import",
                    verbatimSource.strip());
        }
        boolean staticImport = matcher.group(1) != null;
        String fullyQualifiedName = matcher.group(2);
        String simpleName = simpleNameOf(fullyQualifiedName);

        // A wildcard binds no simple name, so two of them never collide: java.util.* and
        // java.io.* both stand, as they do at the top of a .drl file.
        if (!staticImport && !simpleName.equals("*")) {
            Optional<Outcome> refusal = refuseRebinding(simpleName, fullyQualifiedName);
            if (refusal.isPresent()) {
                return refusal.get();
            }
        }

        RuleBase.Preamble preamble = declarePreamble();
        String content = preamble.text() + verbatimSource;

        // Keyed on the full name, not the simple one - see SnippetStore.installImport. For a
        // non-static import the two coincide (any other case was refused above); for a static
        // one they must not, or Math.max and Integer.max would evict each other.
        Optional<Snippet> previousActive = snippetStore.activeImportOf(fullyQualifiedName);
        String path = ruleBase.pathFor(snippetStore.previewNextId());

        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success(var remapped) -> {
                adoptReplacedWorkingMemory(remapped);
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
     * through, what {@code TypesCommand} lists as {@code IMPORTED}, and what {@link FactCodec}
     * puts in scope for a value. Static imports are excluded: they name a member, not a type,
     * and no caller has any use for one.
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
            return Outcome.Rejected.of("cannot find a type name after 'declare'", "");
        }

        RuleBase.Preamble preamble = declarePreamble();
        String content = preamble.text() + verbatimSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(SnippetKind.DECLARE, definedName.get());
        SnippetId candidateId = snippetStore.previewNextId();
        String path = ruleBase.pathFor(candidateId);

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
        // the probe above has already proven the redefinition compiles. The live build can
        // still reject it, since only it promotes and promotion runs the rules' own constraints;
        // then the swept facts are put back into the definitions its compensation restores.
        //
        // A genuine redefinition regenerates every currently declared type's class, not only
        // the one named - RuleBase.replace rebuilds the whole rule base from scratch on every
        // submission - so every declared type is swept here, not only definedName. A brand-new
        // declare (previousActive empty) never triggers this: it is an add, not a replace, and
        // an add never regenerates an existing type.
        Optional<DeclaredFactSweep> sweep = previousActive.map(ignored -> sweepDeclaredFacts());

        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success(var remapped) -> {
                // Before the kept facts are remapped, so they are tagged with the new generation.
                adoptReplacedWorkingMemory(remapped);
                KeptFacts kept = sweep.map(this::keepWhatFits).orElse(KeptFacts.NONE);
                SnippetStore.InstallResult install =
                        snippetStore.installDeclaration(definedName.get(), verbatimSource, path);
                Outcome outcome = declareOutcome(install, definedName.get(), fieldsOf(definedName.get()),
                        previousActive.orElse(null), kept.retracted(), kept.count());
                yield previousActive
                        .map(previous -> refreshedByRedefinition(outcome, previous, verbatimSource, kept.count()))
                        .orElse(outcome);
            }
            case RuleBase.BuildResult.Rejected(var failures) -> {
                Outcome.Rejected rejectedOutcome = rejected(failures, path, preamble.lineCount(), verbatimSource);
                yield sweep.map(swept -> putBackAfterDisagreement(swept, rejectedOutcome, definedName.get()))
                        .orElse(rejectedOutcome);
            }
        };
    }

    /**
     * After a live build rejected what the probe accepted: the build's compensation has restored
     * the previous definitions, so the swept facts are judged against those and put back, by the
     * same rule a successful replace keeps them by. The attempt still re-armed every live fact,
     * as a genuine change to a declaration does, and the restoration is a second one, so working
     * memory is not what it was even when every fact came back: the outcome says so, and is a
     * plain rejection only when working memory is empty and nothing was lost.
     */
    private Outcome putBackAfterDisagreement(DeclaredFactSweep sweep, Outcome.Rejected rejected, String name) {
        KeptFacts kept = keepWhatFits(sweep);
        int live = (int) ruleBase.session().getFactCount();
        if (live == 0 && kept.retracted().isEmpty()) {
            return rejected;
        }
        Outcome failed = new Outcome.TypeRedefinitionFailed(rejected.diagnostics(), name, kept.retracted(),
                kept.count());
        return live == 0
                ? failed
                : new Outcome.WorkingMemoryRefreshed(failed, live,
                        Outcome.WorkingMemoryRefreshed.Reason.REJECTED_REDEFINITION);
    }

    /**
     * Every live fact of every currently declared type, read, rendered and retracted before the
     * replace - a genuine {@code declare} redefinition regenerates every declared type's class,
     * not only the one named (C-14), so every one of them is swept, and a stale handle cannot be
     * retracted after (C-13). Rendered through {@link #factsOfType}, which reconciles first, so
     * whatever does not fit can be listed once the replace has run. Captured through {@link
     * DeclaredFactCapture}, which keeps each id registered so a fact that fits comes back under
     * it. {@code snippetStore.activeByKind(DECLARE)} is read before the replace runs, so it still
     * includes the type currently being redefined - its old snippet is not marked {@code
     * OVERWRITTEN} until {@code installDeclaration} runs, later in this same call.
     */
    private DeclaredFactSweep sweepDeclaredFacts() {
        List<String> declaredNames = snippetStore.activeByKind(SnippetKind.DECLARE).stream()
                .map(Snippet::definedName)
                .toList();
        List<Outcome.FactRow> rows = new ArrayList<>();
        declaredNames.forEach(name -> rows.addAll(factsOfType(name)));

        DeclaredFactCapture capture = DeclaredFactCapture.captureAndRetract(
                ruleBase.session(), factHandleRegistry, factCodec, declaredNames);
        Set<Integer> captured = new HashSet<>();
        capture.facts().forEach(fact -> captured.add(fact.id()));
        // A fact named like a declared type that the capture could not read - one of a class an
        // earlier drop and redeclaration left behind - cannot be rebuilt, so it is retracted and
        // released now, as it always was, and listed with whatever else does not fit.
        retractByIds(rows.stream()
                .map(Outcome.FactRow::handleId)
                .filter(id -> !captured.contains(id))
                .toList());
        return new DeclaredFactSweep(declaredNames, rows, capture);
    }

    /**
     * After a replace, or after a failed one whose compensation restored the previous
     * definitions: rebuilds every captured fact whose type fits the definitions now in force
     * ({@link TypeFit}, judged once per type from the definitions before and after, and from what
     * the facts were seen holding), inserts it into the live session and points its id at the new
     * handle; releases every other captured id. Answers the rows of every fact not kept, in the
     * order they were swept, and how many were kept.
     *
     * <p>No generation is bumped here: the working memory is usually the same one, and a {@code
     * $N} minted before this still addresses it. Bumping would make every id a rule's own
     * consequence had already orphaned read as belonging to a session that no longer exists. When
     * the engine could only promote the redefinition in a fresh container, the working memory is
     * a new one, and {@link #adoptReplacedWorkingMemory} has already advanced the generation.
     */
    private KeptFacts keepWhatFits(DeclaredFactSweep sweep) {
        List<TypeFit.Definition> after = sweep.declaredNames().stream()
                .flatMap(name -> factCodec.definitionOf(name).stream())
                .toList();
        Map<String, TypeFit.Verdict> verdicts =
                TypeFit.of(sweep.capture().definitions(), after, sweep.capture().held());
        Set<String> fitting = new HashSet<>();
        verdicts.forEach((name, verdict) -> {
            if (verdict instanceof TypeFit.Verdict.Fits) {
                fitting.add(name);
            }
        });

        Map<Object, Object> rebuilt = sweep.capture().rebuild(factCodec, fitting);
        List<RuleBase.HandleRemap> remaps = new ArrayList<>();
        Set<Integer> kept = new HashSet<>();
        for (DeclaredFactCapture.CapturedFact fact : sweep.capture().facts()) {
            Object fresh = rebuilt.get(fact.object());
            if (fresh != null) {
                remaps.add(new RuleBase.HandleRemap(fact.handle(), ruleBase.session().insert(fresh)));
                kept.add(fact.id());
            } else {
                factHandleRegistry.release("$" + fact.id());
            }
        }
        factHandleRegistry.remapAfterEngineReplacement(remaps);
        return new KeptFacts(sweep.rows().stream().filter(row -> !kept.contains(row.handleId())).toList(),
                kept.size());
    }

    /**
     * {@code outcome} wrapped in the refresh report whenever the redefinition left any fact
     * eligible to fire again. A genuine change to a declaration re-arms every rule over every live
     * fact (C-27), kept, untouched or of a classpath type; one identical to the declaration in force
     * re-arms nothing itself, and only the facts it kept count, since each was re-inserted. The
     * declaration preamble is the same for every declare, so identical text is identical content.
     */
    private Outcome refreshedByRedefinition(Outcome outcome, Snippet previous, String verbatimSource, int kept) {
        int eligible = previous.verbatimSource().equals(verbatimSource)
                ? kept
                : (int) ruleBase.session().getFactCount();
        return eligible == 0
                ? outcome
                : new Outcome.WorkingMemoryRefreshed(outcome, eligible, Outcome.WorkingMemoryRefreshed.Reason.REDEFINITION);
    }

    /**
     * After a build that replaced the working memory - a rule carrying an agenda group, or a
     * promotion the engine could only complete in a fresh container - points every {@code $N} at
     * the handle its fact has now. A new working memory is a new generation, advanced before the
     * remap, so an id whose fact was already gone reads as stale rather than unknown. Nothing
     * happens for an ordinary build, whose remap is empty.
     */
    public void adoptReplacedWorkingMemory(List<RuleBase.HandleRemap> remapped) {
        if (!remapped.isEmpty()) {
            factHandleRegistry.bumpGeneration();
            factHandleRegistry.remapAfterEngineReplacement(remapped);
        }
    }

    /** What {@link #keepWhatFits} did: the rows of every fact it did not keep, and how many it did. */
    private record KeptFacts(List<Outcome.FactRow> retracted, int count) {
        static final KeptFacts NONE = new KeptFacts(List.of(), 0);
    }

    /** What {@link #sweepDeclaredFacts} read before a replace: the types, the listing, the capture. */
    private record DeclaredFactSweep(List<String> declaredNames, List<Outcome.FactRow> rows,
            DeclaredFactCapture capture) {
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
     * Outcome.TypeRedefined} (carrying whatever {@link #keepWhatFits} did not keep) rather
     * than the generic {@link Outcome.Replaced} {@code submitRule} still uses - the two
     * diverged once a type redefinition needed to report more than a rule's ever does.
     */
    private Outcome declareOutcome(SnippetStore.InstallResult install, String definedName,
            List<Outcome.FieldSpec> fields, @Nullable Snippet previousActive,
            List<Outcome.FactRow> retracted, int kept) {
        return Optional.ofNullable(previousActive)
                .map(prev -> (Outcome) new Outcome.TypeRedefined(install.installed().id().value(),
                        prev.id().value(), definedName, fields, retracted, kept))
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

        RuleBase.Preamble preamble = rulePreamble();
        String content = preamble.text() + contentSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(SnippetKind.RULE, definedName);
        String path = ruleBase.pathFor(candidateId);

        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success(var remapped) -> {
                SnippetStore.InstallResult install =
                        snippetStore.installRule(definedName, verbatimSource, path);
                Outcome outcome = ruleOutcome(install, definedName, previousActive.orElse(null));
                // Non-empty only when this submission carried agenda-group/ruleflow-group and
                // RuleBase replaced the live session for it - every other rule submission's
                // remapped is always empty, so this never fires for the common case. A new
                // working memory is a new generation, advanced before the remap, so an id whose
                // fact was retracted before the swap is reported stale rather than unknown.
                if (!remapped.isEmpty()) {
                    adoptReplacedWorkingMemory(remapped);
                    yield new Outcome.WorkingMemoryRefreshed(outcome, remapped.size(),
                            Outcome.WorkingMemoryRefreshed.Reason.NEW_AGENDA_GROUP);
                }
                yield outcome;
            }
            case RuleBase.BuildResult.Rejected(var failures) -> {
                // This rule resource could have carried agenda-group or ruleflow-group and
                // reached the session-replacing install's failure-path recovery, which re-inserts
                // every fact into a fresh session without going through the success remap.
                // Repaired here, silently, since nothing was accepted to report - a no-op when
                // the list is empty, which it always is unless that exact path just ran.
                factHandleRegistry.remapAfterEngineReplacement(ruleBase.lastRejectionRecoveryRemap());
                yield rejected(failures, path, preamble.lineCount(), verbatimSource);
            }
        };
    }

    /**
     * {@link QuerySignature.Parameter} to {@link Outcome.FieldSpec}: {@code QuerySignature}
     * lives below the SPI boundary now (engine's own {@code memory} package), so it cannot name
     * {@code Outcome} itself - this is the one place a function's or a query's parsed parameter
     * list crosses back into this class's own vocabulary.
     */
    private static List<Outcome.FieldSpec> toFieldSpecs(List<QuerySignature.Parameter> parameters) {
        return parameters.stream().map(p -> new Outcome.FieldSpec(p.name(), p.type())).toList();
    }

    /**
     * A function is cheap in exactly the way an import is, and cheaper still: unlike an import, a
     * function body cannot reference a global under any arrangement. The package-line-only
     * preamble is reused as-is rather than given a third near-identical method, since a
     * function's preamble policy matches a declared type's for a different reason - a declared
     * type is excluded because rewriting it is destructive, a function because it cannot see a
     * global regardless.
     *
     * <p>No pre-emptive duplicate-name check: the active-by-name lookup is used here exactly as
     * {@link #submitRule} uses it, within the function name space, which it shares with a
     * declared type and nothing else. So a second submission of an existing function's name
     * always reaches a replace, never a second add of a live name - the only way the engine's
     * raw, misattributed duplicate-function diagnostic is ever produced.
     */
    private Outcome submitFunction(String verbatimSource) {
        Matcher matcher = FUNCTION_HEADER.matcher(verbatimSource);
        if (!matcher.find()) {
            return Outcome.Rejected.of("cannot read a function signature from this definition",
                    verbatimSource.strip());
        }
        String definedName = matcher.group(1);
        List<Outcome.FieldSpec> parameters = toFieldSpecs(QuerySignature.parseParameterList(matcher.group(2)));

        RuleBase.Preamble preamble = declarePreamble();
        String content = preamble.text() + verbatimSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(SnippetKind.FUNCTION, definedName);
        SnippetId candidateId = snippetStore.previewNextId();
        String path = ruleBase.pathFor(candidateId);

        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success(var remapped) -> {
                adoptReplacedWorkingMemory(remapped);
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
     * A query needs the <em>rule</em> preamble, not the package-line-only one a function gets: a
     * query referencing a global compiles only with the active-globals copy in its own resource,
     * and is rejected identically without it. A global declared elsewhere reaches queries exactly
     * as it reaches rules.
     *
     * <p><b>A named query needs propagation flushed before it is installed, for two independent
     * reasons</b>, and the rule base's own flush - run before every install - supplies both. A
     * fact inserted but never fired over, with a named query installed and nothing flushed, is
     * reported <em>twice</em> in the query's own results, and a rule added afterward matching the
     * same fact then double-fires too. And that same query resource can then never be removed
     * again: dropping it, redefining it, or the rewrite a global declaration performs over every
     * active query all crash with a raw {@code NullPointerException} out of {@code drools-core}.
     *
     * <p>Only the quoted name form is parsed. DRL accepts a bare, unquoted query name too, but
     * that form is not built here.
     */
    private Outcome submitQuery(String verbatimSource) {
        Optional<QuerySignature> signature = QuerySignature.parse(verbatimSource);
        if (signature.isEmpty()) {
            return Outcome.Rejected.of("cannot read a query name from this definition",
                    verbatimSource.strip());
        }
        String definedName = signature.get().definedName();
        List<Outcome.FieldSpec> parameters = toFieldSpecs(signature.get().parameters());

        RuleBase.Preamble preamble = rulePreamble();
        String content = preamble.text() + verbatimSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(SnippetKind.QUERY, definedName);
        SnippetId candidateId = snippetStore.previewNextId();
        String path = ruleBase.pathFor(candidateId);

        RuleBase.BuildResult result = build(path, content, previousActive.orElse(null));

        return switch (result) {
            case RuleBase.BuildResult.Success(var remapped) -> {
                adoptReplacedWorkingMemory(remapped);
                SnippetStore.InstallResult install =
                        snippetStore.installQuery(definedName, verbatimSource, path);
                yield definedOrReplacedOutcome(
                        SnippetKind.QUERY, install, definedName, parameters, previousActive.orElse(null));
            }
            case RuleBase.BuildResult.Rejected(var failures) ->
                    rejected(failures, path, preamble.lineCount(), verbatimSource);
        };
    }

    // ------------------------------------------------------------------ preamble invalidation

    /**
     * One active rule or query resource, paired with the candidate path its rewritten copy will
     * take. The snippet keeps the author's own text unchanged - only the preamble prepended to
     * it, and therefore the resource path, differ.
     */
    private record Rewrite(Snippet snippet, String candidatePath) {}

    /** What {@link #commitRewrites} did: the whole batch, or nothing and the reason why. */
    private sealed interface RewriteCommit {

        /**
         * Every rewrite is live. {@code refiredEligibleCount} is non-zero only where a rewritten
         * rule still carried an agenda group and the rule base replaced the live session for it,
         * re-arming every carried-over fact - which the caller reports as a session refresh.
         */
        record Committed(int refiredEligibleCount) implements RewriteCommit {}

        /** A rewrite was rejected; {@code outcome} is what the caller's own reporter made of it. */
        record Refused(Outcome outcome) implements RewriteCommit {}
    }

    /**
     * A probe-before-mutating candidate overlay under construction: what to remove, what to put
     * in its place, and which existing snippet each candidate path stands in for.
     *
     * <p>That last map is why this is a type rather than three loose locals. A rejected batch's
     * failures name candidate paths that will never be installed, so mapping one back to
     * something the author can look up means mapping it back to <em>this</em>, not to
     * {@code SnippetStore}, which has never heard of the path ({@code DiagnosticMapper
     * .mapAgainstSnippet}'s own reasoning).
     */
    private static final class CandidateBatch {

        private final List<String> pathsToRemove = new ArrayList<>();
        private final Map<String, String> newContentByPath = new LinkedHashMap<>();
        private final Map<SnippetId, Snippet> rewriteTargetsByNewId = new LinkedHashMap<>();

        void remove(String path) {
            pathsToRemove.add(path);
        }

        void put(String candidatePath, String content) {
            newContentByPath.put(candidatePath, content);
        }

        /** Every rewrite in {@code rewrites}, staged under {@code preamble}, in the given order. */
        void addRewrites(List<Rewrite> rewrites, RuleBase.Preamble preamble, RuleBase ruleBase) {
            for (Rewrite rewrite : rewrites) {
                remove(rewrite.snippet().resourcePath());
                put(rewrite.candidatePath(), preamble.text() + rewrite.snippet().verbatimSource());
                rewriteTargetsByNewId.put(
                        ruleBase.snippetIdFor(rewrite.candidatePath()).orElseThrow(), rewrite.snippet());
            }
        }
    }

    /**
     * Every active rule and query, paired with the candidate path its rewritten copy will take -
     * rules first, then queries, ids allocated in the exact order {@link #commitRewrites}
     * installs them.
     *
     * <p>{@code previewNextId()} only peeks, it does not reserve, so the sequence {@code nextId},
     * {@code nextId + 1}, ... is predicted here and then reproduced exactly - safe only because
     * the shell is single-threaded (see {@code SnippetStore}'s own class Javadoc) and nothing
     * else can call an {@code install*} method in between.
     *
     * @param idsReservedFirst how many ids the caller takes for its own resource ahead of the
     *         rewrites - 1 for a {@code global} declaration, which installs a resource of its
     *         own, 0 for a {@code /drop global}, which only removes one
     */
    private List<Rewrite> stageRewrites(int idsReservedFirst) {
        List<Snippet> targets = new ArrayList<>(snippetStore.activeByKind(SnippetKind.RULE));
        targets.addAll(snippetStore.activeByKind(SnippetKind.QUERY));
        int nextValue = snippetStore.previewNextId().value() + idsReservedFirst;
        List<Rewrite> rewrites = new ArrayList<>(targets.size());
        for (Snippet target : targets) {
            rewrites.add(new Rewrite(target, ruleBase.pathFor(new SnippetId(nextValue++))));
        }
        return rewrites;
    }

    /** How many of {@code rewrites} are of {@code kind} - what a caller reports as invalidated. */
    private static int countOf(List<Rewrite> rewrites, SnippetKind kind) {
        return (int) rewrites.stream().filter(rewrite -> rewrite.snippet().kind() == kind).count();
    }

    /**
     * Commits an already-probed batch of rewrites, one resource at a time, stopping at the first
     * rejection - the second half of the probe-before-mutating discipline every caller here
     * follows.
     *
     * <p><b>This loop is the whole reason there is one of it.</b> The two callers each carried
     * their own copy, and the copies drifted three times: the remap after a session replacement
     * was added to one and not the other, so every handle the shell held went stale silently
     * while the fact stayed live under a new handle nothing re-addressed it to; the re-fire
     * accounting was added to one and not the other a milestone later, so the cost was incurred
     * and never disclosed; and the rejection-path recovery had to be applied to both. Every one
     * of those is the shape four review rounds have named: a guard written for one path, and a
     * second path that reaches the same place.
     *
     * <p>The remap is applied <em>inside</em> the loop, not after it, so a second grouped rewrite
     * in the same batch composes correctly on top of the first - handle pairs are by list
     * position within one swap.
     *
     * <p>The rejection-recovery remap is read on every rejection, including a query's, where the
     * previous two copies read it only for a rule. A query never carries an agenda group, so it
     * is always empty there and remapping it is a no-op. Read unconditionally anyway, the same
     * "state what is needed rather than assume it" trade both copies already made for the success
     * path's own remap.
     *
     * @param onRejection the caller's own failure reporter - which one applies is exactly what
     *         differs between a global being declared and one being dropped
     */
    private RewriteCommit commitRewrites(List<Rewrite> rewrites, RuleBase.Preamble preamble,
            Function<List<RuleBase.BuildFailure>, Outcome> onRejection) {
        int refiredEligibleCount = 0;
        for (Rewrite rewrite : rewrites) {
            Snippet target = rewrite.snippet();
            RuleBase.BuildResult built = ruleBase.replace(target.resourcePath(),
                    rewrite.candidatePath(), preamble.text() + target.verbatimSource());
            if (built instanceof RuleBase.BuildResult.Rejected(var failures)) {
                factHandleRegistry.remapAfterEngineReplacement(ruleBase.lastRejectionRecoveryRemap());
                return new RewriteCommit.Refused(onRejection.apply(failures));
            }
            List<RuleBase.HandleRemap> remapped = switch (built) {
                case RuleBase.BuildResult.Success(var pairs) -> pairs;
                // Unreachable: the Rejected case already returned above. List.of() rather than a
                // throw - a graceful fallback for a branch that cannot run, not an assertion
                // this method needs to make.
                case RuleBase.BuildResult.Rejected ignored -> List.of();
            };
            if (!remapped.isEmpty()) {
                adoptReplacedWorkingMemory(remapped);
                refiredEligibleCount += remapped.size();
            }
            snippetStore.reinstall(target, rewrite.candidatePath());
        }
        return new RewriteCommit.Committed(refiredEligibleCount);
    }

    /**
     * A global's own resource is cheap in isolation - a {@code global} line never needs to see
     * another global - but every active rule and query resource carries its own copy of the full
     * global set. So declaring or redefining one means <em>rewriting every one of them</em> under
     * a new preamble, and that rewrite must be proven to compile as a whole batch before any of
     * it, the global's own resource included, touches the live session.
     *
     * <p>Committing sequentially and hoping would leave a dependent's stale preamble behind on
     * any failure partway through, reintroducing the exact "two live resources, conflicting
     * declarations" hazard this probe-first approach exists to close.
     *
     * <p>Redefinition is by name, the same name-space-scoped mechanism the other submissions use.
     * A global's name space is its alone, so nothing else can supersede one, nor it anything
     * else. Never a sticky binding like an import's: a global genuinely can be redefined, even to
     * a different type, as long as nothing that depends on it breaks - which the probe checks
     * rather than this method pre-judging.
     *
     * <p><b>This method used to argue it needed no propagation flush, and the argument was sound
     * for the constraint it named and wrong for the one nobody had measured yet.</b> Rewriting a
     * preamble introduces no new left-hand side, so a never-fired fact cannot be double-matched -
     * true, and it says nothing about the second constraint: the batch below <em>replaces every
     * active query resource</em>, and replacing one means removing the old path. A query
     * installed earlier while inserts were un-propagated is unremovable, so an ordinary global
     * declaration crashed out of {@code drools-core}. Nothing in this method closes that; the
     * flush run before every install does. The re-fire that does happen here is a different,
     * desired phenomenon - an already-fired fact re-matching a rule whose preamble changed -
     * reported below through the invalidation counts.
     */
    private Outcome submitGlobal(String verbatimSource) {
        Matcher matcher = GLOBAL_STATEMENT.matcher(verbatimSource.strip());
        if (!matcher.matches()) {
            return Outcome.Rejected.of("cannot read a type and name from this global declaration",
                    verbatimSource.strip());
        }
        String declaredType = matcher.group(1);
        String definedName = matcher.group(2);
        String normalizedLine = normalizedGlobalLine(verbatimSource);

        Optional<Snippet> previousActive = snippetStore.activeByName(SnippetKind.GLOBAL, definedName);
        RuleBase.Preamble newRulePreamble =
                ruleBase.buildPreamble(List.of(), globalDeclarationsWith(definedName, normalizedLine));

        SnippetId globalId = snippetStore.previewNextId();
        String globalPath = ruleBase.pathFor(globalId);
        String globalContent = declarePreamble().text() + normalizedLine + "\n";
        // The global takes the first id; every rewrite's own candidate path follows it, in the
        // exact order commitRewrites installs them.
        List<Rewrite> rewrites = stageRewrites(1);

        CandidateBatch batch = new CandidateBatch();
        previousActive.ifPresent(prev -> batch.remove(prev.resourcePath()));
        batch.put(globalPath, globalContent);
        batch.addRewrites(rewrites, newRulePreamble, ruleBase);

        Function<List<RuleBase.BuildFailure>, Outcome> onRejection = failures -> rejectedGlobalBatch(
                failures, globalId, batch.rewriteTargetsByNewId, declarePreamble().lineCount(), verbatimSource);

        if (ruleBase.probeMultiReplacement(batch.pathsToRemove, batch.newContentByPath)
                instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return onRejection.apply(failures);
        }

        // The probe above already proved the whole batch compiles together, so the commits below
        // run sequentially on that trust - the same trust a single-resource submission already
        // places in its own probe. Each commit's result is still captured rather than discarded:
        // if the two build phases ever did disagree partway through this sequence, an earlier
        // version of this code would report success regardless, with the snippet store recording
        // an install the rule base never made. This does not restore whatever the loop already
        // committed before the disagreement - that would need the same session-replacement
        // machinery the agenda-group path uses, disproportionate for a trigger no test has ever
        // produced - but it stops silently reporting success over it.
        RuleBase.BuildResult globalBuild = build(globalPath, globalContent, previousActive.orElse(null));
        if (globalBuild instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return onRejection.apply(failures);
        }
        SnippetStore.InstallResult globalInstall =
                snippetStore.installGlobal(definedName, declaredType, verbatimSource, globalPath);

        int rulesInvalidated = countOf(rewrites, SnippetKind.RULE);
        int queriesInvalidated = countOf(rewrites, SnippetKind.QUERY);
        return switch (commitRewrites(rewrites, newRulePreamble, onRejection)) {
            case RewriteCommit.Refused(var refusal) -> refusal;
            case RewriteCommit.Committed(int refiredEligibleCount) -> {
                Outcome outcome = previousActive
                        .map(prev -> (Outcome) new Outcome.GlobalRedeclared(globalInstall.installed().id().value(),
                                prev.id().value(), definedName, declaredType, rulesInvalidated, queriesInvalidated))
                        .orElseGet(() -> new Outcome.GlobalDeclared(globalInstall.installed().id().value(),
                                definedName, declaredType, rulesInvalidated, queriesInvalidated));
                // Non-empty only when this batch rewrote a rule carrying an agenda group and the
                // rule base replaced the live session for it. The session-refresh wrapper is
                // reused rather than given a second, near-identical shape: the cost it reports is
                // identical regardless of which submission triggered the swap.
                yield refiredEligibleCount == 0
                        ? outcome
                        : new Outcome.WorkingMemoryRefreshed(outcome, refiredEligibleCount,
                                Outcome.WorkingMemoryRefreshed.Reason.NEW_AGENDA_GROUP);
            }
        };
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
     * {@code /drop global <name>}: the mirror image of {@link #submitGlobal}'s invalidation batch.
     *
     * <p>The general drop mechanism relies on the rule base's own rejection as its dependency
     * check, which is structurally blind for a global: a rule does not depend on the global's
     * resource, it carries an embedded copy of the declaration in its own preamble, because a
     * rule cannot see a global declared in a sibling resource at all. So removing only the
     * standalone snippet left every dependent still compiling against its own unchanged copy,
     * silently.
     *
     * <p>This rewrites every active rule's and query's preamble to exclude the global, proven as
     * one batch before anything live changes. A dependent whose body still names the global fails
     * that probe, and the compiler's refusal is what gets reported back, by snippet - never a
     * second, independently maintained dependency graph.
     */
    public Outcome dropGlobal(Snippet globalSnippet) {
        String definedName = globalSnippet.definedName();
        RuleBase.Preamble strippedPreamble =
                ruleBase.buildPreamble(List.of(), globalDeclarationsWithout(definedName));

        // A drop installs no resource of its own, so every id goes to a rewrite.
        List<Rewrite> rewrites = stageRewrites(0);

        CandidateBatch batch = new CandidateBatch();
        batch.remove(globalSnippet.resourcePath());
        batch.addRewrites(rewrites, strippedPreamble, ruleBase);

        Function<List<RuleBase.BuildFailure>, Outcome> onRejection = failures ->
                dropGlobalRefused(globalSnippet, failures, batch.rewriteTargetsByNewId);

        if (ruleBase.probeMultiReplacement(batch.pathsToRemove, batch.newContentByPath)
                instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return onRejection.apply(failures);
        }

        RuleBase.BuildResult removeResult = ruleBase.remove(globalSnippet.resourcePath());
        if (removeResult instanceof RuleBase.BuildResult.Rejected(var failures)) {
            return onRejection.apply(failures);
        }
        snippetStore.drop(globalSnippet.id());

        return switch (commitRewrites(rewrites, strippedPreamble, onRejection)) {
            case RewriteCommit.Refused(var refusal) -> refusal;
            case RewriteCommit.Committed(int refiredEligibleCount) -> {
                Outcome outcome = new Outcome.Dropped(
                        globalSnippet.id().value(), SnippetKind.GLOBAL, definedName, List.of());
                // The session-refresh wrapper is reused rather than given a second,
                // near-identical shape: the cost it reports is identical regardless of which
                // submission triggered the swap.
                yield refiredEligibleCount == 0
                        ? outcome
                        : new Outcome.WorkingMemoryRefreshed(outcome, refiredEligibleCount,
                                Outcome.WorkingMemoryRefreshed.Reason.NEW_AGENDA_GROUP);
            }
        };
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
            snippetIdOf(failure)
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
     * Maps every failure from a rejected invalidation batch to a located diagnostic.
     *
     * <p>The global's own new resource maps the ordinary way, since the caller already holds that
     * exact text. A failure against any <em>other</em> candidate path in the batch is against a
     * pre-existing rule or query the author did not just type - and one never installed under
     * that candidate path either, since the whole batch is refused - so it is mapped against the
     * snippet it stands in for, named from the batch rather than derived from the failing path.
     * That attributes which dependent broke using the existing rejection shape, which already
     * covers it once it can name a snippet other than the one just submitted.
     *
     * <p><b>Falls back to the snippet store for a path outside the batch, rather than throwing
     * for it.</b> The whole-project build behind this batch can report a failure against a
     * sibling resource the batch never rewrote at all, whose preamble policy differs - located
     * against that snippet's own text and kind instead of raising an internal invariant
     * violation for a shape the single-resource path already treats as ordinary. A failure naming
     * no snippet at all degrades to an unlocated diagnostic.
     */
    private Outcome.Rejected rejectedGlobalBatch(List<RuleBase.BuildFailure> failures, SnippetId globalId,
            Map<SnippetId, Snippet> rewriteTargetsByNewId, int declarePreambleLineCount, String verbatimSource) {
        List<Outcome.Diagnostic> diagnostics = failures.stream()
                .map(failure -> {
                    Optional<SnippetId> failureId = snippetIdOf(failure);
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
     * Mirrors {@link #ruleOutcome}, generalized to a {@code kind} and a parameter/field list -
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
     * Every build behind a rejection is a full, whole-project build, so a redefinition need not
     * touch a sibling resource's content for the rebuild to report a failure against it - a
     * declared type that drops a field a rule's consequence still calls a getter for, say.
     *
     * <p>The ordinary mapping assumes a failure belongs to the caller's own candidate path,
     * preamble and source text. When the failure names a different, already-active snippet
     * instead, this maps against <em>that</em> snippet's own text and preamble policy - the same
     * primitive the invalidation batch uses for the identical reason - so the located line and
     * quoted text belong to whichever definition actually has the problem, and the message says
     * which one that is.
     */
    private Outcome.Diagnostic mapFailure(RuleBase.BuildFailure failure, String candidatePath,
            int preambleLineCount, String verbatimSource) {
        if (!failure.path().equals(candidatePath)) {
            Optional<Snippet> owner = snippetIdOf(failure).flatMap(snippetStore::byId);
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

    /**
     * {@code failure}'s own snippet id, already resolved by {@code RuleBase} at construction
     * - never {@link RuleBase#snippetIdFor} against {@code failure.path()}
     * again here, now that the failure already carries the answer.
     */
    private static Optional<SnippetId> snippetIdOf(RuleBase.BuildFailure failure) {
        return Optional.ofNullable(failure.snippetId()).map(SnippetId::new);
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
    private RuleBase.Preamble declarePreamble() {
        return ruleBase.buildPreamble(List.of(), List.of());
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
    public RuleBase.Preamble rulePreamble() {
        return ruleBase.buildPreamble(List.of(), activeGlobalDeclarations());
    }
}
