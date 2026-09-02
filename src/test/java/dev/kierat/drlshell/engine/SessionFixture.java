package dev.kierat.drlshell.engine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.kie.api.KieServices;
import org.kie.api.builder.KieBuilder;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.Message;
import org.kie.api.builder.ReleaseId;
import org.kie.api.builder.Results;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieContainer;
import org.kie.api.runtime.KieSession;
import org.kie.internal.builder.IncrementalResults;
import org.kie.internal.builder.InternalKieBuilder;

/**
 * Minimal rig for the engine-contract tests: one resource per snippet in an in-memory
 * {@code KieFileSystem}, incremental rebuilds, and one live session (D-1, D-2).
 *
 * <p>Deliberately primitive. It exposes the two build phases separately rather than
 * implementing the two-phase commit, because the commit protocol is what
 * {@link BuildErrorPhaseTest} is testing - a harness that performed it would leave the
 * tests asserting against themselves.
 *
 * <p>Each instance takes a distinct {@code ReleaseId}: {@code KieServices} holds a
 * process-wide repository, and tests sharing a release id would see each other's rule bases.
 */
final class SessionFixture implements AutoCloseable {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final KieServices kieServices = KieServices.get();
    private final ReleaseId releaseId;
    private final KieFileSystem fileSystem;

    private KieBuilder builder;
    private KieContainer container;
    private KieSession session;

    SessionFixture() {
        this.releaseId = kieServices.newReleaseId(
                "dev.kierat.test", "session-" + SEQUENCE.incrementAndGet(), "1.0.0");
        this.fileSystem = kieServices.newKieFileSystem();
        this.fileSystem.generateAndWritePomXML(releaseId);
    }

    /** Writes a snippet resource. One definition per resource, per C-2. */
    SessionFixture write(String snippet, String drl) {
        fileSystem.write(pathOf(snippet), drl);
        return this;
    }

    void delete(String snippet) {
        fileSystem.delete(pathOf(snippet));
    }

    /** Initial full build. Returns the error messages, empty when clean. */
    List<Message> buildAll() {
        builder = kieServices.newKieBuilder(fileSystem).buildAll();
        List<Message> errors = builder.getResults().getMessages(Message.Level.ERROR);
        if (errors.isEmpty()) {
            container = kieServices.newKieContainer(releaseId);
        }
        return errors;
    }

    /** Phase one: incremental compilation of a single resource. Nothing is promoted. */
    IncrementalResults incrementalBuild(String snippet) {
        return ((InternalKieBuilder) builder).createFileSet(pathOf(snippet)).build();
    }

    /** Phase two: promote the built version so the live session sees it. */
    Results promote() {
        return container.updateToVersion(releaseId);
    }

    /**
     * The rebuild protocol {@link RuleBase} itself uses (C-8's own fix): a brand new
     * {@code KieBuilder}'s {@code buildAll()} over the whole file system, promoted into the one
     * live {@code KieContainer} - never {@link #incrementalBuild}'s single-resource phase-one
     * build, and never a second {@code KieContainer}, which would leave {@link #session}
     * belonging to the one just discarded.
     *
     * <p>A test whose subject is what a <em>live</em> session sees after a resource is added or
     * removed has to use this rather than {@link #buildAll}: the two phases are separate here
     * precisely so {@link BuildErrorPhaseTest} can assert on them separately, but a test about
     * live-session behaviour wants the whole protocol in one call, exactly as the shell runs it.
     */
    Results rebuildAndPromote() {
        builder = kieServices.newKieBuilder(fileSystem).buildAll();
        return container.updateToVersion(releaseId);
    }

    KieSession newSession() {
        session = container.newKieSession();
        return session;
    }

    KieSession session() {
        return session;
    }

    FactType factType(String name) {
        return session.getKieBase().getFactType("shell", name);
    }

    boolean hasRule(String name) {
        return session.getKieBase().getRule("shell", name) != null;
    }

    boolean hasQuery(String name) {
        return session.getKieBase().getQuery("shell", name) != null;
    }

    /**
     * Resource paths mirror the DRL package, which {@code KieBuilder} expects: a resource
     * whose folder does not match its {@code package} declaration draws a warning on every
     * single build. {@code ResourceNamer} in the shell proper has to do the same.
     */
    String pathOf(String snippet) {
        return "src/main/resources/shell/" + snippet + ".drl";
    }

    /**
     * Runs {@code action} with the process streams captured, returning whatever it wrote.
     *
     * <p>The engine reports some compilation failures by printing them itself rather than
     * through any API (C-5), so a test that means to assert on that has to look here. It is
     * also what keeps the surefire log readable.
     */
    static String capturingConsole(Runnable action) {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setOut(sink);
            System.setErr(sink);
            action.run();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }

    /**
     * {@link #capturingConsole}'s variant for an action that produces a value - the engine
     * prints on its own initiative during a build (C-5), so a test that wants the build's
     * {@code Message}s still has to keep that print off the surefire log.
     */
    static <T> T capturingConsoleReturning(java.util.function.Supplier<T> action) {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setOut(sink);
            System.setErr(sink);
            return action.get();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
    }

    @Override
    public void close() {
        if (session != null) {
            session.dispose();
        }
    }
}
