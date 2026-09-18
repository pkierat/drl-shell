package dev.kierat.drlshell.command;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * {@code T-5} of {@code docs/tasks/M25/completing-options.adoc}: {@link OptionValues} reads its
 * vocabulary from the classes that already own it rather than restating either list.
 */
class OptionValuesTest {

    @Test
    void operationTypeNamesMatchWhatBoundaryFlagRenders() {
        assertThat(OptionValues.operationTypeNames())
                .containsExactly("fire", "insert", "update", "delete", "set-global");
    }

    @Test
    void modeValuesMatchConnectCommandsOwnSyntax() {
        assertThat(OptionValues.modeValues()).containsExactly("read-only", "read-write");
    }
}
