package dev.kierat.drlshell.jdi.fixture;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

import org.kie.api.KieServices;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieContainer;
import org.kie.api.runtime.KieSession;

/**
 * {@code T-1} of {@code docs/tasks/M20/jdi-machinery.adoc}: a test-only program holding one
 * {@link KieSession}, used by exactly one thread, doing a fixed-period unit of work and checking
 * its own invariant - the working-memory fact count matches this class's own idea of what is
 * live - after every one. Never started directly by a build step; {@link FixtureServiceHandle}
 * launches it under {@code -agentlib:jdwp} and every later task in this module attaches to the
 * instance it starts.
 *
 * <p>This class is itself the object every read/write test measures against - it is the oracle,
 * since it is what built the session ({@code T-6}'s own "the fixture is the oracle"). It never
 * imports anything from {@code dev.kierat.drlshell.jdi} - it is a plain Drools
 * program, indistinguishable from anything a real deployment would run, which is the entire
 * point of testing against it rather than against a mock.
 */
public final class FixtureService {

    private static final String DRL_PACKAGE = "fixture";
    private static final int DEFAULT_WINDOW = 50;
    private static final long DEFAULT_PERIOD_MILLIS = 20;
    private static final long DEFAULT_ACTIVE_FOR_MILLIS = Long.MAX_VALUE;

    private final KieSession session;
    private final FactType personType;
    private final Deque<Object> window = new ArrayDeque<>();
    private final int windowSize;
    private final long periodMillis;
    private final long activeForMillis;
    private final long startNanos = System.nanoTime();
    private final Random random = new Random(42);

    private final AtomicLong unitsCompleted = new AtomicLong();
    private final AtomicLong violations = new AtomicLong();

    private volatile boolean stopRequested;

    public static void main(String[] args) throws Exception {
        long periodMillis = args.length > 0 ? Long.parseLong(args[0]) : DEFAULT_PERIOD_MILLIS;
        int windowSize = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_WINDOW;
        long activeForMillis = args.length > 2 ? Long.parseLong(args[2]) : DEFAULT_ACTIVE_FOR_MILLIS;

        FixtureService service = new FixtureService(periodMillis, windowSize, activeForMillis);
        Runtime.getRuntime().addShutdownHook(new Thread(service::reportFinalState));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> service.stopRequested = true));

        System.out.println("fixture-ready pid=" + ProcessHandle.current().pid());
        System.out.flush();
        service.runForever();
    }

    private FixtureService(long periodMillis, int windowSize, long activeForMillis) {
        this.periodMillis = periodMillis;
        this.windowSize = windowSize;
        this.activeForMillis = activeForMillis;

        KieServices kieServices = KieServices.get();
        KieFileSystem fileSystem = kieServices.newKieFileSystem();
        fileSystem.write("src/main/resources/fixture/person.drl", """
                package fixture;

                declare Person
                    name : String
                    age  : int
                end
                """);
        kieServices.newKieBuilder(fileSystem).buildAll();
        KieContainer container = kieServices.newKieContainer(kieServices.getRepository().getDefaultReleaseId());
        this.session = container.newKieSession();
        this.personType = session.getKieBase().getFactType(DRL_PACKAGE, "Person");
    }

    /**
     * The unit of work {@code Q-18}'s own safety measurement used, promoted to a fixture.
     * {@code activeForMillis} lets a test drive a fixture that quiesces on purpose after an
     * initial active window - long enough to satisfy attach's own preflight, short enough that
     * the test does not wait forever for {@code T-4}'s own "an idle service is reported, not
     * hung on" scenario. Every fixture is active forever by default.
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
            }
        }
    }

    private long elapsedMillis() {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private void doOneUnitOfWork() {
        try {
            Object person = personType.newInstance();
            personType.set(person, "name", "p" + unitsCompleted.get());
            personType.set(person, "age", random.nextInt(100));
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
