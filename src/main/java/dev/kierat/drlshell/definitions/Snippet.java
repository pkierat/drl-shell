package dev.kierat.drlshell.definitions;

/**
 * A definition the user has submitted, exactly as they typed it (solution-design.adoc D-1,
 * D-4 — one definition per snippet). Sealed so that a new kind is a compiler-enforced
 * addition everywhere a {@code Snippet} is matched (P-12), and a record so that a snippet's
 * content is immutable once installed (P-13); a status change produces a new instance via
 * {@link #withStatus}, it does not mutate the original.
 */
public sealed interface Snippet {

    SnippetId id();

    SnippetKind kind();

    /** The name redefinition keys on: a declared type's name, a rule's name, and so on. */
    String definedName();

    /** Exactly what the user typed — not reformatted, not normalised. */
    String verbatimSource();

    /** Where this snippet lives in the in-memory {@code KieFileSystem} (D-1). */
    String resourcePath();

    SnippetStatus status();

    Snippet withStatus(SnippetStatus status);

    record Declaration(
            SnippetId id,
            String definedName,
            String verbatimSource,
            String resourcePath,
            SnippetStatus status) implements Snippet {

        public Declaration {
            java.util.Objects.requireNonNull(id, "id");
            java.util.Objects.requireNonNull(definedName, "definedName");
            java.util.Objects.requireNonNull(verbatimSource, "verbatimSource");
            java.util.Objects.requireNonNull(resourcePath, "resourcePath");
            java.util.Objects.requireNonNull(status, "status");
        }

        @Override
        public SnippetKind kind() {
            return SnippetKind.DECLARE;
        }

        @Override
        public Snippet withStatus(SnippetStatus newStatus) {
            return new Declaration(id, definedName, verbatimSource, resourcePath, newStatus);
        }
    }

    /**
     * An {@code import} (US-06). Carries two things a {@code Declaration} or a {@code Rule}
     * does not need: the fully-qualified name the import names, and whether it is a
     * {@code static} import.
     *
     * <p>{@code definedName} is the last dot-separated segment — the name the import
     * introduces into scope, {@code Order} for {@code com.acme.pricing.Order} and {@code max}
     * for {@code import static java.lang.Math.max}. That is the key redefinition is meant to
     * work on, and — for a non-static import — {@code C-20} makes it the key that may be bound
     * only once in the whole session.
     */
    record Import(
            SnippetId id,
            String definedName,
            String fullyQualifiedName,
            boolean staticImport,
            String verbatimSource,
            String resourcePath,
            SnippetStatus status) implements Snippet {

        public Import {
            java.util.Objects.requireNonNull(id, "id");
            java.util.Objects.requireNonNull(definedName, "definedName");
            java.util.Objects.requireNonNull(fullyQualifiedName, "fullyQualifiedName");
            java.util.Objects.requireNonNull(verbatimSource, "verbatimSource");
            java.util.Objects.requireNonNull(resourcePath, "resourcePath");
            java.util.Objects.requireNonNull(status, "status");
        }

        @Override
        public SnippetKind kind() {
            return SnippetKind.IMPORT;
        }

        @Override
        public Snippet withStatus(SnippetStatus newStatus) {
            return new Import(id, definedName, fullyQualifiedName, staticImport, verbatimSource,
                    resourcePath, newStatus);
        }
    }

    record Rule(
            SnippetId id,
            String definedName,
            String verbatimSource,
            String resourcePath,
            SnippetStatus status) implements Snippet {

        public Rule {
            java.util.Objects.requireNonNull(id, "id");
            java.util.Objects.requireNonNull(definedName, "definedName");
            java.util.Objects.requireNonNull(verbatimSource, "verbatimSource");
            java.util.Objects.requireNonNull(resourcePath, "resourcePath");
            java.util.Objects.requireNonNull(status, "status");
        }

        @Override
        public SnippetKind kind() {
            return SnippetKind.RULE;
        }

        @Override
        public Snippet withStatus(SnippetStatus newStatus) {
            return new Rule(id, definedName, verbatimSource, resourcePath, newStatus);
        }
    }

    /**
     * A DRL {@code function} (US-09). Carries nothing a {@link Rule} does not already carry —
     * a function's parameter list is read from its own {@code verbatimSource} at confirmation
     * time (by {@code Shell.submitFunction}), never stored a second way here.
     */
    record Function(
            SnippetId id,
            String definedName,
            String verbatimSource,
            String resourcePath,
            SnippetStatus status) implements Snippet {

        public Function {
            java.util.Objects.requireNonNull(id, "id");
            java.util.Objects.requireNonNull(definedName, "definedName");
            java.util.Objects.requireNonNull(verbatimSource, "verbatimSource");
            java.util.Objects.requireNonNull(resourcePath, "resourcePath");
            java.util.Objects.requireNonNull(status, "status");
        }

        @Override
        public SnippetKind kind() {
            return SnippetKind.FUNCTION;
        }

        @Override
        public Snippet withStatus(SnippetStatus newStatus) {
            return new Function(id, definedName, verbatimSource, resourcePath, newStatus);
        }
    }

    /**
     * A named DRL {@code query} (US-10). Carries nothing a {@link Rule} does not already
     * carry — a query's parameter list is read from its own {@code verbatimSource} at
     * confirmation time (by {@code Shell.submitQuery}), never stored a second way here.
     */
    record Query(
            SnippetId id,
            String definedName,
            String verbatimSource,
            String resourcePath,
            SnippetStatus status) implements Snippet {

        public Query {
            java.util.Objects.requireNonNull(id, "id");
            java.util.Objects.requireNonNull(definedName, "definedName");
            java.util.Objects.requireNonNull(verbatimSource, "verbatimSource");
            java.util.Objects.requireNonNull(resourcePath, "resourcePath");
            java.util.Objects.requireNonNull(status, "status");
        }

        @Override
        public SnippetKind kind() {
            return SnippetKind.QUERY;
        }

        @Override
        public Snippet withStatus(SnippetStatus newStatus) {
            return new Query(id, definedName, verbatimSource, resourcePath, newStatus);
        }
    }

    /**
     * A {@code global} declaration (US-11). Carries its declared type beside the name every
     * other kind already carries — {@code /globals} needs it, and so does {@code Shell
     * .submitGlobal}'s own invalidation batch, which must build the global's own new resource
     * content without re-parsing {@code verbatimSource} a second time.
     *
     * <p>Unlike {@link Import}, a global is <em>not</em> sticky (C-20's own contrast, measured):
     * redefining one under the same name, even with a different declared type, is an ordinary
     * redefinition — {@link SnippetStore#installGlobal} supersedes by name exactly as {@link
     * Rule}/{@link Function}/{@link Query} already do, with no extra binding to protect.
     */
    record Global(
            SnippetId id,
            String definedName,
            String declaredType,
            String verbatimSource,
            String resourcePath,
            SnippetStatus status) implements Snippet {

        public Global {
            java.util.Objects.requireNonNull(id, "id");
            java.util.Objects.requireNonNull(definedName, "definedName");
            java.util.Objects.requireNonNull(declaredType, "declaredType");
            java.util.Objects.requireNonNull(verbatimSource, "verbatimSource");
            java.util.Objects.requireNonNull(resourcePath, "resourcePath");
            java.util.Objects.requireNonNull(status, "status");
        }

        @Override
        public SnippetKind kind() {
            return SnippetKind.GLOBAL;
        }

        @Override
        public Snippet withStatus(SnippetStatus newStatus) {
            return new Global(id, definedName, declaredType, verbatimSource, resourcePath, newStatus);
        }
    }
}
