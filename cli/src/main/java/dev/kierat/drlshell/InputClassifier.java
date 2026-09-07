package dev.kierat.drlshell;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.kierat.drlshell.definitions.SnippetKind;

/**
 * Answers three questions about a line or an accumulated buffer, compiling nothing: is this a
 * {@code /command}, a DRL definition, or neither; if DRL, which kind; and is it complete, or
 * should buffering continue.
 *
 * <p>Deliberately does not judge validity - that is the compiler's job, and a classifier
 * that second-guesses the compiler will eventually disagree with it. This is a hand-written
 * lexical scanner, not a parser: it tracks string, character, comment and text-block state
 * so that none of their contents are mistaken for structure, and it tracks brace/paren
 * depth so that {@code end} or {@code ;} inside a nested block is not mistaken for the
 * construct's own terminator. {@code declare}, {@code rule} and {@code query} are
 * terminated by a top-level {@code end} keyword; {@code function} bodies are Java-style and
 * are terminated by their opening {@code {} returning to depth zero (DRL functions do not
 * use {@code end}); {@code import} and {@code global} are single-line constructs terminated
 * by the end of their line, with the {@code ;} optional.
 *
 * <p>An {@code import} or a {@code global} completes at end of line whether or not a
 * trailing {@code ;} is present - DRL compiles {@code import java.util.Date} identically to
 * the terminated form. Requiring the semicolon would make the unterminated form buffer
 * forever with no way out but {@code /cancel}.
 *
 * <p><b>Known, deliberate limitation.</b> Because a single-line construct must be
 * recognized (e.g. {@code declare Marker end} typed on one line), the terminating
 * {@code end} need not stand alone on its own line - only at brace/paren depth zero,
 * word-bounded. A rule consequence that used a bare local variable literally named
 * {@code end} (e.g. {@code Date end = ...;}) would therefore be seen as ending the rule
 * prematurely. This is accepted rather than solved: distinguishing "end the keyword" from
 * "end the identifier" in general requires parser-level context, which is exactly what this
 * class exists to avoid - the compiler remains the authority, and would reject whatever this
 * scanner submits too early with an ordinary, recoverable syntax error.
 */
public final class InputClassifier {

    private static final Pattern LEADING_KEYWORD =
            Pattern.compile("^(import|global|declare|rule|query|function)\\b");

    private InputClassifier() {
    }

    public static Classification classify(String buffer) {
        String leading = buffer.stripLeading();
        if (leading.startsWith("/")) {
            return new Classification.Command();
        }

        SnippetKind kind = leadingKeyword(leading);
        if (kind == null) {
            return new Classification.Unknown();
        }

        Scan scan = scan(buffer);
        boolean complete = switch (kind) {
            // An import and a global are single-line constructs, and end of line terminates
            // them whether or not a ';' is present - DRL compiles `import java.util.Date`
            // identically to `import java.util.Date;`. `scan` still computes
            // topLevelSemicolon for no caller here; it is kept rather than deleted because it
            // is working scanner state a future construct may want, and removing it would be
            // churn in a class that is deliberately hard to change.
            case IMPORT, GLOBAL -> true;
            case DECLARE, RULE, QUERY -> scan.topLevelEnd();
            case FUNCTION -> scan.braceBodyClosed();
        };
        return complete ? new Classification.Complete(kind) : new Classification.Incomplete(kind);
    }

    private static SnippetKind leadingKeyword(String leading) {
        Matcher matcher = LEADING_KEYWORD.matcher(leading);
        if (!matcher.find()) {
            return null;
        }
        return switch (matcher.group(1)) {
            case "import" -> SnippetKind.IMPORT;
            case "global" -> SnippetKind.GLOBAL;
            case "declare" -> SnippetKind.DECLARE;
            case "rule" -> SnippetKind.RULE;
            case "query" -> SnippetKind.QUERY;
            case "function" -> SnippetKind.FUNCTION;
            default -> throw new AssertionError("unreachable: " + matcher.group(1));
        };
    }

    // ---------------------------------------------------------------- the scanner itself

    private record Scan(boolean topLevelSemicolon, boolean topLevelEnd, boolean braceBodyClosed) {
    }

    private static Scan scan(String buffer) {
        String masked = maskStringsCommentsAndTextBlocks(buffer);

        int parenDepth = 0;
        int braceDepth = 0;
        boolean braceEverOpened = false;
        boolean braceClosedAfterOpen = false;
        boolean topLevelSemicolon = false;
        boolean topLevelEnd = false;

        int i = 0;
        int n = masked.length();
        while (i < n) {
            char c = masked.charAt(i);
            int combinedDepth = parenDepth + braceDepth;

            if (c == '(') {
                parenDepth++;
                i++;
            } else if (c == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
                i++;
            } else if (c == '{') {
                braceDepth++;
                braceEverOpened = true;
                i++;
            } else if (c == '}') {
                braceDepth = Math.max(0, braceDepth - 1);
                if (braceEverOpened && braceDepth == 0) {
                    braceClosedAfterOpen = true;
                }
                i++;
            } else if (c == ';' && combinedDepth == 0) {
                topLevelSemicolon = true;
                i++;
            } else if (combinedDepth == 0 && matchesWordAt(masked, i, "end")) {
                topLevelEnd = true;
                i += "end".length();
            } else {
                i++;
            }
        }
        return new Scan(topLevelSemicolon, topLevelEnd, braceClosedAfterOpen);
    }

    /**
     * Note that {@code braceBodyClosed} tracks {@code { }} alone, never {@code ( )} - a
     * function's parameter list closes its parens before the body's brace ever opens, and
     * conflating the two would report the function complete as soon as its signature was
     * typed.
     */
    private static boolean matchesWordAt(String text, int index, String word) {
        int len = word.length();
        if (index + len > text.length() || !text.regionMatches(index, word, 0, len)) {
            return false;
        }
        boolean startBoundary = index == 0 || !Character.isJavaIdentifierPart(text.charAt(index - 1));
        boolean endBoundary = index + len == text.length()
                || !Character.isJavaIdentifierPart(text.charAt(index + len));
        return startBoundary && endBoundary;
    }

    /**
     * Replaces the content of every string literal, character literal, text block, line
     * comment and block comment with spaces (newlines preserved), leaving structural
     * characters - braces, parens, semicolons, the {@code end} keyword - exactly where they
     * were. {@link #scan} then only has to look at structure, never at content that merely
     * resembles it.
     *
     * <p><b>Public because {@code DiagnosticMapper} needs the identical view</b> (US-53): it
     * locates a token the engine named in the author's own source line, and a name that also
     * appears in a comment or a string on that line defeats an unmasked scan in both directions -
     * the extra occurrence either suppresses a caret that was available or draws one under text
     * the compiler never read. That is the trap {@code M10}'s own review found twice in
     * {@code RuleBase}'s header scans.
     *
     * <p>Offsets are preserved exactly - every masked character is replaced one-for-one with a
     * space - so an index into the returned text is an index into the original. That is what
     * makes it usable as a column.
     *
     * <p>{@code RuleBase} keeps its own copy of this algorithm rather than calling here, and
     * should: the {@code engine} package takes no dependency on anything above it. That reason
     * does not apply to {@code definitions}, which already depends on both.
     */
    public static String maskStringsCommentsAndTextBlocks(String text) {
        StringBuilder masked = new StringBuilder(text.length());
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);

            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') {
                    masked.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                masked.append("  ");
                i += 2;
                while (i < n && !(text.charAt(i) == '*' && i + 1 < n && text.charAt(i + 1) == '/')) {
                    masked.append(text.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    masked.append("  ");
                    i += 2;
                }
            } else if (c == '"' && i + 2 < n && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                masked.append("   ");
                i += 3;
                while (i < n && !isTripleQuoteAt(text, i)) {
                    if (text.charAt(i) == '\\' && i + 1 < n) {
                        masked.append("  ");
                        i += 2;
                        continue;
                    }
                    masked.append(text.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    masked.append("   ");
                    i += 3;
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                masked.append(' ');
                i++;
                while (i < n && text.charAt(i) != quote && text.charAt(i) != '\n') {
                    if (text.charAt(i) == '\\' && i + 1 < n) {
                        masked.append("  ");
                        i += 2;
                        continue;
                    }
                    masked.append(' ');
                    i++;
                }
                if (i < n && text.charAt(i) == quote) {
                    masked.append(' ');
                    i++;
                }
            } else {
                masked.append(c);
                i++;
            }
        }
        return masked.toString();
    }

    private static boolean isTripleQuoteAt(String text, int i) {
        return text.charAt(i) == '"' && i + 2 < text.length()
                && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"';
    }

    /** What a line or accumulated buffer is, and - for DRL - whether it is ready to submit. */
    public sealed interface Classification {

        /** A {@code /command}: always single-line, never buffered. */
        record Command() implements Classification {}

        /** A recognized DRL construct, fully typed. */
        record Complete(SnippetKind kind) implements Classification {}

        /** A recognized DRL construct, still being typed; buffering should continue. */
        record Incomplete(SnippetKind kind) implements Classification {}

        /** Neither a command nor a recognized DRL construct. Never buffered. */
        record Unknown() implements Classification {}
    }
}
