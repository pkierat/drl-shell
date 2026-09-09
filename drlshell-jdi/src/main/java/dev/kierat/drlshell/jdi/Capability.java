package dev.kierat.drlshell.jdi;

import java.util.EnumSet;
import java.util.Set;

import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-8} / {@code d-capability}: {@code declared ∩ possible}, computed here as a pure
 * function of three inputs - never a set hardcoded in {@link JdiEngine} itself, and never a
 * single "primitive exists" check that would let a connector's own over-declaration leak
 * through. {@code declared} is the connector's own business ({@code Connector}, not this module,
 * decides it - this class only ever intersects it); {@code possible} is this machinery's own
 * upper bound for one attachment, narrowed by {@link Mode} (read-only removes every write) and
 * by {@code threadSafe} (false means {@code opCounter} is not maintained, so nothing needing a
 * quiescent instant is offered).
 *
 * <p><b>Every write primitive is outside {@code possible} today, in every mode</b> - {@code T-9}'s
 * own spike (mutating invocation at a park) has not run, so the machinery's capability upper
 * bound excludes all eight write primitives whatever a connector declares, exactly as {@code
 * CLAUDE.md}'s own M20 section promises. {@code T-10} is what moves some of them into {@link
 * #WRITES_IMPLEMENTED}, gated on that spike's own answer.
 *
 * <p><b>Public, not package-private</b> - found by {@code T-11} while building a real,
 * external-package connector against this module's own public surface: {@link JdiEngine}'s
 * public constructor already took a {@link Mode}, but a package-private {@code Capability} made
 * that constructor uncallable from any connector outside this package. Composition, proved
 * rather than assumed, is what caught it.
 */
public final class Capability {

    private static final Set<Primitive> READS = EnumSet.of(
            Primitive.DESCRIBE, Primitive.TYPES, Primitive.FACTS, Primitive.FACT,
            Primitive.RULES, Primitive.QUERIES, Primitive.GLOBALS, Primitive.PENDING_ACTIVATIONS);

    /** Empty until {@code T-9}'s spike answers and {@code T-10} implements what it allows. */
    private static final Set<Primitive> WRITES_IMPLEMENTED = EnumSet.noneOf(Primitive.class);

    private Capability() {
    }

    /** {@code d-capability}: read-only or read-write, chosen when the connection is made. */
    public enum Mode { READ_ONLY, READ_WRITE }

    /**
     * This machinery's own upper bound for one attachment - never widened by what a connector
     * declares, only ever narrowed further by {@code declared} in {@link #supports}.
     */
    static Set<Primitive> possible(Mode mode, boolean threadSafe) {
        if (!threadSafe) {
            return EnumSet.noneOf(Primitive.class);
        }
        Set<Primitive> possible = EnumSet.copyOf(READS);
        if (mode == Mode.READ_WRITE) {
            possible.addAll(WRITES_IMPLEMENTED);
        }
        return possible;
    }

    /** {@code declared ∩ possible(mode, threadSafe)}, for one {@code primitive}. */
    static boolean supports(Set<Primitive> declared, Mode mode, boolean threadSafe, Primitive primitive) {
        return declared.contains(primitive) && possible(mode, threadSafe).contains(primitive);
    }
}
