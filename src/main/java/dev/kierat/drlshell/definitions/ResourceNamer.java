package dev.kierat.drlshell.definitions;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps a {@link SnippetId} to its location in the in-memory {@code KieFileSystem}, and
 * back (solution-design.adoc D-1) — {@code DiagnosticMapper} (task T6) needs the inverse to
 * resolve an engine diagnostic back to the snippet the user actually typed.
 *
 * <p>The path deliberately mirrors {@link #PACKAGE}: a resource whose folder does not match
 * its {@code package} declaration makes {@code KieBuilder} warn once per resource on every
 * single build, which would bury the shell's own output. Established while landing the
 * engine contract tests — see {@code SessionFixture.pathOf} in the {@code engine} test
 * package, which independently follows the same convention this class now owns for
 * production code.
 *
 * <p>{@link #idFor} accepts two forms of the same resource, not one: the full
 * {@code src/main/resources/...} path this class hands to {@code KieFileSystem}, and the
 * shorter form — {@code shell/snippet-<id>.drl}, without the source-root prefix — that
 * {@code Message.getPath()} actually reports for an engine-side build failure (verified;
 * see {@code RuleBase.BuildFailure}'s Javadoc). {@code RuleBase} deliberately keeps that
 * path raw rather than normalising it, so the inversion has to handle both.
 */
public final class ResourceNamer {

    /**
     * The DRL package every generated resource declares. Fixed for the whole project — every
     * engine contract test already assumes it — so it is a constant here rather than a
     * configuration point no caller needs (P-4). {@link PreambleBuilder} depends on this
     * exact value too, rather than holding its own copy, so the two can never drift apart.
     */
    static final String PACKAGE = "shell";

    private static final Pattern SNIPPET_PATH =
            Pattern.compile("^(?:src/main/resources/)?" + PACKAGE + "/snippet-(\\d+)\\.drl$");

    private ResourceNamer() {
    }

    public static String path(SnippetId id) {
        return "src/main/resources/" + PACKAGE + "/snippet-" + id.value() + ".drl";
    }

    /** Empty for any path this class did not itself generate, rather than guessing. */
    public static Optional<SnippetId> idFor(String path) {
        Matcher matcher = SNIPPET_PATH.matcher(path);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        return Optional.of(new SnippetId(Integer.parseInt(matcher.group(1))));
    }
}
