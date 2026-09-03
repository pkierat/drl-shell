package dev.kierat.drlshell;

import java.util.regex.Pattern;

/**
 * A whole-word scan over DRL source text: does this text mention this name as a whole word?
 *
 * <p>Deliberately not a parse. The caller accepts the false positive a bare text mention
 * creates - a name inside a comment or a string, say - in exchange for never needing a DRL
 * syntax tree to answer a question this simple.
 */
public final class WordBoundaryMatcher {

    private WordBoundaryMatcher() {
    }

    public static boolean mentionsWholeWord(String source, String word) {
        return wholeWordPattern(word).matcher(source).find();
    }

    /**
     * Exposed separately so a caller scanning one word against many sources, or one source
     * against many words, can compile the pattern once instead of recompiling an identical one
     * on every combination.
     */
    public static Pattern wholeWordPattern(String word) {
        return Pattern.compile("\\b" + Pattern.quote(word) + "\\b");
    }
}
