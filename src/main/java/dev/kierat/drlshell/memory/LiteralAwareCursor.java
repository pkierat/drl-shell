package dev.kierat.drlshell.memory;

/**
 * A left-to-right cursor over text that skips string and character literals whole, and tracks
 * bracket nesting depth for the characters it does visit - the one scanning primitive
 * {@link FactCodec}'s four structural scanners are built on.
 *
 * <p>Each of those four asks a different question - where the top-level separators are
 * ({@code splitTopLevel}), where a leading {@code Ident(...)} chunk ends
 * ({@code leadingCallShapeEnd}), where a relational operator appears
 * ({@code relationalOperatorIndex}), where a bare {@code =} appears ({@code bareEqualsIndex}) -
 * but every one of them had its own copy of the identical {@code inString}/{@code quote}/
 * backslash-escape state machine, and two of them a second copy of the depth counter. Written
 * four times, each copy was a place the escape handling could drift from its siblings; written
 * once here, each caller expresses only its own question.
 *
 * <p><b>A literal is skipped in its entirety, opening quote through closing quote.</b> None of
 * the four callers ever acted on a quote character itself - each either fell through it or
 * {@code continue}d past it - so a cursor that never stops on one is what they were already
 * describing the long way round. An unterminated literal consumes the rest of the text, exactly
 * as an unclosed {@code inString} flag did.
 *
 * <p><b>Depth counts {@code ()}, {@code []} and {@code &#123;&#125;} alike.</b>
 * {@code splitTopLevel} always counted all three; {@code leadingCallShapeEnd} counted only
 * parentheses. The two agree on any input whose brackets balance, which both callers already
 * require of their input - a pattern with an unbalanced {@code [} is malformed either way, and
 * is refused by the compiler, not indexed into here.
 *
 * <p>The depth is applied <em>on arrival</em>: after {@link #advance} lands on an opening
 * bracket {@link #depth} includes it, and after it lands on a closing bracket the depth has
 * already been decremented. That is what both depth-reading callers were written against - one
 * tests {@code depth == 0} at a separator (never a bracket, so unaffected), the other tests it
 * at a closing parenthesis, after the decrement.
 *
 * <p>Not thread-safe, and not meant to be: one cursor per scan, on the calling thread, in a
 * shell that is single-threaded by construction.
 */
final class LiteralAwareCursor {

    private final String text;

    /** The index {@link #current} reads, or {@code -1} before the first {@link #advance}. */
    private int index = -1;

    private int depth;

    LiteralAwareCursor(String text) {
        this.text = text;
    }

    /**
     * Advances to the next character lying outside a string or character literal, updating
     * {@link #depth} for it, and answers whether there was one. Once this returns {@code false}
     * the cursor is exhausted and {@link #current}/{@link #index} must not be read again.
     */
    boolean advance() {
        int candidate = index + 1;
        while (candidate < text.length()) {
            char c = text.charAt(candidate);
            if (c == '"' || c == '\'') {
                candidate = endOfLiteral(candidate);
                continue;
            }
            index = candidate;
            depth += depthDelta(c);
            return true;
        }
        index = text.length();
        return false;
    }

    /** The character {@link #advance} last landed on. */
    char current() {
        return text.charAt(index);
    }

    /** That character's index in the text this cursor was built over. */
    int index() {
        return index;
    }

    /** Bracket nesting depth at {@link #index}, per this class's own "on arrival" rule. */
    int depth() {
        return depth;
    }

    /**
     * The index just past the literal opening at {@code quoteIndex}, honouring backslash
     * escapes - or the end of the text for a literal that is never closed, which leaves nothing
     * after it for a caller to act on.
     */
    private int endOfLiteral(int quoteIndex) {
        char quote = text.charAt(quoteIndex);
        int i = quoteIndex + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) {
                return i + 1;
            }
            i++;
        }
        return text.length();
    }

    private static int depthDelta(char c) {
        return switch (c) {
            case '(', '[', '{' -> 1;
            case ')', ']', '}' -> -1;
            default -> 0;
        };
    }
}
