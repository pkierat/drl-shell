package dev.kierat.drlshell.jdi.fixture;

import java.time.DayOfWeek;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;

import org.kie.api.KieServices;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieContainer;
import org.kie.api.runtime.KieSession;

/**
 * A test-only program holding one
 * {@link KieSession}, used by exactly one thread, doing a fixed-period unit of work and checking
 * its own invariant - the working-memory fact count matches this class's own idea of what is
 * live - after every one. Never started directly by a build step; {@link FixtureServiceHandle}
 * launches it under {@code -agentlib:jdwp} and every later task in this module attaches to the
 * instance it starts.
 *
 * <p>This class is itself the object every read/write test measures against - it is the oracle,
 * since it is what built the session. It never
 * imports anything from {@code dev.kierat.drlshell.jdi} - it is a plain Drools
 * program, indistinguishable from anything a real deployment would run, which is the entire
 * point of testing against it rather than against a mock.
 */
public final class FixtureService {

    private static final String DRL_PACKAGE = "fixture";
    private static final int DEFAULT_WINDOW = 50;
    private static final long DEFAULT_PERIOD_MILLIS = 20;
    private static final long DEFAULT_ACTIVE_FOR_MILLIS = Long.MAX_VALUE;

    /** Constant, so a test reading a frozen fact back has an oracle it can name literally. */
    private static final int SCORE = 42;
    private static final DayOfWeek DAY = DayOfWeek.MONDAY;

    private final KieSession session;
    private final FactType personType;
    private final FactType personIdType;
    private final Deque<Object> window = new ArrayDeque<>();
    private final int windowSize;
    private final long periodMillis;
    private final long activeForMillis;
    private final boolean tickWhenQuiescent;
    // A second type of fact, for a scenario that needs one: inserted once, by this process itself,
    // the first time the active window has closed, so the fact-count check doOneUnitOfWork makes
    // never sees it. From outside it cannot be done in time: measured, this JVM's debug agent does
    // not accept a second debugger within 10 s of the first detaching.
    private final @Nullable String closingFact;
    private boolean closingFactInserted;
    private long activeWindowStartNanos;
    private final Random random = new Random(42);

    private final AtomicLong unitsCompleted = new AtomicLong();
    private final AtomicLong violations = new AtomicLong();

    private volatile boolean stopRequested;

    public static void main(String[] args) throws Exception {
        long periodMillis = args.length > 0 ? Long.parseLong(args[0]) : DEFAULT_PERIOD_MILLIS;
        int windowSize = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_WINDOW;
        long activeForMillis = args.length > 2 ? Long.parseLong(args[2]) : DEFAULT_ACTIVE_FOR_MILLIS;
        boolean tickWhenQuiescent = args.length > 3 && Boolean.parseBoolean(args[3]);
        String closingFact = args.length > 4 ? args[4] : null;

        FixtureService service =
                new FixtureService(periodMillis, windowSize, activeForMillis, tickWhenQuiescent, closingFact);
        Runtime.getRuntime().addShutdownHook(new Thread(service::reportFinalState));

        // Stopped by stdin closing (EOF), not by a signal: measured directly that
        // Process.destroy() (SIGTERM) does not reliably reach this JVM's own shutdown hooks in
        // every environment this fixture runs in, even though a raw `kill -TERM` against the
        // identical process does - a real, unexplained discrepancy between the two, not a bug in
        // shutdown-hook registration. Watching stdin sidesteps OS signal delivery entirely: the
        // harness closes the child's stdin to ask this process to stop, main() returns normally
        // once it does, and the JVM's own ordinary (non-signal) shutdown path runs the hook
        // above every time.
        Thread stdinWatcher = new Thread(() -> {
            try {
                while (System.in.read() >= 0) {
                    // keep draining until EOF; any byte or the stream closing both mean "stop"
                }
            } catch (java.io.IOException e) {
                // the pipe is gone - same as EOF for this purpose
            }
            service.stopRequested = true;
        });
        stdinWatcher.setDaemon(true);
        stdinWatcher.start();

        System.out.println("fixture-ready pid=" + ProcessHandle.current().pid());
        System.out.flush();
        service.runForever();
    }

    private FixtureService(long periodMillis, int windowSize, long activeForMillis, boolean tickWhenQuiescent,
            @Nullable String closingFact) {
        this.closingFact = closingFact;
        this.periodMillis = periodMillis;
        this.windowSize = windowSize;
        this.activeForMillis = activeForMillis;
        this.tickWhenQuiescent = tickWhenQuiescent;

        KieServices kieServices = KieServices.get();
        KieFileSystem fileSystem = kieServices.newKieFileSystem();
        // The oracle: one rule (with non-default salience and no-loop, and an agenda group
        // it is never given focus for - so it matches but never fires, keeping every consequence
        // out of the fixture's own invariant checks entirely), one query, one global. All three
        // exist purely so JdiEngine's rules()/queries()/globals()/pendingActivations() have a
        // real, non-empty value to read - the fixture is the oracle for what those primitives
        // ought to answer, the same discipline the facts already follow.
        fileSystem.write("src/main/resources/fixture/person.drl", """
                package fixture;

                import java.time.DayOfWeek;

                global String label;

                // Person carries a field of every shape a frozen read has to render, because
                // renderStructural is reached with no thread and so cannot invoke toString() on
                // any of them: a String, a primitive, a *boxed* primitive, an enum constant, and
                // a genuine object. `id` closes a cycle back to the Person that owns it - the
                // one shape a depth bound alone would render twice over rather than name. None
                // of this changes the fixture's own invariant: a PersonId is referenced by a
                // fact and never inserted as one, so getFactCount() still counts Persons alone.
                declare Person
                    name  : String
                    age   : int
                    score : Integer
                    day   : DayOfWeek
                    id    : PersonId
                end

                declare PersonId
                    value  : String
                    owner  : Person
                    parent : PersonId
                end

                rule "grownups"
                    salience 5
                    no-loop true
                    agenda-group "reporting"
                when
                    $p : Person(age >= 18)
                then
                    // never fires: "reporting" is never given focus - a pending activation only
                end

                query "adults"
                    $p : Person(age >= 18)
                end

                rule "echo"
                    no-loop true
                when
                    $p : Person(name == "echo-trigger")
                then
                    // Park's own regression oracle for nested operations. Deliberately in the
                    // *default* agenda group - fired automatically by the fixture's own independent
                    // fireAllRules() tick, never by anything a test explicitly invokes, since an
                    // event this module's own invocation causes is generated (if at all) only
                    // after the invoking park's own request is re-enabled - too late to be
                    // mistaken for anything. update() from inside a consequence brackets its own
                    // startOperation/endOperation, nested inside the tick's own fireAllRules()
                    // call - the exact StatefulKnowledgeSessionForRHS delegate path a rule's own
                    // consequence reaches. Never changes the Person window, so it never touches
                    // the fixture's own invariant.
                    update($p);
                end
                """);
        kieServices.newKieBuilder(fileSystem).buildAll();
        KieContainer container = kieServices.newKieContainer(kieServices.getRepository().getDefaultReleaseId());
        this.session = container.newKieSession();
        this.session.setGlobal("label", "fixture");
        this.personType = session.getKieBase().getFactType(DRL_PACKAGE, "Person");
        this.personIdType = session.getKieBase().getFactType(DRL_PACKAGE, "PersonId");

        // Started here, not as a field initializer: buildAll()/newKieSession() above can itself
        // take a second or more (compiler warmup), and a short activeForMillis measured from
        // before that would elapse before the first unit of work ever ran - measured first-hand,
        // as attach() refusing every short-activeForMillis fixture with "never quiesced".
        this.activeWindowStartNanos = System.nanoTime();
    }

    /**
     * The unit of work the original safety measurement used, promoted to a fixture.
     * {@code activeForMillis} lets a test drive a fixture that quiesces on purpose after an
     * initial active window - long enough to satisfy attach's own preflight, short enough that
     * the test does not wait forever for the "an idle service is reported, not hung on" scenario.
     * Every fixture is active forever by default.
     *
     * <p>Past that window, {@code tickWhenQuiescent} decides what "quiescent" means: {@code
     * false} (the default) stops calling any session method at all, which is what an idle-service
     * scenario needs - a genuinely silent target offers no park, ever again, since there
     * is no further {@code endOperation} exit to catch. {@code true} keeps calling {@code
     * fireAllRules()} on the same period forever instead - on its own it fires nothing and changes
     * no fact, since {@code grownups} sits in an agenda group never given focus and {@code echo}
     * matches only a Person a test inserts by that name, but it is a top-level operation ({@code
     * FIRE}) that still brackets {@code startOperation}/{@code endOperation} and so still offers a park.
     * <b>{@code getFactCount()} was tried first and does not work for this</b> - measured
     * directly against {@code drools-kiesession}'s own sources: it reads {@code
     * getObjectStore().size()} directly, with no operation bracket at all, so calling it
     * repeatedly from this loop never raises a single {@code endOperation} exit event. Not every
     * session method offers a park - only the ones that call {@code startOperation}/{@code
     * endOperation} do, and that is a fact about each method, not about how often it is called.
     */
    private void runForever() {
        while (!stopRequested) {
            try {
                Thread.sleep(periodMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (elapsedMillis() < activeForMillis) {
                doOneUnitOfWork();
                continue;
            }
            if (closingFact != null && !closingFactInserted) {
                session.insert(closingFact);
                closingFactInserted = true;
            }
            if (tickWhenQuiescent) {
                session.fireAllRules();
            }
        }
    }

    private long elapsedMillis() {
        return (System.nanoTime() - activeWindowStartNanos) / 1_000_000;
    }

    private void doOneUnitOfWork() {
        try {
            Object person = personType.newInstance();
            String name = "p" + unitsCompleted.get();
            personType.set(person, "name", name);
            personType.set(person, "age", random.nextInt(100));
            personType.set(person, "score", SCORE);
            personType.set(person, "day", DAY);
            // Three deep on purpose: the frozen renderer expands a bounded number of levels
            // and names the rest rather than walking a domain model forever, so the fixture has
            // to be deeper than that bound for a test to see where it stops.
            Object grandparent = personIdType.newInstance();
            personIdType.set(grandparent, "value", "id-" + name + "^2");
            Object parent = personIdType.newInstance();
            personIdType.set(parent, "value", "id-" + name + "^1");
            personIdType.set(parent, "parent", grandparent);
            Object id = personIdType.newInstance();
            personIdType.set(id, "value", "id-" + name);
            personIdType.set(id, "owner", person);
            personIdType.set(id, "parent", parent);
            personType.set(person, "id", id);
            session.insert(person);
            window.addLast(person);
            while (window.size() > windowSize) {
                Object oldest = window.removeFirst();
                session.delete(session.getFactHandle(oldest));
            }
            session.fireAllRules();

            long expected = window.size();
            long actual = session.getFactCount();
            if (actual != expected) {
                violations.incrementAndGet();
            }
        } catch (Exception e) {
            violations.incrementAndGet();
        } finally {
            unitsCompleted.incrementAndGet();
        }
    }

    private void reportFinalState() {
        System.out.println("fixture-stopped units=" + unitsCompleted.get() + " violations=" + violations.get());
        System.out.flush();
    }
}
