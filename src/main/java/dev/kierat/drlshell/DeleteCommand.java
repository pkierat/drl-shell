package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import org.kie.api.runtime.KieSession;
import org.kie.api.runtime.rule.FactHandle;

import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * {@code /delete $N [$M ...] | --all} (US-18): the first command to remove an entry from
 * {@link FactHandleRegistry} rather than only ever add one.
 *
 * <p>A multi-id delete resolves every token first ({@link FactHandleRegistry#resolve}, purely
 * read-only) and retracts nothing until every one resolves — the same all-or-nothing
 * discipline {@code InsertCommand} already applies to a multi-value {@code /insert} (P-6): one
 * unknown handle among several rejects the whole command, retracting none of the others. A
 * repeated id is deduplicated in first-occurrence order rather than double-processed
 * (docs/user-stories.adoc US-18 amendment, task T1).
 *
 * <p>Each fact's fields are read through {@link FactCodec#fieldsOf} <em>before</em> the
 * session-level delete: a handle's object cannot be read back once retracted, the same
 * ordering lesson C-13 (solution-design.adoc) forces on US-14's later redeclare-retraction.
 * {@code /delete --all} never reports individual values, only the count, per the story's own
 * wording — and never touches a definition, only {@code KieSession.delete}.
 */
final class DeleteCommand implements ShellCommand {

    private final FactHandleRegistry factHandleRegistry;
    private final FactCodec factCodec;
    private final KieSession session;

    DeleteCommand(FactHandleRegistry factHandleRegistry, FactCodec factCodec, KieSession session) {
        this.factHandleRegistry = factHandleRegistry;
        this.factCodec = factCodec;
        this.session = session;
    }

    @Override
    public String name() {
        return "delete";
    }

    @Override
    public String syntax() {
        return "/delete <$id> [<$id> ...] | --all";
    }

    @Override
    public String help() {
        return "Retract one or more facts by handle id, or every fact, from working memory.";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return new Outcome.NoOp("/delete requires at least one handle id, or --all");
        }
        if (trimmed.equals("--all")) {
            return deleteAll();
        }
        if (trimmed.startsWith("--all") || trimmed.contains("(")) {
            // Deleting by pattern, alone or combined with --all, is US-19's shape — named
            // rather than misread as a malformed handle list (P-10).
            return new Outcome.NoOp("deleting by pattern is not supported yet — use /delete $N instead");
        }

        List<String> tokens = new ArrayList<>(new LinkedHashSet<>(List.of(trimmed.split("\\s+"))));
        List<FactHandle> handles = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        for (String token : tokens) {
            Optional<FactHandle> handle = factHandleRegistry.resolve(token);
            if (handle.isEmpty()) {
                unresolved.add(token);
            } else {
                handles.add(handle.get());
            }
        }
        if (!unresolved.isEmpty()) {
            // Nothing below this point has run yet — no handle has been deleted, no id
            // released — so returning here leaves the session exactly as it was (P-6).
            return rejected(unresolved);
        }

        List<Outcome.Retracted> retracted = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            retracted.add(retractOne(tokens.get(i), handles.get(i)));
        }
        return retracted.size() == 1 ? retracted.get(0) : new Outcome.RetractedMany(retracted);
    }

    private Outcome.Retracted retractOne(String token, FactHandle handle) {
        Object fact = session.getObject(handle);
        List<Outcome.FieldValue> fields = factCodec.fieldsOf(fact).stream()
                .map(field -> new Outcome.FieldValue(field.name(), field.renderedValue()))
                .toList();
        String typeName = fact.getClass().getSimpleName();
        session.delete(handle);
        factHandleRegistry.release(token);
        int handleId = Integer.parseInt(token.substring(1));
        return new Outcome.Retracted(handleId, typeName, fields);
    }

    private Outcome deleteAll() {
        List<FactHandleRegistry.Entry> entries = factHandleRegistry.releaseAll();
        for (FactHandleRegistry.Entry entry : entries) {
            session.delete(entry.handle());
        }
        return new Outcome.AllRetracted(entries.size());
    }

    private static Outcome rejected(List<String> unresolved) {
        String message = unresolved.size() == 1
                ? "the handle " + unresolved.get(0) + " is unknown or has been retracted"
                : "these handles are unknown or have been retracted: " + String.join(", ", unresolved);
        return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                Optional.empty(), message, 1, OptionalInt.empty(), String.join(" ", unresolved))));
    }
}
