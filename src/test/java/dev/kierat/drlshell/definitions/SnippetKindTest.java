package dev.kierat.drlshell.definitions;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * {@code label()}/{@code filterKeyword()}/{@code fromFilterKeyword()} (US-26 task T2): the
 * singular display noun, the plural {@code /list <kind>} filter keyword, and the reverse
 * lookup {@code ListCommand} parses user input through.
 */
class SnippetKindTest {

    @Test
    @DisplayName("T2's own first failing test: DECLARE's filter keyword is 'types', not "
            + "'declares' - the one mapping that breaks the otherwise-regular 'add an s' pattern")
    void declareFiltersOnTypesNotDeclares() {
        assertThat(SnippetKind.DECLARE.filterKeyword()).isEqualTo("types");
        assertThat(SnippetKind.DECLARE.label()).isEqualTo("type");
    }

    @ParameterizedTest
    @EnumSource(SnippetKind.class)
    @DisplayName("every kind has a non-blank label and filter keyword")
    void everyKindHasNonBlankLabelAndFilterKeyword(SnippetKind kind) {
        assertThat(kind.label()).isNotBlank();
        assertThat(kind.filterKeyword()).isNotBlank();
    }

    @ParameterizedTest
    @EnumSource(SnippetKind.class)
    @DisplayName("fromFilterKeyword inverts filterKeyword for every kind")
    void fromFilterKeywordInvertsFilterKeywordForEveryKind(SnippetKind kind) {
        assertThat(SnippetKind.fromFilterKeyword(kind.filterKeyword())).contains(kind);
    }

    @Test
    @DisplayName("an unrecognized or singular keyword finds nothing")
    void unrecognizedKeywordFindsNothing() {
        assertThat(SnippetKind.fromFilterKeyword("declares")).isEqualTo(Optional.empty());
        assertThat(SnippetKind.fromFilterKeyword("")).isEqualTo(Optional.empty());
    }

    @Test
    @DisplayName("T3 (US-27) fromLabel: 'type' resolves to DECLARE, not 'declare'")
    void fromLabelResolvesTypeToDeclare() {
        assertThat(SnippetKind.fromLabel("type")).contains(SnippetKind.DECLARE);
        assertThat(SnippetKind.fromLabel("declare")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(SnippetKind.class)
    @DisplayName("fromLabel inverts label for every kind")
    void fromLabelInvertsLabelForEveryKind(SnippetKind kind) {
        assertThat(SnippetKind.fromLabel(kind.label())).contains(kind);
    }

    @Test
    @DisplayName("an unrecognized or plural label finds nothing")
    void unrecognizedLabelFindsNothing() {
        assertThat(SnippetKind.fromLabel("types")).isEmpty();
        assertThat(SnippetKind.fromLabel("")).isEmpty();
    }
}
