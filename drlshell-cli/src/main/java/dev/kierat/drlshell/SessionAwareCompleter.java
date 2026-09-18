package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;

import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.ParsedLine;
import org.jline.reader.impl.DefaultParser;

import dev.kierat.drlshell.command.ShellCommand;

/**
 * Tab completion above {@link ShellCompleter}, for session names.
 * {@code /session <TAB>} and {@code --session <TAB>} complete over every live id and alias;
 * completing an addressed command's own arguments (e.g. {@code /facts --session api Ord<TAB>})
 * strips the address first, exactly {@code SessionRouter} does before forwarding for execution,
 * and reads through to the <em>addressed</em> session, not the current one - offering a type
 * name {@code local} does not declare when {@code api} does would be worse than offering nothing.
 *
 * <p>Delegates every non-session case to an ordinary {@link ShellCompleter} built fresh around
 * whichever {@link Shell} is addressed, so none of that class's own completion logic is
 * duplicated here. Never calls {@link Shell#execute}, never mutates anything - the same
 * discipline {@link ShellCompleter}'s own class Javadoc states, unaffected by which session
 * answers.
 */
public final class SessionAwareCompleter implements Completer {

    private static final String SESSION_FLAG = "--session ";

    private final SessionRegistry registry;

    public SessionAwareCompleter(SessionRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void complete(LineReader reader, ParsedLine parsedLine, List<Candidate> candidates) {
        String beforeCursor = parsedLine.line().substring(0, parsedLine.cursor());
        int slash = firstNonWhitespace(beforeCursor);
        if (slash < 0 || beforeCursor.charAt(slash) != '/') {
            // A definition being typed belongs to the current session, as its pending buffer does (US-37).
            delegate(registry.currentShell(), reader, parsedLine, candidates);
            return;
        }
        String afterSlash = beforeCursor.substring(slash + 1);

        if (afterSlash.equals("session") || afterSlash.startsWith("session ")) {
            completeSessionCommand(afterSlash, candidates);
            return;
        }

        int space = afterSlash.indexOf(' ');
        if (space < 0) {
            delegate(registry.currentShell(), reader, parsedLine, candidates);
            return;
        }
        String commandName = afterSlash.substring(0, space);
        String argsSoFar = afterSlash.substring(space + 1);

        if (!argsSoFar.startsWith(SESSION_FLAG)) {
            delegate(registry.currentShell(), reader, parsedLine, candidates);
            addSessionFlagIfAccepted(commandName, argsSoFar, candidates);
            return;
        }
        String afterFlag = argsSoFar.substring(SESSION_FLAG.length());
        int tokenEnd = afterFlag.indexOf(' ');
        if (tokenEnd < 0) {
            // Still typing the address token itself.
            addSessionCandidates(afterFlag, candidates);
            return;
        }
        String token = afterFlag.substring(0, tokenEnd);
        Optional<SessionId> id = registry.resolve(token);
        if (id.isEmpty()) {
            return; // an address that resolves nowhere completes nothing, offers nothing
        }
        String remainder = afterFlag.substring(tokenEnd + 1);
        String strippedLine = "/" + commandName + " " + remainder;
        ParsedLine stripped = new DefaultParser().parse(strippedLine, strippedLine.length());
        delegate(registry.shellOf(id.get()).orElseThrow(), reader, stripped, candidates);
    }

    /**
     * {@code /session <TAB>}: every {@code SessionRouter} subcommand name plus every live id and
     * alias, matching what {@code /session}'s own grammar accepts in that position - a
     * subcommand or a switch target.
     */
    private void completeSessionCommand(String afterSession, List<Candidate> candidates) {
        String typedSoFar = afterSession.equals("session") ? "" : afterSession.substring("session ".length());
        if (typedSoFar.contains(" ")) {
            return; // completing a subcommand's own argument - not this class's concern yet
        }
        for (String subcommand : SessionRouter.SUBCOMMAND_NAMES) {
            if (subcommand.startsWith(typedSoFar)) {
                candidates.add(new Candidate(subcommand));
            }
        }
        addSessionCandidates(typedSoFar, candidates);
    }

    /**
     * {@code US-63} fifth scenario: {@code --session} belongs to the router, not to any command
     * ({@code CLAUDE.md}), so {@link ShellCompleter} never offers it - this is the one place it
     * is offered, and only where the router would actually accept it: the token being typed is
     * the first argument token (the only position {@code --session <id|alias>} is ever
     * recognized in), and {@code commandName} resolves to a {@link ShellCommand.Scope#SESSION}
     * command, never a {@link ShellCommand.Scope#SHELL} one.
     */
    private void addSessionFlagIfAccepted(String commandName, String argsSoFar, List<Candidate> candidates) {
        if (argsSoFar.indexOf(' ') >= 0 || !argsSoFar.startsWith("-")) {
            return;
        }
        String flag = SESSION_FLAG.strip();
        if (!flag.startsWith(argsSoFar)) {
            return;
        }
        Optional<ShellCommand> command = registry.currentShell().commandRegistry().find(commandName);
        if (command.isEmpty() || command.get().scope() == ShellCommand.Scope.SHELL) {
            return;
        }
        candidates.add(new Candidate(flag));
    }

    private void addSessionCandidates(String typedSoFar, List<Candidate> candidates) {
        for (SessionRegistry.Entry entry : registry.list()) {
            String id = String.valueOf(entry.id().value());
            if (id.startsWith(typedSoFar)) {
                candidates.add(new Candidate(id));
            }
            String alias = entry.alias();
            if (alias != null && alias.startsWith(typedSoFar)) {
                candidates.add(new Candidate(alias));
            }
        }
    }

    private static void delegate(Shell target, LineReader reader, ParsedLine parsedLine, List<Candidate> candidates) {
        new ShellCompleter(target).complete(reader, parsedLine, candidates);
    }

    private static int firstNonWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }
}
