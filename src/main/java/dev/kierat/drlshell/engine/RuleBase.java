package dev.kierat.drlshell.engine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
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
import org.kie.api.KieServices;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.definition.KiePackage;
import org.kie.api.builder.Message;
import org.kie.api.builder.ReleaseId;
import org.kie.api.builder.Results;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieContainer;
import org.kie.api.runtime.KieSession;

/**
 * Owns the {@code KieFileSystem}, {@code KieBuilder}, {@code KieContainer} and the one live
 * {@code KieSession} for a session (solution-design.adoc D-1, D-2). Every mutation either
 * succeeds, or reports diagnostics having left the rule base — and the {@code KieFileSystem}
 * itself, not only what is promoted — exactly as it found it.
 *
 * <p>Deliberately knows nothing about {@code Snippet}, {@code SnippetKind}, or preamble
 * policy: callers pass a path and fully-assembled content (package declaration and whatever
 * imports/globals belong in it already prepended, per {@code PreambleBuilder}), and decide
 * for themselves — per D-13 — what a declare resource's preamble should contain. This keeps
 * the {@code engine} layer with no dependency on {@code definitions} at all.
 *
 * <h2>The commit protocol (D-2)</h2>
 *
 * <pre>
 * phase 1   a brand new KieBuilder's buildAll() over the whole KieFileSystem
 *             throws            → reject                                        (C-7)
 *             returns errors    → reject                                    (C-1, C-5)
 * phase 2   container.updateToVersion(releaseId)
 *             returns errors    → reject                                    (C-1, C-5)
 * </pre>
 *
 * <p><b>Phase one is a fresh, whole-project {@code buildAll()}, not an incremental
 * {@code createFileSet(paths).build()} — C-8.</b> The original design reused one
 * {@code KieBuilder} across every install, updating it incrementally, on the strength of D-2's
 * own claim that this was "verified equivalent to rewriting a single path in place, for both
 * rules and declared types." That claim was true for rules and for a declared type whose
 * field <em>count</em> stays the same, but not beyond: redeclaring a type with a different
 * number of fields — through a fresh path, exactly as D-1 prescribes, never a same-path
 * rewrite — still failed, with the engine unable to create field accessors because it reused
 * a stale, incrementally-cached shape of the type by name. Verified not to be about combined
 * versus sequential builds: a fully separate {@code remove()} then {@code add()} reproduced it
 * identically. A fresh {@code KieBuilder} doing a full {@code buildAll()} over the current
 * {@code KieFileSystem} on every attempt does not carry that cache forward and was verified to
 * fix it, at the cost of a full rebuild — not an incremental one — on every submission. Left
 * for whoever hits it that this trades some performance at large snippet counts for
 * correctness; revisit only with a measurement, not an intuition, per the constitution.
 *
 * <p><b>Every rejection compensates, not just phase two's.</b> This was not in the original
 * design and was found empirically while building this class: content written to the
 * {@code KieFileSystem} for a phase-one failure — whether the build threw or merely returned
 * errors — is not automatically withdrawn. Left alone, it is silently reprocessed by the
 * next unrelated build and poisons it, even though nothing was ever promoted.
 * {@link #compensate} therefore runs after every failure, not only phase two's: it restores
 * whatever the {@code KieFileSystem} held before the attempt and rebuilds that restoration,
 * so a subsequent fresh {@code KieBuilder} sees only the restored content, never the bad
 * attempt.
 *
 * <h2>C-7: an unresolvable {@code extends} clause</h2>
 *
 * {@code declare X extends Y} for an unresolvable {@code Y} does not return a {@code Message}
 * from either phase — it throws an uncaught {@code NullPointerException} naming neither
 * {@code X}, {@code Y}, nor a line. {@link #checkExtendsClause} is a narrow, regex-based
 * pre-check — not a parser (D-6 leaves structure-reading to {@code drools-drl-parser}) — that
 * catches exactly this one pattern before the resource ever reaches the builder, so the
 * reported diagnostic names the actual problem. It only recognizes declared types and
 * java.lang's default visibility; once imports are real (US-06) this check needs the active
 * import list too. Phase one's {@code try/catch} remains as defence in depth regardless.
 *
 * <h2>C-11 (corrected, M7): {@code agenda-group}/{@code ruleflow-group} crashes the engine</h2>
 *
 * {@code C-11} originally attributed this to the attribute itself, or to a rule being added
 * after this project's one long-lived session already exists — both wrong, measured
 * (`docs/tasks/M7/milestone-a-shell-you-can-live-in.adoc`'s own {@code <<m-agenda-group>>}): a
 * cold build with the attribute present works perfectly, and the true trigger is a
 * <em>live session attached at update time</em> — {@code EagerPhreakBuilder$Add.insertLiaFacts}
 * walks every attached session's working memory as the rule is added and queues an agenda item
 * into an agenda group the running session's agenda never created, throwing a raw
 * {@code NullPointerException} either at that moment (a matching fact already live) or later, at
 * {@code fireAllRules()} (no fact live yet at add time). {@link #checkAgendaGroupAttribute} is
 * the same narrow, regex-based pre-check discipline {@link #checkExtendsClause} already
 * established — refusing the attribute outright is `docs/tasks/M7/milestone-a-shell-you-can-
 * live-in.adoc`'s own Design 1, chosen as the milestone's first commit specifically because it
 * requires no session-replacement machinery and closes the crash regardless of whether `US-22`
 * (which needs that machinery to support the attribute for real) ever ships. A second, deliberate
 * departure from `D-6` — the first being `Shell.submitImport`'s `C-20` pre-check — for the
 * identical reason: the engine's own failure here is a crash, not a diagnosable compile error,
 * so deferring to it would mean deferring to a `NullPointerException` naming nothing.
 */
public final class RuleBase implements AutoCloseable {

    private static final String PACKAGE = "shell";
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final Pattern EXTENDS_CLAUSE =
            Pattern.compile("\\bdeclare\\s+\\w+\\s+extends\\s+([\\w.]+)");
    // C-11: attributes appear only in a rule's own header, between "rule" and "when" — a
    // query has no "when" at all, and neither hyphenated word is a legal DRL/Java identifier,
    // so it cannot appear unquoted anywhere else this scan would reach.
    private static final Pattern RULE_HEADER_END = Pattern.compile("\\bwhen\\b");
    private static final Pattern AGENDA_OR_RULEFLOW_GROUP = Pattern.compile("\\b(agenda-group|ruleflow-group)\\b");

    private final KieServices kieServices = KieServices.get();
    private final ReleaseId releaseId;
    private final KieFileSystem fileSystem;
    private final KieContainer container;
    private final KieSession session;
    private final SessionClassLoader classLoader;
    private final Map<String, String> currentContent = new LinkedHashMap<>();
    // US-06. The fully-qualified names of the imports currently in force, so C-7's pre-check can
    // resolve `declare X extends Y` for an imported Y. A supplier, not a snapshot, for the same
    // reason RuleBaseInspector takes one: the set changes under this class's feet. Defaults to
    // none so every caller and test that predates US-06 behaves exactly as it did.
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
    }

    /** Writes a brand new resource. */
    public BuildResult add(String path, String content) {
        return install(List.of(), path, content);
    }

    /**
     * Replaces {@code supersededPath}'s content with a resource at {@code newPath}, as one
     * atomic build (C-8: a fresh {@code KieBuilder}'s {@code buildAll()}, not an incremental
     * one — needed for a declared type whose field count changes, see the class Javadoc).
     * Every snippet gets its own permanent path (D-1), so redefinition is a fresh path
     * superseding an old one, never a rewrite of the same file.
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
        return new BuildResult.Success();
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
     * This project's one {@code KiePackage} (US-28), for {@code RuleBaseInspector} — the same
     * centralising role {@link #factType}/{@link #hasRule}/{@link #hasQuery} already play, so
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
     * Tells this class which imports are in force, so {@link #checkExtendsClause} can resolve a
     * supertype named by its simple name (US-06 — the task this class's own Javadoc has carried
     * since US-07: "once imports are real (US-06) this check needs the active import list too").
     *
     * <p>Measured, {@code declare MyList extends ArrayList} beside {@code import
     * java.util.ArrayList} compiles cleanly at the engine level. Without this, the pre-check
     * would reject it — a false negative on valid DRL, which is worse than the C-7 crash the
     * pre-check exists to prevent, because the engine would have handled it fine.
     */
    public void importsInForce(Supplier<List<String>> activeImports) {
        this.activeImports = activeImports;
    }

    /**
     * Rebuilds the current resource set against {@code candidateClassLoader}, off to the side,
     * and reports whether it still compiles — US-04's answer to C-18, where an appended
     * classpath entry can stop resources that had already built from compiling, and cannot be
     * withdrawn afterwards. The only safe order is therefore: try, then append.
     *
     * <p>Touches nothing live. A second {@code KieFileSystem} under a fresh {@code ReleaseId}
     * receives exactly what {@link #currentContent} holds; no {@code KieContainer} is created,
     * nothing is promoted, and {@code currentContent} is not written to — so unlike
     * {@link #install}, there is nothing here to compensate. The engine's own console output
     * is captured for the duration like every other build (C-5).
     *
     * <p>The candidate build sees the same content the live one would, so its verdict is the
     * live build's verdict — with one caveat worth stating rather than hiding: it is a
     * <em>different</em> {@code KieBuilder} over a <em>different</em> {@code ReleaseId}, so it
     * cannot observe anything the live build's own accumulated state would contribute. C-8's
     * fix is what makes this sound: every live build is already a fresh {@code KieBuilder} over
     * the whole file system, so there is no accumulated state for the candidate to be missing.
     */
    public BuildResult probeWith(ClassLoader candidateClassLoader) {
        return probeContent(currentContent, candidateClassLoader,
                "an internal error occurred rebuilding the session against this classpath entry");
    }

    /**
     * Rebuilds {@link #currentContent} with {@code pathsToRemove} removed and
     * {@code newPath} → {@code newContent} overlaid, off to the side, over the <em>live</em>
     * classloader — a content question, not a classpath one, so unlike {@link #probeWith} this
     * never needs a different classloader (D-11/D-15 unaffected). Open Question 12's bounded
     * retirement of US-14's D-5 deviation: proves a {@code declare} redefinition compiles
     * <em>before</em> C-13 forces the live session to retract anything for it, in a place a
     * failure costs nothing, because nothing here is ever promoted.
     *
     * <p><b>{@link #checkExtendsClause} runs first, exactly as {@link #install} runs it —
     * measured, not assumed.</b> A bare {@code buildAll()} with no such guard throws a raw
     * {@code NullPointerException} for an unresolvable {@code extends} clause (C-7's own shape),
     * which would reintroduce for this candidate build the exact crash US-14 already fixed for
     * the live one.
     *
     * <p>Otherwise identical to {@link #probeWith}: same "touches nothing live" property, same
     * console capture, same C-8 reasoning for why the candidate's verdict is the live build's
     * verdict — measured to hold for a plain {@code declare} redefinition specifically
     * (`docs/tasks/M4/open-question-12.adoc`), not merely assumed by analogy with the classpath
     * case.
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
     * {@link #probeReplacement} generalized from one changed resource to several at once — a
     * third instance of the same "probe before mutating" discipline C-18 and Open Question 12
     * already established, reusing the identical {@link #probeContent} machinery both funnel
     * through (US-11: redefining or adding a global rewrites every active rule and query
     * resource under a new preamble, and a rewrite that would fail must be known <em>before</em>
     * any of the batch — including the global's own resource — touches the live session; a
     * failure discovered only partway through a live sequential commit would leave some
     * resources rewritten and others stale, which is the exact "two live resources, conflicting
     * declarations" hazard this project already refuses to leave the compiler to arbitrate).
     *
     * <p>Unlike {@link #probeReplacement}, this does not run {@link #checkExtendsClause}: no
     * caller of this method rewrites a {@code declare} resource (D-13's own carve-out excludes
     * declared types from preamble invalidation), so there is no {@code extends} clause among
     * {@code newContentByPath}'s values for C-7 to reach.
     *
     * @param pathsToRemove every resource being superseded — the old path of a global being
     *         redefined, and the old path of every rule/query resource being rewritten
     * @param newContentByPath every new path (D-1: a fresh one per rewritten resource) mapped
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
     * {@code candidateClassLoader}, with no {@code KieContainer} created and nothing promoted —
     * so there is nothing here to compensate, unlike {@link #install}. {@code
     * internalErrorMessage} is the caller's own wording for C-7's "no one resource to blame"
     * fallback (P-10: a classpath entry and a redefinition are different things to have gone
     * wrong, and the message should say which).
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
            } catch (RuntimeException e) {
                // C-7's shape, for a build nobody asked for by typing a snippet: there is no
                // one resource to blame, so the whole attempt is reported as the failure.
                return List.of(new BuildFailure(internalErrorMessage, "", 0, null));
            }
        });

        return failures.isEmpty() ? new BuildResult.Success() : new BuildResult.Rejected(failures);
    }

    public SessionClassLoader classLoader() {
        return classLoader;
    }

    /**
     * The classloader every declared type's generated class is actually loaded through — D-15's
     * "{@code DefaultInternalTypesClassLoader}" — deliberately not {@link #classLoader()}: D-11
     * documents that the append-only {@code SessionClassLoader} returned there cannot load a
     * declared type at all. Derived from whichever declared type happens to be found first,
     * since D-15 verified every declared type shares the one instance. Before any type is
     * declared there is nothing for a caller to resolve by simple name anyway, so any
     * classloader that can still see the JDK is a harmless placeholder.
     */
    public ClassLoader declaredTypeClassLoader() {
        KiePackage kiePackage = session.getKieBase().getKiePackage(PACKAGE);
        if (kiePackage == null || kiePackage.getFactTypes().isEmpty()) {
            return RuleBase.class.getClassLoader();
        }
        return kiePackage.getFactTypes().iterator().next().getFactClass().getClassLoader();
    }

    @Override
    public void close() {
        session.dispose();
        try {
            classLoader.close();
        } catch (IOException e) {
            // nothing meaningful to recover: the session is already disposed and the process
            // is done with this class loader either way.
        }
    }

    // ------------------------------------------------------------------------- the protocol

    private BuildResult install(List<String> pathsToRemove, String newPath, String newContent) {
        Optional<BuildFailure> supertypeProblem = checkExtendsClause(newPath, newContent);
        if (supertypeProblem.isPresent()) {
            // nothing has touched the KieFileSystem yet — nothing to compensate.
            return new BuildResult.Rejected(List.of(supertypeProblem.get()));
        }
        Optional<BuildFailure> agendaGroupProblem = checkAgendaGroupAttribute(newPath, newContent);
        if (agendaGroupProblem.isPresent()) {
            // nothing has touched the KieFileSystem yet — nothing to compensate.
            return new BuildResult.Rejected(List.of(agendaGroupProblem.get()));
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
        return new BuildResult.Success();
    }

    /**
     * Phase one and two, guarded against every failure shape (C-5, C-7) — and with the
     * engine's own console output captured for the duration, never let through to the real
     * {@code System.out}/{@code System.err}. The engine prints compilation errors on its own
     * initiative, outside any API (C-5); left alone, that print can surface at an
     * unpredictable point relative to whatever the shell itself is reporting for a different,
     * unrelated operation, and contradicts it on screen. The actual failure information is
     * read from the {@code Message} API regardless — this capture exists purely to keep the
     * engine off the terminal, not as a diagnostic source.
     *
     * <p>Phase one is a brand new {@code KieBuilder}'s {@code buildAll()} over the whole
     * {@code KieFileSystem}, not the single, reused, incrementally-updated builder the
     * original design used (C-8, class Javadoc). {@code paths} is no longer what phase one
     * builds — {@code buildAll()} always covers everything currently in the file system — but
     * callers still pass it, both to name the resource an internal-error fallback should
     * blame and because phase two's compensation still needs to know what it touched.
     */
    private Attempt build(List<String> paths) {
        return withConsoleCaptured(() -> {
            Results phase1;
            try {
                phase1 = kieServices.newKieBuilder(fileSystem, classLoader).buildAll().getResults();
            } catch (RuntimeException e) {
                // C-7: the message itself names nothing useful — that is exactly why
                // checkExtendsClause exists. This catch is defence in depth for whatever
                // pattern it does not anticipate.
                return new Attempt(List.of(new BuildFailure(
                        "an internal error occurred compiling this snippet",
                        paths.getLast(), 0, null)));
            }
            List<BuildFailure> phase1Failures = toFailures(phase1.getMessages(Message.Level.ERROR));
            if (!phase1Failures.isEmpty()) {
                return new Attempt(phase1Failures);
            }

            Results phase2 = container.updateToVersion(releaseId);
            List<BuildFailure> phase2Failures =
                    phase2 == null ? List.of() : toFailures(phase2.getMessages(Message.Level.ERROR));
            return new Attempt(phase2Failures);
        });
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
     * {@code KieBuilder} (C-8) sees only that restoration, never the failed attempt — not only
     * the {@code KieFileSystem}'s staged content. Without this, the next unrelated build
     * silently reprocesses the failed resource and is rejected for a problem that has nothing
     * to do with it (verified against raw Drools before this method was written).
     */
    private void compensate() {
        withConsoleCaptured(() -> {
            kieServices.newKieBuilder(fileSystem, classLoader).buildAll();
            container.updateToVersion(releaseId);
            return null;
        });
    }

    /**
     * {@code Message.getColumn()} is part of the API but is not useful: verified to always
     * return 0 for every real error class this project produces. No column is reported here;
     * {@code DiagnosticMapper} (task T6) omits the caret entirely for these rather than
     * drawing one in the wrong place — recovering a column heuristically from the message
     * text is deferred (solution-design.adoc Open Question 11), not built.
     */
    private List<BuildFailure> toFailures(List<Message> messages) {
        return messages.stream()
                .map(m -> new BuildFailure(m.getText(), m.getPath(), m.getLine(), null))
                .toList();
    }

    // ------------------------------------------------------------------- C-7's narrow pre-check

    private Optional<BuildFailure> checkExtendsClause(String path, String content) {
        Matcher matcher = EXTENDS_CLAUSE.matcher(content);
        if (!matcher.find()) {
            return Optional.empty();
        }
        String supertype = matcher.group(1);
        if (isResolvableSupertype(supertype)) {
            return Optional.empty();
        }

        // Unlike a Message-based failure, the exact position of the offending name is known
        // here — it is what the regex just matched — so the diagnostic can carry a real
        // column, not a heuristic one (DiagnosticMapper, task T6, computes those instead).
        int nameStart = matcher.start(1);
        String beforeName = content.substring(0, nameStart);
        int line = 1 + (int) beforeName.chars().filter(c -> c == '\n').count();
        int lastNewline = beforeName.lastIndexOf('\n');
        int column = nameStart - lastNewline;

        return Optional.of(new BuildFailure(
                "cannot resolve supertype '" + supertype
                        + "': it is not a declared type and is not resolvable on the classpath",
                path, line, column));
    }

    // ---------------------------------------------------------------------- C-11's narrow pre-check

    /**
     * Refuses {@code agenda-group}/{@code ruleflow-group} before the resource ever reaches the
     * builder — the class Javadoc's own C-11 section explains why. Scoped to the text before
     * the first {@code when}, the same "narrow, regex-based, not a parser" discipline
     * {@link #checkExtendsClause} already established (D-6): a query has no {@code when} at
     * all, so this never scans query text, and a {@code declare}/{@code global}/{@code import}/
     * {@code function} resource never contains {@code when} either.
     */
    private Optional<BuildFailure> checkAgendaGroupAttribute(String path, String content) {
        Matcher headerEnd = RULE_HEADER_END.matcher(content);
        if (!headerEnd.find()) {
            return Optional.empty();
        }
        String header = content.substring(0, headerEnd.start());
        Matcher attribute = AGENDA_OR_RULEFLOW_GROUP.matcher(header);
        if (!attribute.find()) {
            return Optional.empty();
        }

        String name = attribute.group(1);
        int nameStart = attribute.start(1);
        String beforeName = content.substring(0, nameStart);
        int line = 1 + (int) beforeName.chars().filter(c -> c == '\n').count();
        int lastNewline = beforeName.lastIndexOf('\n');
        int column = nameStart - lastNewline;

        return Optional.of(new BuildFailure(
                "'" + name + "' is not supported: a rule carrying it crashes the engine when a "
                        + "matching fact is fired over (C-11) — remove the attribute",
                path, line, column));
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

    /** Whether an import in force ends in {@code .name} — US-06, see {@link #importsInForce}. */
    private boolean isImported(String simpleName) {
        return activeImports.get().stream()
                .anyMatch(imported -> imported.endsWith("." + simpleName) && classExists(imported));
    }

    private boolean classExists(String fullyQualifiedName) {
        try {
            Class.forName(fullyQualifiedName, false, classLoader);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------------------- results

    private record Attempt(List<BuildFailure> failures) {
    }

    public sealed interface BuildResult {
        record Success() implements BuildResult {}

        record Rejected(List<BuildFailure> failures) implements BuildResult {}
    }

    /**
     * A build failure in the engine's own coordinates — not yet located in the user's text.
     * {@code DiagnosticMapper} (task T6) subtracts the preamble's line count (C-4) and
     * inverts {@code path} back to a {@code SnippetId} (via {@code ResourceNamer}) to
     * produce a diagnostic the user can act on; this type deliberately does not attempt
     * either translation.
     *
     * <p>{@code path} is read from {@code Message.getPath()} for an engine-reported
     * failure — verified accurate even when one incremental build touches several
     * resources (a {@link #replace} spans two) — or is the new resource's own path for
     * {@link #checkExtendsClause}'s manufactured diagnostic, since that is where the
     * offending {@code extends} clause lives.
     *
     * <p>{@code column} is present only for that same manufactured diagnostic, where the
     * offending name's exact position is known rather than guessed. Every other failure
     * carries {@code OptionalInt.empty()} — verified that {@code Message.getColumn()}
     * always reports 0, so reporting it as a real column would be inventing one, which
     * P-10 and this class's Javadoc both rule out.
     */
    public record BuildFailure(String message, String path, int line, @Nullable Integer column) {
    }
}
