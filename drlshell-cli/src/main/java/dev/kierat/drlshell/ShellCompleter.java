package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jline.builtins.Completers;
import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.ParsedLine;
import org.jline.reader.impl.DefaultParser;

import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.FieldDetail;
import dev.kierat.drlshell.spi.FieldDescriptor;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@code Tab} completion: command names, type names, field names, definition names
 * (query/rule/snippet) and filesystem paths, all from one {@link Completer} attached at the
 * single {@code LineReaderBuilder} call site ({@code DrlShell.runInteractive}).
 *
 * <p><b>Lives outside {@link Shell} on purpose.</b> Nothing below {@code Shell.execute} may
 * know a terminal exists - this class is driver-layer, JLine-aware, the same company
 * {@link InteractiveDriver}/{@link DrlShell} already keep. It reads {@link Shell} only
 * through plain, non-JLine accessors ({@code ruleBaseInspector()}, {@code factCodec()},
 * {@code snippetStore()}, {@code activeImportedTypeNames()}, {@code sessionClassLoader()},
 * {@code classpathEntries()},
 * {@code commandRegistry()}).
 *
 * <p><b>Self-filters by the prefix already typed, deliberately not JLine's own default
 * convention.</b> {@link Completer}'s own contract says a completer need not filter - the
 * {@code LineReader} sorts and filters candidates by whatever is already typed. This class does
 * it anyway: every candidate it returns already matches what the user typed so far, which is
 * what makes a direct, unit-level assertion on {@link #complete}'s returned candidates
 * meaningful regardless of how a real {@code LineReaderImpl} would additionally filter them.
 *
 * <p><b>Never calls {@link Shell#execute}, never mutates anything.</b> Every read below is a
 * plain getter or a local string scan; nothing here can fail for a malformed line, so this
 * class never throws - an unrecognized command, an unparsable argument, or a type this project
 * cannot resolve all fall through to "no candidates," the same "degrade, never throw" discipline
 * {@code RuleBaseInspector}'s own cast to {@code RuleImpl} already established.
 */
public final class ShellCompleter implements Completer {

    /** A leading {@code $N} handle id, and the whitespace separating it from the value slot. */
    private static final Pattern LEADING_HANDLE_ID = Pattern.compile("^\\$\\d+\\s+");

    private final Shell shell;

    public ShellCompleter(Shell shell) {
        this.shell = shell;
    }

    @Override
    public void complete(LineReader reader, ParsedLine parsedLine, List<Candidate> candidates) {
        String beforeCursor = parsedLine.line().substring(0, parsedLine.cursor());
        int slash = firstNonWhitespace(beforeCursor);
        if (slash < 0 || beforeCursor.charAt(slash) != '/') {
            return; // only a /command context is completable
        }
        String afterSlash = beforeCursor.substring(slash + 1);
        int space = afterSlash.indexOf(' ');
        if (space < 0) {
            completeCommandName(afterSlash, candidates);
            return;
        }
        String commandName = afterSlash.substring(0, space);
        String argsSoFar = afterSlash.substring(space + 1);
        dispatchArgumentCompletion(reader, commandName, argsSoFar, candidates);
    }

    private static int firstNonWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    // --------------------------------------------------------------------------- command names

    private void completeCommandName(String typedSoFar, List<Candidate> candidates) {
        for (ShellCommand command : shell.commandRegistry().all()) {
            if (command.name().startsWith(typedSoFar)) {
                candidates.add(new Candidate("/" + command.name(), "/" + command.name(),
                        null, command.help(), null, null, true));
            }
        }
    }

    // ------------------------------------------------------------------------ argument dispatch

    private void dispatchArgumentCompletion(LineReader reader, String commandName, String argsSoFar,
            List<Candidate> candidates) {
        switch (commandName) {
            case "open" -> completePath(reader, argsSoFar, candidates);
            case "save" -> {
                if (argsSoFar.indexOf(' ') < 0) {
                    completePath(reader, argsSoFar, candidates);
                }
            }
            case "classpath" -> {
                if (argsSoFar.startsWith("add ")) {
                    String pathFragment = argsSoFar.substring("add ".length());
                    if (pathFragment.indexOf(' ') < 0) {
                        completePath(reader, pathFragment, candidates);
                    }
                } else if (argsSoFar.startsWith("remove ")) {
                    // The filesystem is the wrong source here: the only removable paths are the
                    // ones the session actually carries, and offering anything else invites a
                    // command that can only be refused.
                    completeClasspathEntries(argsSoFar.substring("remove ".length()), candidates);
                }
                // "/classpath" bare, or a subcommand not yet fully typed: no path position
                // exists yet to complete.
            }
            case "query" -> {
                if (argsSoFar.indexOf('(') >= 0) {
                    completeTypeOrField(argsSoFar, candidates);
                } else {
                    completeActiveNames(SnippetKind.QUERY, argsSoFar, candidates);
                }
            }
            case "rules" -> completeRuleNames(argsSoFar, candidates);
            case "drop" -> completeDropTargets(argsSoFar, candidates);
            case "insert", "facts", "delete", "update" ->
                    completeTypeOrField(lastTopLevelSegment(patternSlotOf(argsSoFar)), candidates);
            case "fire" -> completeAgendaGroupNames(argsSoFar, candidates);
            default -> { /* no completion source for this command */ }
        }
    }

    /**
     * The entries currently on the session classpath, for {@code /classpath remove}. Read
     * through the same {@code RuleBase} accessor {@code /classpath}'s own listing uses, so a
     * completion can never offer an entry the command would then refuse.
     */
    private void completeClasspathEntries(String fragment, List<Candidate> candidates) {
        if (!shell.hasLocalContent()) {
            return; // T-11: no session classpath to read - /classpath itself is refused here too
        }
        for (String entry : shell.classpathEntries()) {
            if (entry.startsWith(fragment)) {
                candidates.add(new Candidate(entry));
            }
        }
    }

    /** `/insert`'s own multi-fact syntax separates facts with a top-level `;` - only the last matters here. */
    private static String lastTopLevelSegment(String argsSoFar) {
        List<String> segments = dev.kierat.drlshell.memory.ValueText.splitTopLevel(argsSoFar, ';');
        return segments.isEmpty() ? argsSoFar : segments.get(segments.size() - 1).stripLeading();
    }

    /**
     * {@code argsSoFar} with the leading tokens that are not part of a type or field pattern
     * removed: a handle id and an {@code --all} flag.
     *
     * <p>Without this, the type/field completion was handed the whole argument and derived a type
     * name of {@code "$1 Person"} or {@code "--all Person"}, which matches no declared type - so
     * <b>every</b> completion after a handle id or an {@code --all} silently offered nothing.
     * Silently is the operative word: an empty candidate list is indistinguishable at the prompt
     * from "nothing matches what you typed".
     *
     * <p>Deliberately a small, positional strip rather than per-command argument parsing. This
     * class refuses to own an argument grammar - a command's argument is one opaque string until
     * its own collaborator parses it - and both tokens are recognizable without one. A handle id
     * is stripped only when a further token follows it, so {@code /update $1}, still being typed,
     * is left alone rather than treated as an empty value slot.
     */
    private static String patternSlotOf(String argsSoFar) {
        String remaining = argsSoFar.stripLeading();
        if (remaining.startsWith("--all ")) {
            remaining = remaining.substring("--all ".length()).stripLeading();
        }
        Matcher handleId = LEADING_HANDLE_ID.matcher(remaining);
        return handleId.find() ? remaining.substring(handleId.end()) : remaining;
    }

    // --------------------------------------------------------------------------------- paths

    private void completePath(LineReader reader, String pathFragment, List<Candidate> candidates) {
        Completers.FileNameCompleter fileNameCompleter = new Completers.FileNameCompleter();
        ParsedLine syntheticLine = new DefaultParser().parse(pathFragment, pathFragment.length());
        fileNameCompleter.complete(reader, syntheticLine, candidates);
    }

    // ------------------------------------------------------------------- type / field completion

    /**
     * Completes a type name or a field name: before the pattern's first unmatched {@code (}, a
     * type name is being typed; after it, a field name is. Reuses {@code ValueText}'s own
     * quote-aware scanners rather than a second parser.
     */
    private void completeTypeOrField(String patternText, List<Candidate> candidates) {
        int openParen = patternText.indexOf('(');
        if (openParen < 0) {
            completeTypeName(patternText.strip(), candidates);
            return;
        }
        String typeName = patternText.substring(0, openParen).strip();
        String body = patternText.substring(openParen + 1);
        List<String> segments = dev.kierat.drlshell.memory.ValueText.splitTopLevel(body, ',');
        String fieldPrefix = segments.isEmpty() ? "" : segments.get(segments.size() - 1).stripLeading();
        List<String> alreadyUsed = segments.subList(0, Math.max(0, segments.size() - 1)).stream()
                .map(ShellCompleter::fieldNameOf)
                .flatMap(Optional::stream)
                .toList();
        completeFieldName(typeName, fieldPrefix, alreadyUsed, candidates);
    }

    private static Optional<String> fieldNameOf(String segment) {
        int eq = segment.indexOf('=');
        return eq < 0 ? Optional.empty() : Optional.of(segment.substring(0, eq).strip());
    }

    /**
     * {@code T-11}: an attached session has no {@code RuleBaseInspector} to read ({@code
     * ruleBase()} throws for one, {@code D-attached}) - completion reads {@link
     * Shell#completionTypesSnapshot()} instead, the cache {@code SessionRouter} populated once
     * at attach time, never calling into {@link #shell}'s engine from here. A local session's
     * own path is unchanged: {@code ruleBaseInspector()} and imported names, read live, exactly
     * as {@code 1.1.0} did.
     */
    private void completeTypeName(String typedSoFar, List<Candidate> candidates) {
        if (!shell.hasLocalContent()) {
            for (TypeDescriptor type : shell.completionTypesSnapshot()) {
                if (type.name().startsWith(typedSoFar)) {
                    candidates.add(new Candidate(type.name()));
                }
            }
            return;
        }
        for (RuleBaseInspector.TypeAttributes type : shell.ruleBaseInspector().types()) {
            if (type.name().startsWith(typedSoFar)) {
                candidates.add(new Candidate(type.name()));
            }
        }
        for (String fullyQualifiedName : shell.activeImportedTypeNames()) {
            if (fullyQualifiedName.endsWith(".*")) {
                // A wildcard names no type. Listing what it reaches would mean scanning the
                // session classpath for every class in the package, which completion never does.
                continue;
            }
            String simpleName = simpleNameOf(fullyQualifiedName);
            if (simpleName.startsWith(typedSoFar)) {
                candidates.add(new Candidate(simpleName));
            }
        }
    }

    private void completeFieldName(String typeName, String fieldPrefix, List<String> alreadyUsed,
            List<Candidate> candidates) {
        if (!shell.hasLocalContent()) {
            shell.completionTypesSnapshot().stream()
                    .filter(type -> type.name().equals(typeName))
                    .findFirst()
                    .ifPresent(type -> {
                        for (FieldDescriptor field : type.fields()) {
                            offerField(field.name(), fieldPrefix, alreadyUsed, candidates);
                        }
                    });
            return;
        }
        Optional<RuleBaseInspector.TypeAttributes> declared = shell.ruleBaseInspector().types().stream()
                .filter(type -> type.name().equals(typeName))
                .findFirst();
        if (declared.isPresent()) {
            for (RuleBaseInspector.FieldAttribute field : declared.get().fields()) {
                offerField(field.name(), fieldPrefix, alreadyUsed, candidates);
            }
            return;
        }
        // A single-type import naming it, or else the first wildcard package holding a class of
        // that name - one named class loaded locally, never a package listed. Single-type imports
        // are tried first, as they take precedence in DRL and Java alike.
        shell.activeImportedTypeNames().stream()
                .sorted(java.util.Comparator.comparing((String fqn) -> fqn.endsWith(".*")))
                .map(fqn -> fqn.endsWith(".*") ? fqn.substring(0, fqn.length() - 1) + typeName : fqn)
                .filter(fqn -> simpleNameOf(fqn).equals(typeName))
                .map(fqn -> shell.factCodec().propertiesOf(fqn, shell.sessionClassLoader()))
                .filter(fields -> !fields.isEmpty())
                .findFirst()
                .ifPresent(fields -> {
                    for (FieldDetail field : fields) {
                        offerField(field.name(), fieldPrefix, alreadyUsed, candidates);
                    }
                });
    }

    private static void offerField(String fieldName, String fieldPrefix, List<String> alreadyUsed,
            List<Candidate> candidates) {
        if (fieldName.startsWith(fieldPrefix) && !alreadyUsed.contains(fieldName)) {
            candidates.add(new Candidate(fieldName + " = "));
        }
    }

    private static String simpleNameOf(String fullyQualifiedName) {
        int lastDot = fullyQualifiedName.lastIndexOf('.');
        return lastDot < 0 ? fullyQualifiedName : fullyQualifiedName.substring(lastDot + 1);
    }

    // ------------------------------------------------------------------------ definition names

    private void completeActiveNames(SnippetKind kind, String typedSoFar, List<Candidate> candidates) {
        for (Snippet snippet : shell.snippetStore().activeByKind(kind)) {
            if (snippet.definedName().startsWith(typedSoFar)) {
                candidates.add(new Candidate(snippet.definedName()));
            }
        }
    }

    private void completeRuleNames(String typedSoFar, List<Candidate> candidates) {
        if (!shell.hasLocalContent()) {
            return; // T-11: no cached rule snapshot exists yet - /rules itself needs local content too
        }
        for (RuleBaseInspector.RuleAttributes rule : shell.ruleBaseInspector().rules()) {
            if (rule.name().startsWith(typedSoFar)) {
                candidates.add(new Candidate(rule.name()));
            }
        }
    }

    private static final String AGENDA_GROUP_FLAG = "--agenda-group ";

    /** {@code /fire --agenda-group <g>}: every distinct group name some rule declares. */
    private void completeAgendaGroupNames(String argsSoFar, List<Candidate> candidates) {
        if (!argsSoFar.startsWith(AGENDA_GROUP_FLAG) || !shell.hasLocalContent()) {
            // T-11: no cached rule snapshot exists for an attachment - degrades to no
            // candidates rather than reaching ruleBaseInspector(), which would throw.
            return;
        }
        String typedSoFar = argsSoFar.substring(AGENDA_GROUP_FLAG.length());
        java.util.LinkedHashSet<String> offered = new java.util.LinkedHashSet<>();
        for (RuleBaseInspector.RuleAttributes rule : shell.ruleBaseInspector().rules()) {
            String group = rule.agendaGroup();
            if (group != null && group.startsWith(typedSoFar) && offered.add(group)) {
                candidates.add(new Candidate(group));
            }
        }
    }

    /** {@code /drop <id> | <kind> <name>}: both documented forms, offered together. */
    private void completeDropTargets(String typedSoFar, List<Candidate> candidates) {
        List<Snippet> active = new ArrayList<>();
        for (SnippetKind kind : SnippetKind.values()) {
            for (Snippet snippet : shell.snippetStore().activeByKind(kind)) {
                active.add(snippet);
            }
        }
        for (Snippet snippet : active) {
            // The kind's label, not its enum name lowercased: /drop parses "<kind> <name>" by
            // label, and a declared type's label is "type", not "declare". The other five kinds
            // coincide either way.
            String kindNamePair = snippet.kind().label() + " " + snippet.definedName();
            if (kindNamePair.startsWith(typedSoFar)) {
                candidates.add(new Candidate(kindNamePair));
            }
            String idText = String.valueOf(snippet.id().value());
            if (snippet.status() == SnippetStatus.ACTIVE && idText.startsWith(typedSoFar)) {
                candidates.add(new Candidate(idText));
            }
        }
    }
}
