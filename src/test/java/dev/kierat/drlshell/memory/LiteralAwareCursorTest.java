package dev.kierat.drlshell.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The scanning primitive {@link FactCodec}'s four structural scanners are built on, tested
 * directly rather than only through them: each of the four exercises a different corner of it,
 * so a defect in the escape handling could previously show up in one and not its siblings -
 * which is the whole reason the four copies were collapsed into this one.
 */
class LiteralAwareCursorTest {

    /** Every character the cursor stops on, in order - the whole of what a caller ever sees. */
    private static String visited(String text) {
        StringBuilder seen = new StringBuilder();
        LiteralAwareCursor cursor = new LiteralAwareCursor(text);
        while (cursor.advance()) {
            seen.append(cursor.current());
        }
        return seen.toString();
    }

    /** The depth reported at each visited character, paired with it. */
    private static List<String> depths(String text) {
        List<String> pairs = new ArrayList<>();
        LiteralAwareCursor cursor = new LiteralAwareCursor(text);
        while (cursor.advance()) {
            pairs.add(cursor.current() + ":" + cursor.depth());
        }
        return pairs;
    }

    @Nested
    @DisplayName("literals are skipped whole, quotes included")
    class Literals {

        @Test
        @DisplayName("a double-quoted literal contributes nothing, not even its own quotes")
        void doubleQuotedLiteralIsSkippedEntirely() {
            assertThat(visited("a=\"x,y\",b")).isEqualTo("a=,b");
        }

        @Test
        @DisplayName("a single-quoted literal is skipped on the same terms")
        void singleQuotedLiteralIsSkippedEntirely() {
            assertThat(visited("a='x,y',b")).isEqualTo("a=,b");
        }

        @Test
        @DisplayName("an escaped closing quote does not end the literal")
        void escapedQuoteDoesNotEndTheLiteral() {
            assertThat(visited("a=\"x\\\",y\",b")).isEqualTo("a=,b");
        }

        @Test
        @DisplayName("an escaped backslash immediately before the closing quote still ends it")
        void escapedBackslashStillEndsTheLiteral() {
            assertThat(visited("a=\"x\\\\\",b")).isEqualTo("a=,b");
        }

        @Test
        @DisplayName("the other quote character inside a literal is ordinary text")
        void theOtherQuoteInsideALiteralIsOrdinaryText() {
            assertThat(visited("a=\"it's\",b")).isEqualTo("a=,b");
        }

        @Test
        @DisplayName("an unterminated literal consumes the rest of the text, and does not throw")
        void unterminatedLiteralConsumesTheRest() {
            assertThat(visited("a=\"x,y")).isEqualTo("a=");
        }

        @Test
        @DisplayName("a trailing backslash inside a literal runs off the end without throwing")
        void trailingBackslashDoesNotThrow() {
            assertThat(visited("a=\"x\\")).isEqualTo("a=");
        }
    }

    @Nested
    @DisplayName("depth is applied on arrival - openers included, closers already decremented")
    class Depth {

        @Test
        @DisplayName("an opening bracket reports the depth it opens")
        void openerReportsTheDepthItOpens() {
            assertThat(depths("(a)")).containsExactly("(:1", "a:1", "):0");
        }

        @Test
        @DisplayName("all three bracket kinds count alike")
        void allThreeBracketKindsCountAlike() {
            assertThat(depths("[{}]")).containsExactly("[:1", "{:2", "}:1", "]:0");
        }

        @Test
        @DisplayName("a bracket inside a literal never reaches the counter")
        void bracketInsideALiteralNeverCounts() {
            assertThat(depths("\"(\"a")).containsExactly("a:0");
        }
    }

    @Nested
    @DisplayName("boundaries")
    class Boundaries {

        @Test
        @DisplayName("empty text yields nothing and answers false immediately")
        void emptyTextYieldsNothing() {
            assertThat(new LiteralAwareCursor("").advance()).isFalse();
        }

        @Test
        @DisplayName("text that is nothing but a literal yields nothing")
        void textThatIsOnlyALiteralYieldsNothing() {
            assertThat(visited("\"abc\"")).isEmpty();
        }

        @Test
        @DisplayName("index is the character's own position in the original text")
        void indexIsThePositionInTheOriginalText() {
            LiteralAwareCursor cursor = new LiteralAwareCursor("\"ab\"c");

            assertThat(cursor.advance()).isTrue();
            assertThat(cursor.current()).isEqualTo('c');
            assertThat(cursor.index()).isEqualTo(4);
            assertThat(cursor.advance()).isFalse();
        }
    }
}
