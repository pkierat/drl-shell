package dev.kierat.drlshell.engine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.kie.api.KieServices;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.definition.KiePackage;
import org.kie.api.builder.Message;
import org.kie.api.builder.ReleaseId;
import org.kie.api.builder.Results;
import org.kie.api.definition.type.FactType;
import org.kie.api.event.rule.AfterMatchFiredEvent;
import org.kie.api.event.rule.DefaultAgendaEventListener;
import org.kie.api.event.rule.MatchCancelledEvent;
import org.kie.api.event.rule.MatchCreatedEvent;
import org.kie.api.runtime.KieContainer;
import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;
import org.kie.api.runtime.rule.Match;


/**
 * Owns the {@code KieFileSystem}, {@code KieBuilder}, {@code KieContainer} and the one live
 * {@code KieSession} for a session. Every mutation either succeeds, or reports diagnostics
 * having left the rule base - and the {@code KieFileSystem} itself, not only what is promoted
 * - exactly as it found it.
 *
 * <p>Deliberately knows nothing about {@code Snippet}, {@code SnippetKind}, or preamble
 * policy: callers pass a path and fully-assembled content (package declaration and whatever
 * imports/globals belong in it already prepended, per {@code PreambleBuilder}), and decide
 * for themselves what a declare resource's preamble should contain. This keeps the
 * {@code engine} layer with no dependency on {@code definitions} at all.
 *
 * <h2>The commit protocol</h2>
 *
 * <pre>
 * phase 1   a brand new KieBuilder's buildAll() over the whole KieFileSystem
 *             throws            → reject
 *             returns errors    → reject
 * phase 2   container.updateToVersion(releaseId)
 *             returns errors    → reject
 * </pre>
 *
 * <p><b>Phase one is a fresh, whole-project {@code buildAll()}, not an incremental
 * {@code createFileSet(paths).build()}.</b> Reusing one {@code KieBuilder} across every
 * install and updating it incrementally works for rules and for a declared type whose field
 * <em>count</em> stays the same, but not beyond: redeclaring a type with a different number
 * of fields - through a fresh path, never a same-path rewrite - still fails, with the engine
 * unable to create field accessors because it reuses a stale, incrementally-cached shape of
 * the type by name. This is not about combined versus sequential builds - a fully separate
 * {@code remove()} then {@code add()} reproduces it identically. A fresh {@code KieBuilder}
 * doing a full {@code buildAll()} over the current {@code KieFileSystem} on every attempt does
 * not carry that cache forward, at the cost of a full rebuild - not an incremental one - on
 * every submission. This trades some performance at large snippet counts for correctness.
 *
 * <p><b>Every rejection compensates, not just phase two's.</b> Content written to the
 * {@code KieFileSystem} for a phase-one failure - whether the build threw or merely returned
 * errors - is not automatically withdrawn. Left alone, it is silently reprocessed by the
 * next unrelated build and poisons it, even though nothing was ever promoted.
 * {@link #compensate} therefore runs after every failure, not only phase two's: it restores
 * whatever the {@code KieFileSystem} held before the attempt and rebuilds that restoration,
 * so a subsequent fresh {@code KieBuilder} sees only the restored content, never the bad
 * attempt.
 *
 * <h2>An unresolvable {@code extends} clause</h2>
 *
 * {@code declare X extends Y} for an unresolvable {@code Y} does not return a {@code Message}
 * from either phase - it throws an uncaught {@code NullPointerException} naming neither
 * {@code X}, {@code Y}, nor a line. {@link #checkExtendsClause} is a narrow, regex-based
 * pre-check - not a parser, leaving structure-reading to {@code drools-drl-parser} - that
 * catches exactly this one pattern before the resource ever reaches the builder, so the
 * reported diagnostic names the actual problem. It only recognizes declared types, imported
 * names, and java.lang's default visibility. Phase one's {@code try/catch} remains as defense
 * in depth regardless.
 *
 * <h2>{@code agenda-group}/{@code ruleflow-group} crashes the engine</h2>
 *
 * A cold build with either attribute present works perfectly; the true trigger is a
 * <em>live session attached at update time</em> - {@code EagerPhreakBuilder$Add.insertLiaFacts}
 * walks every attached session's working memory as the rule is added and queues an agenda item
 * into an agenda group the running session's agenda never created, throwing a raw
 * {@code NullPointerException} either at that moment (a matching fact already live) or later, at
 * {@code fireAllRules()} (no fact live yet at add time - a dormant crash, not a deferred safe
 * one, so this can never be detected by attempting the live path and catching a throw: by the
 * time it would throw, the resource is already committed).
 *
 * <p><b>The attribute works, at the cost of a session replacement.</b> {@link
 * #hasAgendaGroupAttribute} - the same narrow, regex-based scan {@link #checkExtendsClause}
 * already established - routes a resource carrying either attribute to {@link
 * #installCarryingAgendaGroup} instead of the ordinary live path. That method proves the
 * candidate clean in a throwaway build first, then disposes the live session, promotes for
 * real (guaranteed clean by the probe), and takes a fresh session from the same container,
 * re-inserting every live fact by the same object reference (a rule-only change never
 * regenerates a declared type) and correlating old and new {@code FactHandle}s <em>by
 * position</em>, never by {@code equals()} - two {@code FactHandle}s from two different
 * sessions can be equal to each other (the same "first fact inserted" shape in both), which
 * would make a naive {@code Map<FactHandle,FactHandle>} keyed by the old handle unsound.
 *
 * <p>Installing a <em>second</em> (or later) agenda-group-carrying rule, or removing one, on
 * a session that already survived the swap once, does <em>not</em> reproduce the crash - the
 * trigger is specific to the transition from zero to one agenda group in the {@code KieBase}.
 * This method does not try to detect that distinction and skip the dance for a "later" group:
 * it always probes-then-swaps whenever the new content carries the attribute, trading a
 * redundant swap on rare later cases for never depending on a narrower rule that has not been
 * stress-tested. The unavoidable cost either way: a session cannot be handed an agenda, so
 * every re-inserted fact is eligible to match and fire again against <em>every</em> rule it
 * had already fired over, not only the grouped one; {@code Shell.submitRule} reports the count
 * through {@code Outcome.WorkingMemoryRefreshed}.
 */
public final class RuleBase implements AutoCloseable {

    // Defense in depth for whatever engine failure pattern the three catch blocks below do
    // not anticipate. Logged at debug so the maintainer has the actual throwable to look at,
    // since the fixed messages those catches return name nothing about the underlying cause.
    private static final Logger LOG = LoggerFactory.getLogger(RuleBase.class);

    private static final String PACKAGE = "shell";
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final Pattern EXTENDS_CLAUSE =
            Pattern.compile("\\bdeclare\\s+\\w+\\s+extends\\s+([\\w.]+)");
    // Attributes appear only in a rule's own header, between "rule" and "when" - a query has
    // no "when" at all, and neither hyphenated word is a legal DRL/Java identifier, so it
    // cannot appear unquoted anywhere else this scan would reach.
    // The JVM's own UnsupportedClassVersionError message: "com/acme/Order has been compiled by a
    // more recent version of the Java Runtime (class file version 69.0), ...".
    private static final Pattern CLASS_VERSION_MESSAGE =
            Pattern.compile("^(\\S+) has been compiled .*\\(class file version (\\d+)\\.\\d+\\)");
    private static final Pattern RULE_HEADER_END = Pattern.compile("\\bwhen\\b");
    private static final Pattern AGENDA_OR_RULEFLOW_GROUP = Pattern.compile("\\b(agenda-group|ruleflow-group)\\b");

    private final KieServices kieServices = KieServices.get();
    private final ReleaseId releaseId;
    private final KieFileSystem fileSystem;
    // Not final either: a promotion the engine cannot complete in place is recovered by a fresh
    // container on the same release (takeFreshContainer). Read through session(), never captured.
    private KieContainer container;
    // Not final. Every other holder in this class is a value that outlives the session (the
    // container, the file system); this one is replaceable, mirroring Shell.ruleBase's own
    // reasoning - a rule carrying agenda-group cannot be installed without replacing it
    // (installCarryingAgendaGroup). Read through session(), never captured.
    private KieSession session;
    private final SessionClassLoader classLoader;
    // Every Match currently pending in `session` - created via matchCreated, removed via
    // matchCancelled or afterMatchFired, entirely through public kie-api events. kie-api's own
    // Agenda/AgendaGroup expose neither a listing nor a count, but an AgendaEventListener
    // attached from session creation onward sees every one as it happens. Reassigned, never
    // merely cleared, whenever session itself is replaced - attachPendingTracker's own job.
    private List<Match> pendingMatches = new ArrayList<>();
    private final Map<String, String> currentContent = new LinkedHashMap<>();
    // Set only by the agenda-group install's failure-path recovery, and cleared at the top of
    // every install call - see lastRejectionRecoveryRemap()'s own Javadoc.
    private List<HandleRemap> lastRejectionRecoveryRemap = List.of();
    // The fully-qualified names of the imports currently in force, so the extends-clause
    // pre-check can resolve `declare X extends Y` for an imported Y. A supplier, not a
    // snapshot, for the same reason RuleBaseInspector takes one: the set changes under this
    // class's feet. Defaults to none so every caller behaves as though nothing is imported.
    private Supplier<List<String>> activeImports = List::of;

    public RuleBase() {
        this.releaseId = kieServices.newReleaseId(
                "dev.kierat.shell", "session-" + SEQUENCE.incrementAndGet(), "1.0.0");
        this.classLoader = new SessionClassLoader(RuleBase.class.getClassLoader());
        this.fileSystem = kieServices.newKieFileSystem();
        this.fileSystem.generateAndWritePomXML(releaseId);
        kieServices.newKieBuilder(fileSystem, classLoader).buildAll();
        this.container = kieServices.newKieContainer(releaseId, classLoader);
        this.session = container.newKieSession();
        attachPendingTracker(this.session);
    }

    /**
     * The replaying constructor behind {@link #rebuiltOn}: the ordinary construction sequence
     * with {@code entries} appended and {@code content} written before the single
     * {@code buildAll()} - one whole-project build, not one per resource. Replaying through
     * {@link #add} would work, since {@code currentContent}'s insertion order is a valid order,
     * but it would run N builds and would make that order a contract nothing else depends on.
     *
     * <p><b>A failed replay throws, and that is the engine's own doing rather than a choice made
     * here:</b> a {@code KieBuilder} whose {@code buildAll()} reported errors
     * installs no {@code KieModule} at all, so the very next line - {@code newKieContainer} -
     * throws {@code RuntimeException("Cannot find KieModule: ...")}. There is no empty container
     * to inspect and no second error channel to read. The classloader opened above is closed on
     * the way out, since nothing else will ever reach it, and {@link #rebuiltOn} turns the throw
     * into an empty answer for its caller.
     */
    private RuleBase(List<Path> entries, Map<String, String> content) {
        this.releaseId = kieServices.newReleaseId(
                "dev.kierat.shell", "session-" + SEQUENCE.incrementAndGet(), "1.0.0");
        this.classLoader = new SessionClassLoader(RuleBase.class.getClassLoader());
        try {
            for (Path entry : entries) {
                classLoader.append(entry);
            }
            this.fileSystem = kieServices.newKieFileSystem();
            this.fileSystem.generateAndWritePomXML(releaseId);
            content.forEach(fileSystem::write);
            this.currentContent.putAll(content);
            withConsoleCaptured(() -> kieServices.newKieBuilder(fileSystem, classLoader).buildAll());
            this.container = kieServices.newKieContainer(releaseId, classLoader);
        } catch (RuntimeException | LinkageError e) {
            // close() cannot help here: there is no session to dispose yet, and this object is
            // about to be discarded. The classloader is the one resource already open.
            try {
                classLoader.close();
            } catch (IOException suppressed) {
                LOG.debug("failed to close the classloader of an abandoned replay", suppressed);
            }
            throw e;
        }
        this.session = container.newKieSession();
        attachPendingTracker(this.session);
    }

    /**
     * Registers the persistent listener {@link #pendingActivations} reads, and replaces
     * {@link #pendingMatches} with a fresh list - called once from the constructor and again,
     * on the fresh session, every time {@link #installCarryingAgendaGroup} replaces {@link
     * #session}. A match from the discarded session is never carried forward: the new session's
     * own re-inserted facts generate entirely new matches, which this same listener, attached
     * before anything is re-inserted, captures exactly as it would for a brand new session.
     */
    private void attachPendingTracker(KieSession target) {
        List<Match> tracked = new ArrayList<>();
        target.addEventListener(new DefaultAgendaEventListener() {
            @Override
            public void matchCreated(MatchCreatedEvent event) {
                tracked.add(event.getMatch());
            }

            @Override
            public void matchCancelled(MatchCancelledEvent event) {
                tracked.removeIf(match -> match == event.getMatch());
            }

            @Override
            public void afterMatchFired(AfterMatchFiredEvent event) {
                tracked.removeIf(match -> match == event.getMatch());
            }
        });
        this.pendingMatches = tracked;
    }

    /**
     * Every activation currently pending in {@link #session} - {@code /agenda}'s own
     * primitive. A defensive copy each call: the backing list is mutated by the listener
     * {@link #attachPendingTracker} installs, live, between calls.
     */
    public List<Match> pendingActivations() {
        return List.copyOf(pendingMatches);
    }

    /**
     * The old-to-new handle pairing from the most recent call's recovery, for the case where the
     * agenda-group install's probe passed but the real build then disagreed and the recovery
     * path took over. Empty for every ordinary call, and cleared at the top of every install
     * whether or not that call ever reaches the agenda-group path.
     *
     * <p>Not carried on the rejection result itself: widening that record would touch every
     * exhaustive {@code switch} over the build result in this codebase, for a trigger that has
     * never been reproduced. {@code Shell} reads this immediately after any rule-resource build
     * that could have reached the recovery path, and applies it the same way the success path's
     * own remap already is.
     */
    public List<HandleRemap> lastRejectionRecoveryRemap() {
        return lastRejectionRecoveryRemap;
    }

    /** Writes a brand new resource. */
    public BuildResult add(String path, String content) {
        return install(List.of(), path, content);
    }

    /**
     * Replaces {@code supersededPath}'s content with a resource at {@code newPath}, as one
     * atomic build (a fresh {@code KieBuilder}'s {@code buildAll()}, not an incremental one -
     * needed for a declared type whose field count changes, see the class Javadoc). Every
     * snippet gets its own permanent path, so redefinition is a fresh path superseding an old
     * one, never a rewrite of the same file.
     */
    public BuildResult replace(String supersededPath, String newPath, String content) {
        return install(List.of(supersededPath), newPath, content);
    }

    public BuildResult remove(String path) {
        String previous = currentContent.get(path);
        fileSystem.delete(path);
        currentContent.remove(path);

        Attempt attempt = build(List.of(path));
        if (!attempt.failures().isEmpty()) {
            if (previous != null) {
                fileSystem.write(path, previous);
                currentContent.put(path, previous);
            }
            compensate();
            return new BuildResult.Rejected(attempt.failures());
        }
        // Removing an agenda-group-carrying rule, live, does not reproduce the crash - the
        // trigger is specific to introducing the attribute, not removing it - so remove()
        // needs no installCarryingAgendaGroup-style dance. Its remap is empty unless the build
        // had to take a fresh container.
        return new BuildResult.Success(attempt.remapped());
    }

    public Optional<FactType> factType(String simpleName) {
        return Optional.ofNullable(session.getKieBase().getFactType(PACKAGE, simpleName));
    }

    public boolean hasDeclaredType(String simpleName) {
        return factType(simpleName).isPresent();
    }

    public boolean hasRule(String name) {
        return session.getKieBase().getRule(PACKAGE, name) != null;
    }

    public boolean hasQuery(String name) {
        return session.getKieBase().getQuery(PACKAGE, name) != null;
    }

    /**
     * Assembles a resource's own preamble - {@link PreambleBuilder} and {@link ResourceNamer}
     * exist only because this, the local engine, needs generated resources with generated names,
     * so nothing above this package names either class directly; a
     * caller that needs a preamble asks for one here instead.
     */
    public Preamble buildPreamble(List<String> imports, List<String> globals) {
        PreambleBuilder.Preamble built = PreambleBuilder.build(imports, globals);
        return new Preamble(built.text(), built.lineCount());
    }

    /** The resource path a snippet with this id would occupy in this engine's own file system. */
    public String pathFor(SnippetId id) {
        return ResourceNamer.path(id);
    }

    /** The snippet id a resource path names, if this engine generated it. */
    public Optional<SnippetId> snippetIdFor(String path) {
        return ResourceNamer.idFor(path);
    }

    /** The assembled preamble text, and exactly how many lines it occupies. */
    public record Preamble(String text, int lineCount) {}

    /**
     * This project's one {@code KiePackage}, for {@code RuleBaseInspector} - the same
     * centralizing role {@link #factType}/{@link #hasRule}/{@link #hasQuery} already play, so
     * no other class needs to know the literal package name. {@code null} (an empty session)
     * becomes {@link Optional#empty()}, the same handling {@link #declaredTypeClassLoader}
     * already gives it.
     */
    public Optional<KiePackage> kiePackage() {
        return Optional.ofNullable(session.getKieBase().getKiePackage(PACKAGE));
    }

    public KieSession session() {
        return session;
    }

    /**
     * Retracts every live fact and answers how many there were - {@code Shell.resetFacts}'s own
     * primitive ({@code /reset --facts}), pulled down here so the
     * caller never has to name {@code FactHandle} to iterate {@code getFactHandles()} itself.
     * {@code getFactHandles()} is copied into a plain list before any {@code delete} runs -
     * deleting while iterating the session's own live collection is not safe.
     */
    public int retractAllFacts() {
        List<FactHandle> handles = List.copyOf(session.getFactHandles());
        for (FactHandle handle : handles) {
            session.delete(handle);
        }
        return handles.size();
    }

    /**
     * Tells this class which imports are in force, so {@link #checkExtendsClause} can resolve a
     * supertype named by its simple name.
     *
     * <p>{@code declare MyList extends ArrayList} beside {@code import java.util.ArrayList}
     * compiles cleanly at the engine level. Without this, the pre-check would reject it - a
     * false negative on valid DRL, which is worse than the crash the pre-check exists to
     * prevent, because the engine would have handled it fine.
     */
    public void importsInForce(Supplier<List<String>> activeImports) {
        this.activeImports = activeImports;
    }

    /**
     * Rebuilds the current resource set against {@code candidateClassLoader}, off to the side,
     * and reports whether it still compiles - because an appended classpath entry can stop
     * resources that had already built from compiling, and cannot be withdrawn afterwards. The
     * only safe order is therefore: try, then append.
     *
     * <p>Touches nothing live. A second {@code KieFileSystem} under a fresh {@code ReleaseId}
     * receives exactly what {@link #currentContent} holds; no {@code KieContainer} is created,
     * nothing is promoted, and {@code currentContent} is not written to - so unlike
     * {@link #install}, there is nothing here to compensate. The engine's own console output
     * is captured for the duration like every other build.
     *
     * <p>The candidate build sees the same content the live one would, so its verdict is the
     * live build's verdict - with one caveat worth stating rather than hiding: it is a
     * <em>different</em> {@code KieBuilder} over a <em>different</em> {@code ReleaseId}, so it
     * cannot observe anything the live build's own accumulated state would contribute. This is
     * sound because every live build is already a fresh {@code KieBuilder} over the whole file
     * system, so there is no accumulated state for the candidate to be missing.
     */
    public BuildResult probeWith(ClassLoader candidateClassLoader) {
        return probeContent(currentContent, candidateClassLoader,
                "an internal error occurred rebuilding the session against this classpath entry");
    }

    /**
     * Rebuilds {@link #currentContent} with {@code pathsToRemove} removed and
     * {@code newPath} → {@code newContent} overlaid, off to the side, over the <em>live</em>
     * classloader - a content question, not a classpath one, so unlike {@link #probeWith} this
     * never needs a different classloader. Proves a {@code declare} redefinition compiles
     * <em>before</em> the live session is forced to retract anything for it, in a place a
     * failure costs nothing, because nothing here is ever promoted.
     *
     * <p><b>{@link #checkExtendsClause} runs first, exactly as {@link #install} runs it.</b> A
     * bare {@code buildAll()} with no such guard throws a raw {@code NullPointerException} for
     * an unresolvable {@code extends} clause, which would reintroduce for this candidate build
     * the same crash the live path already guards against.
     *
     * <p>Otherwise identical to {@link #probeWith}: same "touches nothing live" property, same
     * console capture, and the candidate's verdict is the live build's verdict for a plain
     * {@code declare} redefinition just as it is for a classpath entry.
     */
    public BuildResult probeReplacement(List<String> pathsToRemove, String newPath, String newContent) {
        Optional<BuildFailure> supertypeProblem = checkExtendsClause(newPath, newContent);
        if (supertypeProblem.isPresent()) {
            return new BuildResult.Rejected(List.of(supertypeProblem.get()));
        }

        Map<String, String> candidateContent = new LinkedHashMap<>(currentContent);
        pathsToRemove.forEach(candidateContent::remove);
        candidateContent.put(newPath, newContent);

        return probeContent(candidateContent, classLoader,
                "an internal error occurred rebuilding the session against this redefinition");
    }

    /**
     * {@link #probeReplacement} generalized from one changed resource to several at once,
     * reusing the identical {@link #probeContent} machinery both funnel through: redefining or
     * adding a global rewrites every active rule and query resource under a new preamble, and a
     * rewrite that would fail must be known <em>before</em> any of the batch - including the
     * global's own resource - touches the live session. A failure discovered only partway
     * through a live sequential commit would leave some resources rewritten and others stale,
     * which is exactly the "two live resources, conflicting declarations" hazard this project
     * refuses to leave the compiler to arbitrate.
     *
     * <p>Unlike {@link #probeReplacement}, this does not run {@link #checkExtendsClause}: no
     * caller of this method rewrites a {@code declare} resource, since declared types are
     * excluded from preamble invalidation, so there is no {@code extends} clause among
     * {@code newContentByPath}'s values to reach.
     *
     * @param pathsToRemove every resource being superseded - the old path of a global being
     *         redefined, and the old path of every rule/query resource being rewritten
     * @param newContentByPath every new path (a fresh one per rewritten resource) mapped
     *         to its full new content
     */
    public BuildResult probeMultiReplacement(List<String> pathsToRemove, Map<String, String> newContentByPath) {
        Map<String, String> candidateContent = new LinkedHashMap<>(currentContent);
        pathsToRemove.forEach(candidateContent::remove);
        candidateContent.putAll(newContentByPath);

        return probeContent(candidateContent, classLoader,
                "an internal error occurred rebuilding the session against this change");
    }

    /**
     * The low-level candidate build both {@link #probeWith} and {@link #probeReplacement}
     * share: a second {@code KieFileSystem} under a fresh {@code ReleaseId}, built once against
     * {@code candidateClassLoader}, with no {@code KieContainer} created and nothing promoted -
     * so there is nothing here to compensate, unlike {@link #install}. {@code
     * internalErrorMessage} is the caller's own wording for the "no one resource to blame"
     * fallback: a classpath entry and a redefinition are different things to have gone wrong,
     * and the message should say which.
     */
    private BuildResult probeContent(Map<String, String> content, ClassLoader candidateClassLoader,
            String internalErrorMessage) {
        ReleaseId candidateRelease = kieServices.newReleaseId(
                "dev.kierat.shell", "candidate-" + SEQUENCE.incrementAndGet(), "1.0.0");
        KieFileSystem candidate = kieServices.newKieFileSystem();
        candidate.generateAndWritePomXML(candidateRelease);
        content.forEach(candidate::write);

        List<BuildFailure> failures = withConsoleCaptured(() -> {
            try {
                return toFailures(kieServices.newKieBuilder(candidate, candidateClassLoader)
                        .buildAll().getResults().getMessages(Message.Level.ERROR));
            } catch (LinkageError e) {
                LOG.debug("a class could not be loaded building a candidate KieFileSystem", e);
                return List.of(new BuildFailure(linkageFailureMessage(e), "", 0, null, null));
            } catch (RuntimeException e) {
                // For a build nobody asked for by typing a snippet: there is no one resource
                // to blame, so the whole attempt is reported as the failure. The throwable is
                // logged, and appended to the reported message when it has one, so an
                // unanticipated engine failure is at least attributable with a debugger.
                LOG.debug("internal error building a candidate KieFileSystem", e);
                String message = e.getMessage() == null
                        ? internalErrorMessage
                        : internalErrorMessage + ": " + e.getMessage();
                return List.of(new BuildFailure(message, "", 0, null, null));
            }
        });

        return failures.isEmpty() ? new BuildResult.Success(List.of()) : new BuildResult.Rejected(failures);
    }

    public SessionClassLoader classLoader() {
        return classLoader;
    }

    /**
     * A brand new rule base carrying {@code entries} on its session classpath and every resource
     * {@code source} currently holds - the primitive {@code /classpath remove} needs, because
     * {@link SessionClassLoader} is append-only within a generation and a removal is therefore a
     * <em>generation replacement</em> rather than a subtraction.
     *
     * <p><b>Resources are replayed by their own paths, and no snippet is re-recorded.</b> Each
     * path carries the snippet id that wrote it ({@code ResourceNamer}), so an id the author has
     * already written down still addresses the same snippet afterward - {@code /list},
     * {@code /drop}, {@code /edit}, {@code /save} and {@code /! n} all keep meaning what they
     * meant. {@code SnippetStore} is not consulted here and must not be: its own
     * {@code reinstall} renumbers, which is right where a resource genuinely moved and wrong
     * here, where only the classloader changed.
     *
     * <p>Returns empty when the replay does not build. The caller is expected to have proved the
     * narrower classpath harmless with {@link #probeWith} first, so this is a backstop rather
     * than a path - but a rule base whose own content will not compile must never be handed back
     * as live, and on empty the caller still holds the one that works. {@code source} is read,
     * never mutated and never closed.
     *
     * <p>What this deliberately does not carry over: the live session's facts (a rebuild
     * regenerates every declared type's class, so a carried-over fact matches nothing and the
     * engine says nothing about it), any global's assigned value
     * (set through {@code KieSession.setGlobal}, which is session state rather than a
     * definition), and any pending activation. All three are costs the caller reports, not
     * losses it can prevent.
     */
    public static Optional<RuleBase> rebuiltOn(RuleBase source, List<Path> entries) {
        try {
            return Optional.of(new RuleBase(entries, source.currentContent));
        } catch (RuntimeException | LinkageError e) {
            // A build that failed leaves no KieModule to build a container over, so the
            // engine's own throw is the whole of the failure signal - there is no Results to
            // read here and no half-built rule base to close. Logged rather than swallowed
            // silently: the caller proved this classpath harmless first, so reaching this at
            // all is a surprise worth having evidence of.
            LOG.debug("replaying {} resources onto a narrowed classpath failed",
                    source.currentContent.size(), e);
            return Optional.empty();
        }
    }

    /**
     * The classloader every declared type's generated class is actually loaded through - the
     * engine's own {@code DefaultInternalTypesClassLoader} - deliberately not {@link
     * #classLoader()}: the append-only {@code SessionClassLoader} returned there cannot load a
     * declared type at all. Derived from whichever declared type happens to be found first,
     * since every declared type shares the one instance. Before any type is declared there is
     * no such loader to borrow, and the session classloader answers instead: it sees the JDK and
     * every classpath entry, so a fully qualified class from the session classpath is still
     * resolvable. The shell's own application loader would not do - it cannot see the classpath
     * at all, and the author would be told a class they just added does not exist.
     */
    public ClassLoader declaredTypeClassLoader() {
        KiePackage kiePackage = session.getKieBase().getKiePackage(PACKAGE);
        if (kiePackage == null || kiePackage.getFactTypes().isEmpty()) {
            return classLoader;
        }
        return kiePackage.getFactTypes().iterator().next().getFactClass().getClassLoader();
    }

    @Override
    public void close() {
        session.dispose();
        try {
            classLoader.close();
        } catch (IOException e) {
            // Nothing meaningful to recover: the session is already disposed and the process is
            // done with this classloader either way. Still logged rather than silently dropped -
            // it is the only evidence a maintainer would otherwise have.
            LOG.debug("failed to close the session classloader", e);
        }
    }

    // ------------------------------------------------------------------------- the protocol

    private BuildResult install(List<String> pathsToRemove, String newPath, String newContent) {
        // Before anything else, and before installCarryingAgendaGroup below can dispose the
        // session out from under it - see the method's own Javadoc for the two constraints this
        // one call closes.
        flushPropagation();
        // Cleared at the top of every install, whether or not it ever reaches
        // installCarryingAgendaGroup - the one caller of lastRejectionRecoveryRemap() (Shell)
        // must never read a value left over from a previous, unrelated submission.
        lastRejectionRecoveryRemap = List.of();
        Optional<BuildFailure> supertypeProblem = checkExtendsClause(newPath, newContent);
        if (supertypeProblem.isPresent()) {
            // nothing has touched the KieFileSystem yet - nothing to compensate.
            return new BuildResult.Rejected(List.of(supertypeProblem.get()));
        }
        // A resource carrying agenda-group/ruleflow-group takes an entirely different path -
        // see the class Javadoc for why the ordinary live path below can never be attempted
        // for it at all, not even speculatively.
        if (hasAgendaGroupAttribute(newContent)) {
            return installCarryingAgendaGroup(pathsToRemove, newPath, newContent);
        }

        Map<String, String> previousContent = new LinkedHashMap<>();
        for (String path : pathsToRemove) {
            previousContent.put(path, currentContent.get(path));
            fileSystem.delete(path);
            currentContent.remove(path);
        }
        previousContent.put(newPath, currentContent.get(newPath));
        fileSystem.write(newPath, newContent);
        currentContent.put(newPath, newContent);

        List<String> touchedPaths = new ArrayList<>(pathsToRemove);
        touchedPaths.add(newPath);

        Attempt attempt = build(touchedPaths);
        if (!attempt.failures().isEmpty()) {
            restore(newPath, previousContent, pathsToRemove);
            compensate();
            return new BuildResult.Rejected(attempt.failures());
        }
        return new BuildResult.Success(attempt.remapped());
    }

    /**
     * Forces the engine's lazy propagation for every insert made since the last fire, by firing
     * with a bound of zero. <b>This one call closes two separate engine constraints</b>, and it
     * runs immediately before every resource install, which is the exact moment both need it.
     *
     * <p><b>An unremovable query.</b> A query resource added while the live session holds
     * un-propagated inserts can never be removed again: the removal throws a raw
     * {@code NullPointerException} out of {@code drools-core}, past every guard this shell has.
     * The damage is done at <em>add</em> time and nothing repairs it afterward - the identical
     * call made before the <em>removal</em> instead changes nothing at all, measured. A rule
     * resource in the byte-for-byte identical position is unaffected, which is why milestones of
     * installing and removing rules never met it.
     *
     * <p><b>A double match.</b> A fact inserted but never fired over is matched <em>twice</em> by
     * the first rule, or query, later added for it.
     *
     * <p><b>Why a bound of zero is safe, measured rather than assumed.</b> It fires nothing: a
     * genuinely pending activation's consequence does not run. It does <em>not</em> discard the
     * activation either, unlike a rejecting agenda filter, which a characterization test pins as
     * destructive: a later real fire still fires it, across repeated bound-zero calls. It is the
     * same no-op {@code /agenda} and {@code /fire --agenda-group} already rely on to force
     * propagation before reading pending activations.
     *
     * <p>An earlier attempt at the double-match problem used a real, unbounded fire, which
     * genuinely can fire an activation nobody asked for, and so had to be gated behind a
     * conservative text scan - leaving the constraint open, by its own admission, for exactly
     * the overlap where the gate said no. A bound of zero needs no gate.
     */
    private void flushPropagation() {
        try {
            session.fireAllRules(0);
        } catch (RuntimeException | StackOverflowError | LinkageError e) {
            // Propagation evaluates the author's own constraints, and one of them can throw - a
            // function dividing by zero, a null dereference. This call is made on the shell's own
            // initiative, for the two engine constraints above. Nobody asked for it, and it must
            // never be the reason an unrelated install or removal fails.
            //
            // It once defeated the very cleanup it precedes: the transient query removal happens
            // in a finally, that removal reaches this method, and a throw here left the synthetic
            // resource permanently in the rule base, counted by /rules and re-thrown on every
            // later pattern-addressed command.
            //
            // Nothing is lost by swallowing it: whatever the flush would have propagated is
            // propagated again by the next real fire, which is where the author does get told.
            LOG.debug("propagation flush threw - a live rule's own constraint failed to evaluate", e);
        }
    }

    /**
     * The class Javadoc names the sequence; this is it. The candidate is proven clean in a
     * throwaway build first, so a rejection here touches nothing: no session disposed, no content
     * written, and nothing yet done to undo.
     *
     * <p>Only once the probe is clean does anything live change. Every fact and every assigned
     * global in the session is read <em>before</em> disposal, because a disposed session throws on
     * a read; the session is disposed; the real file system and container are updated exactly as
     * the ordinary path would; and a fresh session takes over, given every global's value and
     * re-inserting every captured object by the same reference ({@link #carryInto}). A fresh
     * session starts with every global unassigned, so without the first, every value the author
     * had assigned was silently lost.
     *
     * <p><b>A disagreement at this point has never been reproduced</b> - the probe already proved
     * this exact candidate compiles, and the one confirmed trigger for a phase-one/phase-two
     * disagreement needs two resources added to a live container at different times, which this
     * method never does. An earlier version trusted that completely and discarded the build
     * result outright. The trust was correct; discarding the result was not, because a genuine
     * disagreement would then report success and leave the failed candidate's content live.
     *
     * <p>The session is already disposed by the time this runs, so the ordinary restore cannot
     * restore <em>into</em> a live session the way it does. It can still put the file system,
     * the content map and the container back to the pre-candidate state, and a fresh session
     * taken from that restored container is a live, working one - never the stale, disposed
     * reference this class would otherwise be left holding.
     *
     * <p><b>The failure path's own recovery re-inserts every object into a fresh session too,
     * minting new handles again.</b> The rejection result carries no remap list, and widening it
     * would touch every exhaustive {@code switch} over that sealed interface for a trigger that
     * has never been reproduced, so the recovery pairing is recorded in a narrow side-channel
     * that {@code install} clears at the top of every call and {@code Shell} reads immediately
     * afterward - silently, since nothing was accepted here to report.
     */
    private BuildResult installCarryingAgendaGroup(List<String> pathsToRemove, String newPath, String newContent) {
        Map<String, String> candidateContent = new LinkedHashMap<>(currentContent);
        pathsToRemove.forEach(candidateContent::remove);
        candidateContent.put(newPath, newContent);

        BuildResult probe = probeContent(candidateContent, classLoader,
                "an internal error occurred rebuilding the session for this agenda group");
        if (probe instanceof BuildResult.Rejected rejected) {
            return rejected;
        }

        LiveState live = readLiveState();
        session.dispose();

        Map<String, String> previousContent = new LinkedHashMap<>();
        for (String path : pathsToRemove) {
            previousContent.put(path, currentContent.get(path));
            fileSystem.delete(path);
            currentContent.remove(path);
        }
        previousContent.put(newPath, currentContent.get(newPath));
        fileSystem.write(newPath, newContent);
        currentContent.put(newPath, newContent);

        List<String> touchedPaths = new ArrayList<>(pathsToRemove);
        touchedPaths.add(newPath);
        Attempt attempt = build(touchedPaths);

        if (!attempt.failures().isEmpty()) {
            // Restored to the pre-candidate content, the same as the ordinary compensating path,
            // then a fresh session is still taken so this class is never left holding the
            // disposed reference above.
            restore(newPath, previousContent, pathsToRemove);
            compensate();
            session = container.newKieSession();
            lastRejectionRecoveryRemap = carryInto(live);
            return new BuildResult.Rejected(attempt.failures());
        }

        session = container.newKieSession();
        return new BuildResult.Success(carryInto(live));
    }

    /**
     * Phase one and two, guarded against every failure shape - and with the engine's own
     * console output captured for the duration, never let through to the real {@code
     * System.out}/{@code System.err}. The engine prints compilation errors on its own
     * initiative, outside any API; left alone, that print can surface at an unpredictable point
     * relative to whatever the shell itself is reporting for a different, unrelated operation,
     * and contradicts it on screen. The actual failure information is read from the {@code
     * Message} API regardless - this capture exists purely to keep the engine off the terminal,
     * not as a diagnostic source.
     *
     * <p>Phase one is a brand new {@code KieBuilder}'s {@code buildAll()} over the whole
     * {@code KieFileSystem}, not a single, reused, incrementally-updated builder (see the class
     * Javadoc). {@code paths} is no longer what phase one builds - {@code buildAll()} always
     * covers everything currently in the file system - but callers still pass it, both to name
     * the resource an internal-error fallback should blame and because phase two's compensation
     * still needs to know what it touched.
     */
    private Attempt build(List<String> paths) {
        return withConsoleCaptured(() -> {
            Results phase1;
            try {
                phase1 = kieServices.newKieBuilder(fileSystem, classLoader).buildAll().getResults();
            } catch (LinkageError e) {
                // Compiling resolves the author's types by loading them, and a class on the session
                // classpath that the JVM refuses to define - most often one compiled for a newer
                // Java - throws an Error, not an exception. Before this catch it ended the process.
                LOG.debug("a class could not be loaded compiling {}", paths.getLast(), e);
                return new Attempt(List.of(new BuildFailure(linkageFailureMessage(e), paths.getLast(), 0, null,
                        resolveSnippetId(paths.getLast()))));
            } catch (RuntimeException e) {
                // The message names nothing useful - which is exactly why the extends-clause
                // pre-check exists. This catch is defense in depth for whatever pattern that
                // pre-check does not anticipate. Logged, and appended to the reported message
                // when it has one.
                LOG.debug("internal error compiling {}", paths.getLast(), e);
                String baseMessage = "an internal error occurred compiling this snippet";
                String message = e.getMessage() == null ? baseMessage : baseMessage + ": " + e.getMessage();
                return new Attempt(List.of(
                        new BuildFailure(message, paths.getLast(), 0, null, resolveSnippetId(paths.getLast()))));
            }
            List<BuildFailure> phase1Failures = toFailures(phase1.getMessages(Message.Level.ERROR));
            if (!phase1Failures.isEmpty()) {
                return new Attempt(phase1Failures);
            }

            Results phase2;
            try {
                phase2 = container.updateToVersion(releaseId);
            } catch (LinkageError e) {
                // The engine redefines every regenerated declared class in the iteration order of
                // a hash set of their names, so a subtype it reaches before its supertype cannot be
                // defined, and the container is left holding a half-defined set of classes. A
                // fresh container on the same release defines them lazily, by name, and has no
                // such order. Anything else that fails both ways is reported as it always was.
                LOG.debug("promoting {} in place failed; taking a fresh container", paths.getLast(), e);
                try {
                    return new Attempt(List.of(), takeFreshContainer());
                } catch (RuntimeException | LinkageError recovery) {
                    LOG.debug("a fresh container failed too", recovery);
                }
                return new Attempt(List.of(new BuildFailure(linkageFailureMessage(e), paths.getLast(), 0, null,
                        resolveSnippetId(paths.getLast()))));
            } catch (RuntimeException | StackOverflowError e) {
                // Phase two does not merely promote: it propagates every live fact into whatever
                // the candidate added, which runs the author's own constraint code. A constraint
                // that throws there - a function dividing by zero, a null dereference - throws
                // out of the update call, and before this catch existed it escaped the build, the
                // install and the submission alike, skipping the restore and compensate this
                // class does on a rejection. A snippet reported as rejected was then in fact
                // live, firing, and invisible to /list, /rules, /drop and /save. Reported as an
                // ordinary build failure instead, which is what makes the existing rejection path
                // run. Measured, not assumed.
                LOG.debug("promotion of {} threw", paths.getLast(), e);
                return new Attempt(List.of(new BuildFailure(promotionFailureMessage(e), paths.getLast(), 0, null,
                        resolveSnippetId(paths.getLast()))));
            }
            List<BuildFailure> phase2Failures =
                    phase2 == null ? List.of() : toFailures(phase2.getMessages(Message.Level.ERROR));
            return new Attempt(phase2Failures);
        });
    }

    /**
     * What a throw out of phase two is reported as. The engine's own message is the whole of it
     * when it has one: it names the failing constraint text and the rule it belongs to, which is
     * exactly what the author needs and more than this shell could reconstruct. A stack overflow
     * carries no message at all, so it gets its own wording rather than an empty one.
     */
    private static String promotionFailureMessage(Throwable e) {
        if (e instanceof StackOverflowError) {
            return "evaluating this definition overflowed the stack - check for a function or a "
                    + "rule that calls itself without a base case";
        }
        return e.getMessage() == null
                ? "an internal error occurred installing this snippet: " + e.getClass().getSimpleName()
                : e.getMessage();
    }

    /**
     * What a class the JVM refused to define is reported as. A class compiled for a newer Java
     * names the class, the Java its class file needs (major version minus 44) and the Java this
     * shell runs on, read from the JVM's own message, whose shape has been stable since Java 11.
     * Any other linkage failure, or a message of another shape, keeps the JVM's own wording.
     */
    public static String linkageFailureMessage(LinkageError e) {
        if (e instanceof UnsupportedClassVersionError && e.getMessage() != null) {
            Matcher matcher = CLASS_VERSION_MESSAGE.matcher(e.getMessage());
            if (matcher.find()) {
                String className = matcher.group(1).replace('/', '.');
                int requiredJava = Integer.parseInt(matcher.group(2)) - 44;
                int runningJava = Runtime.version().feature();
                return className + " was compiled for Java " + requiredJava + ", and this shell runs on Java "
                        + runningJava + ". Run the shell on Java " + requiredJava + " or later, or compile "
                        + className + " for Java " + runningJava + ".";
            }
        }
        return e.getMessage() == null
                ? "a class could not be loaded: " + e.getClass().getSimpleName()
                : "a class could not be loaded: " + e.getMessage();
    }

    private <T> T withConsoleCaptured(Supplier<T> action) {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (PrintStream captured = new PrintStream(sink, true, StandardCharsets.UTF_8)) {
            System.setOut(captured);
            System.setErr(captured);
            return action.get();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
    }

    /**
     * Replaces the container, and the session with it, by fresh ones on the same release, once
     * the engine has failed to promote a build in place. Every live fact is read first and
     * re-inserted into the fresh session by the same reference, each new handle paired with its
     * old one by list position, and every assigned global is carried over too ({@link
     * #carryInto}, as {@link #installCarryingAgendaGroup} carries them). Nothing changes if the
     * fresh container cannot be built, so the caller can still report the original failure. The
     * session must not be disposed already, which rules out {@link #installCarryingAgendaGroup}'s
     * own build: there the read throws, and the failure is reported as before.
     */
    private List<HandleRemap> takeFreshContainer() {
        LiveState live = readLiveState();

        KieContainer fresh = kieServices.newKieContainer(releaseId, classLoader);
        KieSession freshSession;
        try {
            freshSession = fresh.newKieSession();
        } catch (RuntimeException | LinkageError e) {
            fresh.dispose();
            throw e;
        }
        container.dispose();
        container = fresh;
        session = freshSession;
        return carryInto(live);
    }

    /** What a replaced session hands its successor: every live fact, and every assigned global. */
    private record LiveState(List<FactHandle> handles, List<Object> objects, Map<String, Object> globals) {
    }

    /** Reads the live session's facts and assigned globals; it must not be disposed yet. */
    private LiveState readLiveState() {
        List<FactHandle> handles = new ArrayList<>(session.getFactHandles());
        List<Object> objects = new ArrayList<>(handles.size());
        for (FactHandle handle : handles) {
            objects.add(session.getObject(handle));
        }
        Map<String, Object> globals = new LinkedHashMap<>();
        for (String name : session.getGlobals().getGlobalKeys()) {
            Object value = session.getGlobal(name);
            if (value != null) {
                globals.put(name, value);
            }
        }
        return new LiveState(handles, objects, globals);
    }

    /**
     * Hands a freshly taken session what the one it replaced held: the pending tracker, every
     * assigned global, then every fact by the same reference. Globals come first, so a rule that a
     * re-inserted fact matches can already read them. Each new handle is paired with its old one by
     * list position, never by {@code equals()}: handles from two sessions can be equal.
     */
    private List<HandleRemap> carryInto(LiveState live) {
        attachPendingTracker(session);
        live.globals().forEach(session::setGlobal);
        List<HandleRemap> remapped = new ArrayList<>(live.objects().size());
        for (int i = 0; i < live.objects().size(); i++) {
            remapped.add(new HandleRemap(live.handles().get(i), session.insert(live.objects().get(i))));
        }
        return List.copyOf(remapped);
    }

    /** Undoes the {@code KieFileSystem} writes of a failed attempt, before compensating. */
    private void restore(String newPath, Map<String, String> previousContent, List<String> removedPaths) {
        fileSystem.delete(newPath);
        currentContent.remove(newPath);
        for (String removedPath : removedPaths) {
            String restored = previousContent.get(removedPath);
            fileSystem.write(removedPath, restored);
            currentContent.put(removedPath, restored);
        }
    }

    /**
     * Rebuilds and promotes the restoration performed by {@link #restore}, so the next fresh
     * {@code KieBuilder} sees only that restoration, never the failed attempt - not only the
     * {@code KieFileSystem}'s staged content. Without this, the next unrelated build silently
     * reprocesses the failed resource and is rejected for a problem that has nothing to do
     * with it.
     */
    private void compensate() {
        withConsoleCaptured(() -> {
            try {
                kieServices.newKieBuilder(fileSystem, classLoader).buildAll();
                container.updateToVersion(releaseId);
            } catch (RuntimeException | StackOverflowError | LinkageError e) {
                // Compensation promotes too, so it evaluates the author's own constraints a
                // second time - and an already-live rule whose constraint throws, never the
                // rejected one, which has just been taken back out, throws here as well. Letting
                // that escape would undo the whole point of the catch that routed us here: the
                // caller would see a raw throwable again, from the cleanup rather than from the
                // attempt. The file system is restored either way; only the promotion of that
                // restoration is lost, and the next build promotes it.
                LOG.debug("compensating promotion threw", e);
            }
            return null;
        });
    }

    /**
     * {@code Message.getColumn()} is part of the API but is not useful: it always returns 0
     * for every real error class this project produces. No column is reported here; {@code
     * DiagnosticMapper} omits the caret entirely for these rather than drawing one in the
     * wrong place - recovering a column heuristically from the message text is deferred, not
     * built.
     */
    private List<BuildFailure> toFailures(List<Message> messages) {
        return messages.stream()
                .map(m -> new BuildFailure(m.getText(), m.getPath(), m.getLine(), null,
                        resolveSnippetId(m.getPath())))
                .toList();
    }

    // -------------------------------------------------------------- the extends-clause pre-check

    private Optional<BuildFailure> checkExtendsClause(String path, String content) {
        String masked = maskCommentsAndLiterals(content);
        Matcher matcher = EXTENDS_CLAUSE.matcher(masked);
        if (!matcher.find()) {
            return Optional.empty();
        }
        String supertype = matcher.group(1);
        if (isResolvableSupertype(supertype)) {
            return Optional.empty();
        }

        // Unlike a Message-based failure, the exact position of the offending name is known
        // here - it is what the regex just matched - so the diagnostic can carry a real
        // column, not a heuristic one. Computed from the masked text, not the original -
        // masking only ever replaces a character with a space, never adds or removes one, so
        // every offset and every newline is exactly where it was in content.
        int nameStart = matcher.start(1);
        String beforeName = masked.substring(0, nameStart);
        int line = 1 + (int) beforeName.chars().filter(c -> c == '\n').count();
        int lastNewline = beforeName.lastIndexOf('\n');
        int column = nameStart - lastNewline;

        return Optional.of(new BuildFailure(
                "cannot resolve supertype '" + supertype
                        + "': it is not a declared type and is not resolvable on the classpath",
                path, line, column, resolveSnippetId(path)));
    }

    // -------------------------------------------------------------------- the agenda-group scan

    /**
     * Whether {@code content} carries {@code agenda-group} or {@code ruleflow-group}, which is
     * what routes an install to the session-replacing path instead of the ordinary live one.
     *
     * <p>Scoped to the text before the first {@code when} - the same "narrow, regex-based, not a
     * parser" discipline the extends-clause check follows. A query has no {@code when} at all, so
     * this never scans query text, and a declare, global, import or function resource never
     * contains one either: the attribute can only appear in a rule's own header.
     *
     * <p><b>Scans the masked view, not the raw content.</b> Unmasked, a rule named
     * {@code "notify when late"} ends the header scan at the quoted {@code when} inside its own
     * name, before reaching the real one - the attribute goes unseen, the rule takes the ordinary
     * live path, and the engine crash this routing exists to avoid reappears on the very next
     * fire. In the other direction, a rule that merely <em>mentions</em> the attribute in a
     * comment above its header is judged to carry it, and pays for a session replacement -
     * disposing the live session and re-arming every fact - for nothing.
     */
    private boolean hasAgendaGroupAttribute(String content) {
        String masked = maskCommentsAndLiterals(content);
        Matcher headerEnd = RULE_HEADER_END.matcher(masked);
        if (!headerEnd.find()) {
            return false;
        }
        String header = masked.substring(0, headerEnd.start());
        return AGENDA_OR_RULEFLOW_GROUP.matcher(header).find();
    }

    /**
     * Masks every string literal, character literal, text block, line comment and block comment
     * with spaces, preserving newlines and leaving every structural character and keyword exactly
     * where it was. Both narrow pre-checks scan this, so that a keyword's own text appearing
     * inside a rule name, a comment or a string is never mistaken for the keyword itself.
     *
     * <p>A deliberately independent copy of the input classifier's identical algorithm rather
     * than a shared dependency: this package takes no dependency on anything above it. The same
     * trade two other pairs of methods already make.
     */
    private static String maskCommentsAndLiterals(String text) {
        StringBuilder masked = new StringBuilder(text.length());
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);

            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') {
                    masked.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                masked.append("  ");
                i += 2;
                while (i < n && !(text.charAt(i) == '*' && i + 1 < n && text.charAt(i + 1) == '/')) {
                    masked.append(text.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    masked.append("  ");
                    i += 2;
                }
            } else if (c == '"' && i + 2 < n && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                masked.append("   ");
                i += 3;
                while (i < n && !isTripleQuoteAt(text, i)) {
                    if (text.charAt(i) == '\\' && i + 1 < n) {
                        masked.append("  ");
                        i += 2;
                        continue;
                    }
                    masked.append(text.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    masked.append("   ");
                    i += 3;
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                masked.append(' ');
                i++;
                while (i < n && text.charAt(i) != quote && text.charAt(i) != '\n') {
                    if (text.charAt(i) == '\\' && i + 1 < n) {
                        masked.append("  ");
                        i += 2;
                        continue;
                    }
                    masked.append(' ');
                    i++;
                }
                if (i < n && text.charAt(i) == quote) {
                    masked.append(' ');
                    i++;
                }
            } else {
                masked.append(c);
                i++;
            }
        }
        return masked.toString();
    }

    private static boolean isTripleQuoteAt(String text, int i) {
        return text.charAt(i) == '"' && i + 2 < text.length()
                && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"';
    }

    private boolean isResolvableSupertype(String name) {
        if (hasDeclaredType(name)) {
            return true;
        }
        if (name.contains(".")) {
            return classExists(name);
        }
        return classExists(name) || classExists("java.lang." + name) || isImported(name);
    }

    /**
     * Whether an import in force ends in {@code .name}, or is a wildcard whose package holds a
     * class of that name - see {@link #importsInForce}.
     */
    private boolean isImported(String simpleName) {
        return activeImports.get().stream().anyMatch(imported -> imported.endsWith(".*")
                ? classExists(imported.substring(0, imported.length() - 1) + simpleName)
                : imported.endsWith("." + simpleName) && classExists(imported));
    }

    private boolean classExists(String fullyQualifiedName) {
        try {
            Class.forName(fullyQualifiedName, false, classLoader);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        } catch (LinkageError e) {
            // The class is there, but the JVM will not define it - one compiled for a newer Java,
            // say. It exists for this check, so the build goes ahead and reports the real reason,
            // where the build's own catch words it; thrown from here, it would end the process.
            return true;
        }
    }

    // ------------------------------------------------------------------------------- results

    private record Attempt(List<BuildFailure> failures, List<HandleRemap> remapped) {
        Attempt(List<BuildFailure> failures) {
            this(failures, List.of());
        }
    }

    public sealed interface BuildResult {
        /**
         * {@code remapped} is empty for every ordinary install - populated only by {@link
         * #installCarryingAgendaGroup}, whose session replacement discards every live {@code
         * FactHandle} and mints new ones, and by a build the engine could not promote in place,
         * which takes a fresh container and session ({@link #takeFreshContainer}). Every caller
         * in {@code Shell} that installs or removes a resource reads it, remapping {@code
         * FactHandleRegistry} so {@code $N} keeps meaning what it meant before the swap.
         */
        record Success(List<HandleRemap> remapped) implements BuildResult {}

        record Rejected(List<BuildFailure> failures) implements BuildResult {}
    }

    /**
     * One fact's old and new {@link FactHandle} across a session replacement, paired by list
     * position during {@link #installCarryingAgendaGroup} - never by {@code FactHandle}
     * equality, which the class Javadoc explains is unsound.
     */
    public record HandleRemap(FactHandle oldHandle, FactHandle newHandle) {}

    /** {@link #snippetIdFor}, unwrapped for {@link BuildFailure}'s own nullable field. */
    private @Nullable Integer resolveSnippetId(String path) {
        return snippetIdFor(path).map(SnippetId::value).orElse(null);
    }

    /**
     * A build failure in the engine's own coordinates - not yet located in the user's text.
     * {@code DiagnosticMapper} still subtracts the preamble's line count to produce a diagnostic
     * the user can act on, but never inverts {@code path} itself any more:
     * {@code snippetId} is resolved once, here, at construction, via {@link #snippetIdFor} - the
     * one place in the codebase that still names {@link ResourceNamer}, now that it lives in this
     * package. Every caller above the SPI reads {@code snippetId} directly.
     *
     * <p>{@code path} is kept alongside it rather than dropped, for the one caller that still
     * needs the literal string: a failure naming a path this shell never wrote (an engine bug,
     * never a real snippet's own) has no {@code snippetId} to report, and {@code ClasspathCommand
     * .brokenSnippets} falls back to showing that raw path as the broken resource's own name
     * instead of manufacturing one or dropping the failure.
     *
     * <p>{@code path} is read from {@code Message.getPath()} for an engine-reported failure -
     * accurate even when one incremental build touches several resources (a {@link #replace}
     * spans two) - or is the new resource's own path for {@link #checkExtendsClause}'s
     * manufactured diagnostic, since that is where the offending {@code extends} clause lives.
     *
     * <p>{@code column} is present only for that same manufactured diagnostic, where the
     * offending name's exact position is known rather than guessed. Every other failure
     * carries {@code null}: {@code Message.getColumn()} always reports 0, so reporting it as
     * a real column would be inventing one.
     */
    public record BuildFailure(String message, String path, int line, @Nullable Integer column,
            @Nullable Integer snippetId) {
    }
}
