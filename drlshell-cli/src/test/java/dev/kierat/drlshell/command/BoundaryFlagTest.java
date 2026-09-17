package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.OperationBoundary;

/** {@code M24 T-6}'s {@code --after=<op>}/{@code --before=<op>} parser. */
class BoundaryFlagTest {

    @Test
    void noFlagLeavesArgumentsUntouched() {
        BoundaryFlag.Stripped stripped = BoundaryFlag.strip("Order");

        assertThat(stripped.remaining()).isEqualTo("Order");
        assertThat(stripped.boundary()).isEmpty();
        assertThat(stripped.error()).isEmpty();
    }

    @Test
    void afterIsParsedWithARemainingTypeName() {
        BoundaryFlag.Stripped stripped = BoundaryFlag.strip("--after=fire Order");

        assertThat(stripped.remaining()).isEqualTo("Order");
        assertThat(stripped.boundary()).contains(
                new OperationBoundary(OperationBoundary.OperationType.FIRE, OperationBoundary.Phase.AFTER));
    }

    @Test
    void beforeIsParsedTheIdenticalWay() {
        BoundaryFlag.Stripped stripped = BoundaryFlag.strip("--before=insert");

        assertThat(stripped.remaining()).isEmpty();
        assertThat(stripped.boundary()).contains(
                new OperationBoundary(OperationBoundary.OperationType.INSERT, OperationBoundary.Phase.BEFORE));
    }

    @Test
    void everyOperationTypeParses() {
        assertThat(BoundaryFlag.strip("--after=fire").boundary().orElseThrow().type())
                .isEqualTo(OperationBoundary.OperationType.FIRE);
        assertThat(BoundaryFlag.strip("--after=insert").boundary().orElseThrow().type())
                .isEqualTo(OperationBoundary.OperationType.INSERT);
        assertThat(BoundaryFlag.strip("--after=update").boundary().orElseThrow().type())
                .isEqualTo(OperationBoundary.OperationType.UPDATE);
        assertThat(BoundaryFlag.strip("--after=delete").boundary().orElseThrow().type())
                .isEqualTo(OperationBoundary.OperationType.DELETE);
        assertThat(BoundaryFlag.strip("--after=set-global").boundary().orElseThrow().type())
                .isEqualTo(OperationBoundary.OperationType.SET_GLOBAL);
    }

    @Test
    void anUnrecognisedOperationIsAnError() {
        BoundaryFlag.Stripped stripped = BoundaryFlag.strip("--after=query");

        assertThat(stripped.error()).isPresent().get().asString().contains("not a recognised operation");
    }

    @Test
    void aMissingOperationIsAnError() {
        BoundaryFlag.Stripped stripped = BoundaryFlag.strip("--after=");

        assertThat(stripped.error()).isPresent().get().asString().contains("requires an operation type");
    }

    @Test
    void describeRoundTripsTheAuthorsOwnSpelling() {
        assertThat(BoundaryFlag.describe(
                new OperationBoundary(OperationBoundary.OperationType.FIRE, OperationBoundary.Phase.AFTER)))
                .isEqualTo("--after=fire");
        assertThat(BoundaryFlag.describe(
                new OperationBoundary(OperationBoundary.OperationType.SET_GLOBAL, OperationBoundary.Phase.BEFORE)))
                .isEqualTo("--before=set-global");
    }
}
