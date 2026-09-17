package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@code M24 T-3}: "the waiting line names the bound and names Ctrl-C" - {@link
 * Shell#announceWaiting}, reached by {@code command.Waits.applying}, is where that line is
 * actually produced. {@link WaitAnnouncer} keeps this free of any real {@code Terminal}, the
 * same seam {@link EditorInvoker} already proved out.
 */
class WaitAnnouncementTest {

    @Test
    void silentWhenNoAnnouncerIsWired() {
        try (Shell shell = new Shell()) {
            assertThatCode(() -> shell.execute("/agenda")).doesNotThrowAnyException();
        }
    }

    @Test
    void namesAnExplicitBoundAndCtrlC() {
        List<String> announced = new ArrayList<>();
        try (Shell shell = new Shell()) {
            shell.enableWaitAnnouncements(announced::add);

            shell.execute("/agenda --wait 5m");

            assertThat(announced).hasSize(1);
            assertThat(announced.get(0)).contains("5m").contains("Ctrl-C");
        }
    }

    @Test
    void namesForeverRatherThanTheInternalSentinelDuration() {
        List<String> announced = new ArrayList<>();
        try (Shell shell = new Shell()) {
            shell.enableWaitAnnouncements(announced::add);

            shell.execute("/agenda --wait forever");

            assertThat(announced).hasSize(1);
            assertThat(announced.get(0)).contains("Ctrl-C").doesNotContain("3650");
        }
    }

    @Test
    void theImplicitInteractiveDefaultAnnouncesToo() {
        List<String> announced = new ArrayList<>();
        try (Shell shell = new Shell()) {
            shell.enableWaitAnnouncements(announced::add);

            shell.execute("/agenda");

            assertThat(announced).as("the interactive default is forever, and that asymmetry must be visible "
                    + "even with no explicit --wait").hasSize(1);
        }
    }

    @Test
    void theImplicitScriptDefaultNeverAnnounces() {
        List<String> announced = new ArrayList<>();
        try (Shell shell = new Shell()) {
            shell.enableWaitAnnouncements(announced::add);
            shell.disableConfirmations();

            shell.execute("/agenda");

            assertThat(announced).as("a script's own default leaves nothing ambient to announce").isEmpty();
        }
    }
}
