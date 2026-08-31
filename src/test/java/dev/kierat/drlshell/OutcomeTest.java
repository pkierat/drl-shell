package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * {@code Outcome.isFailure()} (US-35, `docs/tasks/M6/us-35.adoc` task T2) — the general
 * signal `ScriptDriver` needs to decide the process exit status and whether to stop a
 * script, deliberately not built until this story had a caller for it (`US-30`'s own task
 * plan named and deferred it, `P-4`).
 */
class OutcomeTest {

    @Test
    @DisplayName("T2's own first failing test: Rejected is a failure, Defined is not")
    void rejectedIsAFailureDefinedIsNot() {
        assertThat(new Outcome.Rejected(List.of()).isFailure()).isTrue();
        assertThat(new Outcome.Defined(1, SnippetKind.RULE, "x", List.of()).isFailure()).isFalse();
    }

    @Test
    @DisplayName("FileLoaded reads its own state rather than a fixed value")
    void fileLoadedReadsItsOwnFailedCount() {
        assertThat(new Outcome.FileLoaded("x.drl", 2, 0, List.of()).isFailure()).isFalse();
        assertThat(new Outcome.FileLoaded("x.drl", 1, 1, List.of()).isFailure()).isTrue();
    }

    @Test
    @DisplayName("every variant TextRenderer already treats as a never-suppressed error "
            + "answers isFailure() true")
    void everyErrorShapedVariantIsAFailure() {
        assertThat(new Outcome.TypeRedefinitionFailed(List.of(), "Person", List.of()).isFailure()).isTrue();
        assertThat(new Outcome.FireFailed(0, List.of(), "r", "boom", null, "").isFailure()).isTrue();
        assertThat(new Outcome.UnknownCommand("nope", List.of()).isFailure()).isTrue();
        assertThat(new Outcome.DropRefused("Person", "still referenced").isFailure()).isTrue();
        assertThat(new Outcome.SaveFailed("x.drl", "no such directory").isFailure()).isTrue();
        assertThat(new Outcome.FileLoadRefused("x.drl", "no such file").isFailure()).isTrue();
        assertThat(new Outcome.EvalFailed("boom()", "boom").isFailure()).isTrue();
        assertThat(new Outcome.NotADefinition("2 + 2").isFailure()).isTrue();
        assertThat(new Outcome.ImportRebindingRefused("List", "java.util.List", 1, "java.awt.List")
                .isFailure()).isTrue();
        assertThat(new Outcome.UnknownSetting("nope", List.of()).isFailure()).isTrue();
        assertThat(new Outcome.ClasspathRejected("/tmp/x", "broke it", List.of()).isFailure()).isTrue();
        assertThat(new Outcome.NonInteractiveConfirmationRefused("overwrite x.drl").isFailure()).isTrue();
    }

    @Test
    @DisplayName("an ordinary confirmation is not a failure")
    void anOrdinaryConfirmationIsNotAFailure() {
        assertThat(new Outcome.Saved("x.drl", 3).isFailure()).isFalse();
        assertThat(new Outcome.NoOp("Cancelled.").isFailure()).isFalse();
    }
}
