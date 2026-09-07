package dev.kierat.drlshell.fixtures;

import java.util.Set;

import dev.kierat.drlshell.spi.Connector;
import dev.kierat.drlshell.spi.Engine;

/**
 * {@code Q-14}'s own obligation: this repository ships no concrete connector, only a fake one to
 * prove the <em>shell</em> behaves correctly against an SPI implementation - nothing here proves
 * anything about a real connector to a real JVM. Configurable per test: which modes it offers,
 * what it attaches to, and whether it refuses outright.
 */
public final class FakeConnector implements Connector {

    private final String name;
    private final Set<Mode> supportedModes;
    private final Engine engineToAttach;
    private final String refusalReason;

    private FakeConnector(String name, Set<Mode> supportedModes, Engine engineToAttach, String refusalReason) {
        this.name = name;
        this.supportedModes = supportedModes;
        this.engineToAttach = engineToAttach;
        this.refusalReason = refusalReason;
    }

    /** Attaches successfully, offering both modes, handing back {@code engine} every time. */
    public static FakeConnector attaching(String name, Engine engine) {
        return new FakeConnector(name, Set.of(Mode.READ_ONLY, Mode.READ_WRITE), engine, null);
    }

    /** Attaches successfully, but only ever in {@link Mode#READ_ONLY}. */
    public static FakeConnector readOnlyOnly(String name, Engine engine) {
        return new FakeConnector(name, Set.of(Mode.READ_ONLY), engine, null);
    }

    /** Refuses every attach attempt with {@code reason}, naming both modes as offered (still a real service). */
    public static FakeConnector refusing(String name, String reason) {
        return new FakeConnector(name, Set.of(Mode.READ_ONLY, Mode.READ_WRITE), null, reason);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Set<Mode> supportedModes() {
        return supportedModes;
    }

    @Override
    public AttachResult attach(String address, Mode mode) {
        if (refusalReason != null) {
            return new AttachResult.Refused(refusalReason);
        }
        if (!supportedModes.contains(mode)) {
            return new AttachResult.Refused(name + " only offers " + supportedModes);
        }
        return new AttachResult.Attached(engineToAttach, mode);
    }
}
