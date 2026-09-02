package dev.kierat.drlshell;

import java.util.regex.Pattern;

/**
 * The word-boundary text scan {@code Shell.safeToPrimeUnconditionally} and {@code
 * SaveCommand.withMentionedSnippets} both need - "does this DRL source text mention this name as
 * a whole word" - factored out once rather than kept as two byte-identical private methods
 * (R12, post-M7 code review). Deliberately not a parse: both callers accept the same
 * over-cautious false positive a bare text mention creates (a name mentioned in a comment, say)
 * in exchange for never needing a DRL AST at all.
 */
public final class WordBoundaryMatcher {

    private WordBoundaryMatcher() {
    }

    public static boolean mentionsWholeWord(String source, String word) {
        return wholeWordPattern(word).matcher(source).find();
    }

    /**
     * Exposed separately so a caller scanning the same {@code word} against many different
     * {@code source}s - or vice versa - can compile once and reuse, rather than recompiling an
     * identical pattern on every combination in a nested loop.
     */
    public static Pattern wholeWordPattern(String word) {
        return Pattern.compile("\\b" + Pattern.quote(word) + "\\b");
    }
}
