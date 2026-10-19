package dev.kierat.drlshell.jdi.acceptance;

import java.io.IOException;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.SessionRegistry;
import dev.kierat.drlshell.SessionRouter;
import dev.kierat.drlshell.jdi.JdiConnector;
import dev.kierat.drlshell.jdi.fixture.FixtureServiceHandle;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * One scenario's world: a fixture service in its own JVM, holding a known number of facts, and a
 * shell whose router has this module's {@link JdiConnector} registered - attached with {@code
 * /connect} the way an author attaches, so every line goes through the router, the command and the
 * transport that ship.
 */
public class ListingFixture {

    private static final TextRenderer.Options PLAIN =
            new TextRenderer.Options(false, false, TextRenderer.DEFAULT_TABLE_WIDTH);

    private final SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES);
    private final SessionRouter router = new SessionRouter(registry);
    private @Nullable FixtureServiceHandle service;
    private @Nullable Outcome lastOutcome;
    private long settledAtNanos;

    public ListingFixture() {
        router.registerConnector(new JdiConnector());
    }

    /**
     * Starts a service that inserts {@code facts} {@code Person} facts and then stops changing:
     * either still working ({@code busy}, so it offers a park) or gone quiet (read frozen).
     */
    public void startService(int facts, boolean busy, @Nullable String closingString) throws IOException {
        long periodMillis = 1;
        long activeForMillis = facts * periodMillis + 1000;
        service = FixtureServiceHandle.start(periodMillis, facts, activeForMillis, busy, closingString);
        settledAtNanos = System.nanoTime() + (activeForMillis + 1500) * 1_000_000;
    }

    /**
     * Attaches while the service is still working, as an author does, and returns once it has
     * stopped changing, so every count a scenario asserts is exact. Attaching to a service that is
     * already quiet would leave the transport without its rule-base metadata, which it reads once,
     * at attach - a quiet service's declared types would then be unknown to the shell.
     */
    public void attach() throws InterruptedException {
        submit("/connect 127.0.0.1:" + service().port() + " --mode read-only --connector jdi");
        if (!(lastOutcome instanceof Outcome.Attached attached)) {
            throw new IllegalStateException("could not attach: " + rendered());
        }
        // /connect leaves the current session where it was; an author switches with /session.
        registry.switchTo(attached.id());
        // An interactive shell waits for a service forever by default (US-60), which against a
        // quiet one never ends. Bounded here so a regression fails the scenario instead of hanging
        // the build; a scenario that means to reach a quiet service's frozen read says so itself.
        submit("/set wait 30s");
        long remainingNanos = settledAtNanos - System.nanoTime();
        if (remainingNanos > 0) {
            Thread.sleep(remainingNanos / 1_000_000);
        }
    }

    public void submit(String line) {
        lastOutcome = router.execute(line).orElse(null);
    }

    public Outcome lastOutcome() {
        if (lastOutcome == null) {
            throw new IllegalStateException("nothing submitted yet");
        }
        return lastOutcome;
    }

    public String rendered() {
        return TextRenderer.render(lastOutcome(), PLAIN).orElse("");
    }

    public void close() {
        registry.list().forEach(entry -> entry.shell().close());
        if (service != null) {
            service.close();
        }
    }

    private FixtureServiceHandle service() {
        if (service == null) {
            throw new IllegalStateException("no service started");
        }
        return service;
    }
}
