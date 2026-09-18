package dev.kierat.drlshell.acceptance;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.SessionRegistry;
import dev.kierat.drlshell.SessionRouter;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.Connector;

/**
 * State shared between step classes for {@code features/many-sessions.feature} - the
 * {@link SessionRouter}-level counterpart to {@link ShellFixture}, since these scenarios need
 * the registry {@link Shell} itself is deliberately never handed.
 * A fresh {@link SessionRegistry}/{@link SessionRouter} per scenario, same as {@code
 * ShellFixture}'s own fresh {@link Shell}.
 */
public class SessionRouterFixture {

    private final SessionRegistry registry = new SessionRegistry(() -> SessionRouter.SUBCOMMAND_NAMES);
    private final SessionRouter router = new SessionRouter(registry);
    private @Nullable Outcome lastOutcome;

    public SessionRegistry registry() {
        return registry;
    }

    public void submit(String line) {
        lastOutcome = router.execute(line).orElse(null);
    }

    /** {@code US-56}'s own steps need a {@code FakeConnector} - {@link SessionRouter}'s own public seam for it. */
    public void registerConnector(Connector connector) {
        router.registerConnector(connector);
    }

    public Outcome lastOutcome() {
        if (lastOutcome == null) {
            throw new IllegalStateException("nothing submitted yet");
        }
        return lastOutcome;
    }
}
