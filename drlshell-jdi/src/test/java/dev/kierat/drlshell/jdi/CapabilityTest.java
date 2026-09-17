package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-8} / {@code d-capability}: {@code declared ∩ possible}, over every axis - no VM
 * needed, since {@link Capability} is a pure function of its three inputs.
 */
class CapabilityTest {

    @Test
    void aPrimitiveNotDeclaredIsNeverSupportedEvenIfPossible() {
        assertThat(Capability.supports(Set.of(), Capability.Mode.READ_WRITE, true, Primitive.FACTS)).isFalse();
    }

    @Test
    void aDeclaredReadPrimitiveIsSupportedInEitherMode() {
        Set<Primitive> declared = Set.of(Primitive.FACTS);

        assertThat(Capability.supports(declared, Capability.Mode.READ_ONLY, true, Primitive.FACTS)).isTrue();
        assertThat(Capability.supports(declared, Capability.Mode.READ_WRITE, true, Primitive.FACTS)).isTrue();
    }

    /**
     * {@code US-59}: the six {@code M20}'s own {@code T-10} implemented, after {@code T-9}'s
     * spike cleared mutating invocation at a park. They were implemented on {@link JdiEngine}
     * and never added to {@code possible}, so {@code supports} denied them in both modes until a
     * connector shipped and something finally asked.
     */
    @Test
    void aWritePrimitiveThisMachineryImplementsIsOfferedInReadWriteAndNeverInReadOnly() {
        Set<Primitive> declaredEverything = EnumSet.allOf(Primitive.class);
        Set<Primitive> implemented = Set.of(Primitive.INSERT, Primitive.UPDATE, Primitive.DELETE,
                Primitive.FIRE, Primitive.FIRE_AGENDA_GROUP, Primitive.SET_GLOBAL);

        for (Primitive write : implemented) {
            assertThat(Capability.supports(declaredEverything, Capability.Mode.READ_WRITE, true, write))
                    .as("%s in READ_WRITE mode, declared", write).isTrue();
            assertThat(Capability.supports(declaredEverything, Capability.Mode.READ_ONLY, true, write))
                    .as("%s in READ_ONLY mode, declared", write).isFalse();
        }
    }

    @Test
    void aWritePrimitiveThisMachineryNeverImplementedIsOfferedInNoModeAtAll() {
        Set<Primitive> declaredEverything = EnumSet.allOf(Primitive.class);

        for (Primitive write : Set.of(Primitive.INSTALL, Primitive.REMOVE)) {
            assertThat(Capability.supports(declaredEverything, Capability.Mode.READ_WRITE, true, write))
                    .as("%s in READ_WRITE mode, declared", write).isFalse();
            assertThat(Capability.supports(declaredEverything, Capability.Mode.READ_ONLY, true, write))
                    .as("%s in READ_ONLY mode, declared", write).isFalse();
        }
    }

    /** {@code M24 T-5}: awaiting a boundary observes, it does not mutate - offered in both modes, like any other read. */
    @Test
    void awaitIsOfferedInEitherModeLikeAnyOtherRead() {
        Set<Primitive> declared = Set.of(Primitive.AWAIT);

        assertThat(Capability.supports(declared, Capability.Mode.READ_ONLY, true, Primitive.AWAIT)).isTrue();
        assertThat(Capability.supports(declared, Capability.Mode.READ_WRITE, true, Primitive.AWAIT)).isTrue();
    }

    @Test
    void aThreadUnsafeSessionSupportsNothingAtAllEvenReads() {
        Set<Primitive> declaredEverything = EnumSet.allOf(Primitive.class);

        for (Primitive primitive : Primitive.values()) {
            assertThat(Capability.supports(declaredEverything, Capability.Mode.READ_WRITE, false, primitive))
                    .as("%s when isThreadSafe()=false", primitive).isFalse();
        }
    }

    @Test
    void twoConnectorsOnTheSameMachineryCanOfferDifferentSets() {
        Set<Primitive> minimalConnector = Set.of(Primitive.FACTS);
        Set<Primitive> generousConnector = EnumSet.allOf(Primitive.class);

        assertThat(Capability.supports(minimalConnector, Capability.Mode.READ_WRITE, true, Primitive.TYPES))
                .isFalse();
        assertThat(Capability.supports(generousConnector, Capability.Mode.READ_WRITE, true, Primitive.TYPES))
                .isTrue();
        // Neither can offer what the transport cannot do, however generous its own declaration:
        assertThat(Capability.supports(generousConnector, Capability.Mode.READ_WRITE, true, Primitive.INSTALL))
                .isFalse();
    }
}
