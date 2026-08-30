package dev.kierat.drlshell.definitions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * The repository of everything the user has defined (solution-design.adoc, "definitions"
 * layer) — the model behind {@code /list}, {@code /drop}, {@code /save} and redefinition.
 *
 * <p>Pure domain code: no engine, no I/O. It has no concept of whether a snippet compiles —
 * that decision is made upstream, by {@code RuleBase} (task T5) and {@code Shell} (task T8),
 * which call {@link #installDeclaration} only once the engine has already accepted the
 * snippet. A rejected snippet therefore never reaches this class (P-6, US-15): there is
 * nothing here to roll back, because nothing was ever written.
 *
 * <p>Not thread-safe. The shell is single-threaded by design (solution-design.adoc, Design
 * Patterns — "no event bus"), so this class adds no synchronization a real caller would
 * never exercise (P-4).
 */
public final class SnippetStore {

    private final Map<SnippetId, Snippet> byId = new LinkedHashMap<>();
    private int nextId = 1;

    /**
     * Installs a declaration as the new {@code ACTIVE} snippet for {@code definedName},
     * moving whatever was previously active under that name to {@code OVERWRITTEN}. The
     * returned id is fresh; the superseded id, if any, is never reused.
     */
    public InstallResult installDeclaration(String definedName, String verbatimSource, String resourcePath) {
        return install(SnippetKind.DECLARE, definedName, verbatimSource, resourcePath);
    }

    /**
     * Installs a rule as the new {@code ACTIVE} snippet for {@code definedName} — the
     * redefinition bookkeeping (US-14) is identical to {@link #installDeclaration}'s; only the
     * {@link Snippet} subtype constructed differs (US-08 task T2).
     */
    public InstallResult installRule(String definedName, String verbatimSource, String resourcePath) {
        return install(SnippetKind.RULE, definedName, verbatimSource, resourcePath);
    }

    /**
     * Installs a function as the new {@code ACTIVE} snippet for {@code definedName} (US-09) —
     * the redefinition bookkeeping is identical to {@link #installDeclaration}'s and {@link
     * #installRule}'s; only the {@link Snippet} subtype constructed differs.
     */
    public InstallResult installFunction(String definedName, String verbatimSource, String resourcePath) {
        return install(SnippetKind.FUNCTION, definedName, verbatimSource, resourcePath);
    }

    /**
     * Installs a named query as the new {@code ACTIVE} snippet for {@code definedName}
     * (US-10) — the redefinition bookkeeping is identical to every other installable kind's.
     */
    public InstallResult installQuery(String definedName, String verbatimSource, String resourcePath) {
        return install(SnippetKind.QUERY, definedName, verbatimSource, resourcePath);
    }

    /**
     * Installs a {@code global} declaration as the new {@code ACTIVE} snippet for {@code
     * definedName} (US-11) — the redefinition bookkeeping is the same kind-agnostic {@link
     * #activeByName} lookup {@link #installRule}/{@link #installFunction}/{@link #installQuery}
     * already use, deliberately not {@link #installImport}'s own extra-key scheme: a global is
     * not sticky like an import (C-20's own contrast, measured) — redefining one under the same
     * name, even with a different {@code declaredType}, is an ordinary redefinition, with no
     * binding surviving its own resource's removal. Kept as its own method rather than a case
     * in the shared private {@link #install} helper, which has no {@code declaredType}
     * parameter to pass through — the same reason {@link #installImport} stands alone.
     */
    public InstallResult installGlobal(String definedName, String declaredType,
            String verbatimSource, String resourcePath) {
        Optional<Snippet> previous = activeByName(definedName);
        previous.ifPresent(old -> byId.put(old.id(), old.withStatus(SnippetStatus.OVERWRITTEN)));

        SnippetId id = new SnippetId(nextId++);
        Snippet installed = new Snippet.Global(
                id, definedName, declaredType, verbatimSource, resourcePath, SnippetStatus.ACTIVE);
        byId.put(id, installed);
        return new InstallResult(installed, previous.orElse(null));
    }

    /**
     * Installs an import (US-06). {@code definedName} is the simple name it introduces into
     * scope — {@code Order} for {@code com.acme.pricing.Order}, {@code max} for
     * {@code import static java.lang.Math.max} — which is what {@code /list} shows and what
     * {@code /drop import <name>} matches.
     *
     * <p><b>Supersession keys on the fully-qualified name, not on that simple name.</b> Two
     * reasons, and the second was found by running the shell. First, a non-static import cannot
     * rebind a simple name at all ({@code C-20}), so {@code Shell} refuses that case before it
     * reaches here and the two keys coincide anyway. Second, a *static* import is exempt from
     * {@code C-20} — measured, {@code java.lang.Math.max} and {@code java.lang.Integer.max}
     * coexist happily — and superseding on the member name would silently drop a working import
     * and report "nothing changed" about a change that did happen. Keyed on the full name, both
     * static imports stay live and only a genuine re-import of the same member supersedes.
     *
     * <p>Scoped to {@code IMPORT} either way: {@code declare Order} followed by
     * {@code import com.acme.Order} must not make the import supersede the declaration, since
     * they are different things that happen to share a name. The genuinely conflicting case —
     * {@code declare Date} beside {@code import java.util.Date} — is rejected by the engine with
     * its own diagnostic, so the compiler stays the authority and this class adds no cross-kind
     * rule of its own.
     */
    public InstallResult installImport(String simpleName, String fullyQualifiedName,
            boolean staticImport, String verbatimSource, String resourcePath) {
        Optional<Snippet> previous = activeImportOf(fullyQualifiedName);
        previous.ifPresent(old -> byId.put(old.id(), old.withStatus(SnippetStatus.OVERWRITTEN)));

        SnippetId id = new SnippetId(nextId++);
        Snippet installed = new Snippet.Import(id, simpleName, fullyQualifiedName, staticImport,
                verbatimSource, resourcePath, SnippetStatus.ACTIVE);
        byId.put(id, installed);
        return new InstallResult(installed, previous.orElse(null));
    }

    /**
     * The redefinition bookkeeping shared by every installable kind: mark whatever was
     * previously {@code ACTIVE} under this name {@code OVERWRITTEN}, assign a fresh id, never
     * reuse one. Only the {@link Snippet} subtype constructed varies by {@code kind} — stops at
     * the two kinds a real caller exists for (P-4); a third arrives only when a third caller
     * does.
     */
    private InstallResult install(SnippetKind kind, String definedName, String verbatimSource,
            String resourcePath) {
        Optional<Snippet> previous = activeByName(definedName);
        previous.ifPresent(old -> byId.put(old.id(), old.withStatus(SnippetStatus.OVERWRITTEN)));

        SnippetId id = new SnippetId(nextId++);
        Snippet installed = switch (kind) {
            case DECLARE -> new Snippet.Declaration(
                    id, definedName, verbatimSource, resourcePath, SnippetStatus.ACTIVE);
            case RULE -> new Snippet.Rule(
                    id, definedName, verbatimSource, resourcePath, SnippetStatus.ACTIVE);
            case FUNCTION -> new Snippet.Function(
                    id, definedName, verbatimSource, resourcePath, SnippetStatus.ACTIVE);
            case QUERY -> new Snippet.Query(
                    id, definedName, verbatimSource, resourcePath, SnippetStatus.ACTIVE);
            default -> throw new IllegalArgumentException("no Snippet subtype installable for " + kind);
        };
        byId.put(id, installed);

        return new InstallResult(installed, previous.orElse(null));
    }

    /**
     * The id {@link #installDeclaration} will hand out next, without reserving it. Exists so
     * a caller — {@code Shell}, task T8 — can compute a snippet's permanent resource path
     * (via {@code ResourceNamer}) to try a build with, before knowing whether that build will
     * succeed; {@code installDeclaration} is only ever called after it has (this class's own
     * class Javadoc). Safe only because the shell is single-threaded by design (no caller
     * between the preview and the matching {@code installDeclaration} call could observe or
     * advance {@code nextId} in between) — see solution-design.adoc's Design Patterns, "no
     * event bus". A preview that is never followed by the matching install simply leaves a
     * gap in the id sequence, which {@link SnippetId}'s own contract already allows.
     */
    public SnippetId previewNextId() {
        return new SnippetId(nextId);
    }

    /**
     * The currently active import of exactly this fully-qualified name, if any (US-06) — what
     * an import's supersession keys on, and deliberately not {@link #activeByName}, which is
     * kind-agnostic because US-14's declare/rule redefinition depends on it being so. See
     * {@link #installImport} for why the full name rather than the simple one.
     */
    public Optional<Snippet> activeImportOf(String fullyQualifiedName) {
        return byId.values().stream()
                .filter(s -> s.status() == SnippetStatus.ACTIVE)
                .filter(Snippet.Import.class::isInstance)
                .map(Snippet.Import.class::cast)
                .filter(imported -> imported.fullyQualifiedName().equals(fullyQualifiedName))
                .findFirst()
                .map(Snippet.class::cast);
    }

    /**
     * Every snippet of {@code kind} ever installed, whatever its current status (US-06) — what
     * {@code C-20}'s pre-check reads, because a *dropped* import still holds the simple-name
     * binding it created: removing the resource stops the name resolving but never releases the
     * binding, so "is this name already bound" is a question about history, not about what is
     * currently active.
     */
    public List<Snippet> everByKind(SnippetKind kind) {
        return byId.values().stream().filter(s -> s.kind() == kind).toList();
    }

    /** The currently active snippet by this name, regardless of kind, if any. */
    public Optional<Snippet> activeByName(String definedName) {
        return byId.values().stream()
                .filter(s -> s.status() == SnippetStatus.ACTIVE)
                .filter(s -> s.definedName().equals(definedName))
                .findFirst();
    }

    /** A snippet by id, whatever its current status — an id is permanent once assigned. */
    public Optional<Snippet> byId(SnippetId id) {
        return Optional.ofNullable(byId.get(id));
    }

    /**
     * Every snippet ever installed, in id order, whatever its current status (US-26) — the
     * whole record, where {@link #activeByName}/{@link #byId}/{@link #activeByKind} each
     * answer a narrower question. Filtering by status or kind is the caller's job ({@code
     * ListCommand}); this class stays the plain {@code LinkedHashMap} its own class Javadoc
     * describes, only its read surface grows.
     */
    public List<Snippet> all() {
        return List.copyOf(byId.values());
    }

    /** Every currently active snippet of this kind, in the order their ids were assigned. */
    public List<Snippet> activeByKind(SnippetKind kind) {
        return byId.values().stream()
                .filter(s -> s.status() == SnippetStatus.ACTIVE)
                .filter(s -> s.kind() == kind)
                .toList();
    }

    /**
     * Clears every snippet this store holds and restarts ids at 1 — {@code /reset}'s own
     * primitive (US-03). Unlike {@link #drop}, which leaves a snippet addressable by its old id
     * forever, a full reset wipes the session back to its starting state (the story's own
     * wording): a session that has never defined anything hands out {@code 1} first, so a reset
     * one should too, rather than continuing a sequence that names definitions nobody can see
     * any more.
     */
    public void reset() {
        byId.clear();
        nextId = 1;
    }

    /** Marks a snippet dropped. It stops appearing in active lookups but remains by id. */
    public Snippet drop(SnippetId id) {
        Snippet current = byId(id).orElseThrow(() -> new NoSuchElementException("no snippet with id " + id.value()));
        Snippet dropped = current.withStatus(SnippetStatus.DROPPED);
        byId.put(id, dropped);
        return dropped;
    }

    /**
     * The outcome of {@link #installDeclaration}: the snippet just installed, and — when
     * this call was a redefinition — the snippet it superseded, needed to report "was
     * snippet N" (US-14).
     */
    public record InstallResult(Snippet installed, @Nullable Snippet previous) {
    }
}
