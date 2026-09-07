package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import dev.kierat.drlshell.command.ShellCommand;

/**
 * The seam above {@link Shell#execute} {@code Q-19}'s {@code D-1} obliges: {@code /session} is
 * handled here, against the {@link SessionRegistry}, because {@link Shell} is never handed the
 * registry - a session addressing itself would mean every {@link Shell} knowing it is one of
 * several, which nothing below {@code Shell.execute} needs to (`D-7`). Every other line is
 * forwarded, verbatim, to whichever session is current.
 *
 * <p>This is deliberately the reason a router sits <em>above</em> {@code Shell.execute} rather
 * than {@code Shell} learning to delegate: a pending buffer or a pending confirmation in the
 * current session must never block a {@code /session} switch - {@code US-55}'s own "A half-typed
 * definition survives a switch" and "A pending confirmation belongs to the session that asked"
 * scenarios both depend on {@code /session} being recognized before either ever reaches {@link
 * Shell#execute}.
 */
public final class SessionRouter implements AutoCloseable {

    /**
     * {@code D-4}'s own reserved words - {@code /session}'s subcommand names, read fresh by
     * {@link SessionRegistry} through a {@code Supplier}, so a subcommand added here later cannot
     * leave a stale reserved-word list behind at the registry (the same discipline {@code D-3}
     * names, and {@code ScriptRunner}'s own note in {@code CLAUDE.md} is the defect shape it
     * avoids).
     */
    public static final Set<String> SUBCOMMAND_NAMES = Set.of("new", "close", "rename", "list");

    private static final String ALIAS_OPTION = "--alias ";
    private static final String SESSION_FLAG = "--session";

    private final SessionRegistry registry;

    public SessionRouter(SessionRegistry registry) {
        this.registry = registry;
        // Q-19's own "the router strips the address" deviation (CLAUDE.md): a replayed history
        // entry that named --session must be re-addressed through this router, not misread as
        // an ordinary argument string by whichever Shell happens to handle the replay.
        registry.context().setReplayExecutor(this::execute);
    }

    public SessionRegistry registry() {
        return registry;
    }

    public Optional<Outcome> execute(String line) {
        Optional<String> arguments = sessionArguments(line);
        if (arguments.isPresent()) {
            return Optional.of(handleSession(arguments.get()));
        }
        return executeAddressed(line);
    }

    /**
     * {@code D-2}: {@code --session <id|alias>} is recognized only in first position - the token
     * immediately after the command name, nowhere else in the argument text - and only on a
     * command line, never on DRL (which cannot be addressed at all, {@code D-2}). {@code --} in
     * that same position ends address scanning outright, so a command whose own arguments
     * legitimately start with {@code --session}/{@code --} is never misread.
     */
    private Optional<Outcome> executeAddressed(String line) {
        String stripped = line.strip();
        if (!stripped.startsWith("/")) {
            return registry.currentShell().execute(line);
        }
        int firstSpace = stripped.indexOf(' ');
        String commandToken = firstSpace < 0 ? stripped : stripped.substring(0, firstSpace);
        String rest = firstSpace < 0 ? "" : stripped.substring(firstSpace + 1).stripLeading();

        if (rest.equals("--") || rest.startsWith("-- ")
                || !(rest.equals(SESSION_FLAG) || rest.startsWith(SESSION_FLAG + " "))) {
            return registry.currentShell().execute(line);
        }
        String afterFlag = rest.length() == SESSION_FLAG.length()
                ? "" : rest.substring(SESSION_FLAG.length() + 1).stripLeading();
        if (afterFlag.isEmpty()) {
            // "--session" with nothing after it names no address - left for the command itself.
            return registry.currentShell().execute(line);
        }
        String[] afterFlagParts = afterFlag.split("\\s+", 2);
        String token = afterFlagParts[0];
        String remainderArgs = afterFlagParts.length > 1 ? afterFlagParts[1] : "";

        Optional<SessionId> id = registry.resolve(token);
        if (id.isEmpty()) {
            return Optional.of(unknownSession(token));
        }
        Shell target = registry.shellOf(id.get()).orElseThrow();

        String commandName = commandToken.substring(1);
        Optional<ShellCommand> command = target.commandRegistry().find(commandName);
        if (command.isPresent() && command.get().scope() == ShellCommand.Scope.SHELL) {
            return Optional.of(new Outcome.CommandNotSessionScoped(commandName));
        }

        String forwardedLine = remainderArgs.isEmpty() ? commandToken : commandToken + " " + remainderArgs;
        int before = target.historyEntries().size();
        Optional<Outcome> result = target.execute(forwardedLine);
        // D-verbatim: history shows what the author typed, not what was forwarded, so a later
        // /! replays to the session originally named even after the current target has moved.
        if (target.historyEntries().size() > before) {
            registry.context().historyStore().replaceLastText(line);
        }
        return result;
    }

    /** Empty unless {@code line}'s own first token, stripped, is exactly {@code /session}. */
    private static Optional<String> sessionArguments(String line) {
        String stripped = line.strip();
        if (stripped.equals("/session")) {
            return Optional.of("");
        }
        if (stripped.startsWith("/session ")) {
            return Optional.of(stripped.substring("/session ".length()).strip());
        }
        return Optional.empty();
    }

    private Outcome handleSession(String arguments) {
        if (arguments.isEmpty() || arguments.equals("list")) {
            return list();
        }
        String[] tokens = arguments.split("\\s+", 2);
        String rest = tokens.length > 1 ? tokens[1].strip() : "";
        return switch (tokens[0]) {
            case "new" -> create(rest);
            case "close" -> close(rest);
            case "rename" -> rename(rest);
            default -> switchTo(arguments.strip());
        };
    }

    private Outcome list() {
        List<Outcome.SessionRow> rows = new ArrayList<>();
        for (SessionRegistry.Entry entry : registry.list()) {
            rows.add(new Outcome.SessionRow(entry.id(), entry.alias(), entry.current()));
        }
        return new Outcome.SessionsListed(rows);
    }

    private Outcome create(String rest) {
        Optional<String> alias;
        if (rest.isEmpty()) {
            alias = Optional.empty();
        } else if (rest.startsWith(ALIAS_OPTION) && rest.length() > ALIAS_OPTION.length()) {
            alias = Optional.of(rest.substring(ALIAS_OPTION.length()).strip());
        } else {
            return new Outcome.NoOp("usage: /session new [--alias <name>]");
        }
        SessionRegistry.CreateResult result = registry.create(alias);
        return switch (result) {
            case SessionRegistry.CreateResult.Created created ->
                    new Outcome.SessionCreated(created.id(), registry.aliasOf(created.id()));
            case SessionRegistry.CreateResult.Refused refused -> new Outcome.SessionAliasRefused(refused.reason());
        };
    }

    private Outcome close(String rest) {
        if (rest.isEmpty()) {
            return new Outcome.NoOp("usage: /session close <id|alias>");
        }
        Optional<SessionId> id = registry.resolve(rest);
        if (id.isEmpty()) {
            return unknownSession(rest);
        }
        Optional<String> alias = registry.aliasOf(id.get());
        SessionRegistry.CloseResult result = registry.close(id.get());
        return switch (result) {
            case SessionRegistry.CloseResult.Closed closed -> new Outcome.SessionClosed(
                    closed.id(), alias, closed.newCurrent(), closed.newCurrent().flatMap(registry::aliasOf));
            // The only refusal SessionRegistry.close ever answers for an id resolve() just
            // proved live is "the last session" - resolve() cannot name an id that does not
            // exist, so there is no second refusal reason this arm could mean.
            case SessionRegistry.CloseResult.Refused ignored -> new Outcome.LastSessionCannotBeClosed();
        };
    }

    private Outcome rename(String rest) {
        String[] tokens = rest.split("\\s+", 2);
        if (tokens.length < 2 || tokens[0].isEmpty() || tokens[1].isBlank()) {
            return new Outcome.NoOp("usage: /session rename <id|alias> <new-alias>");
        }
        Optional<SessionId> id = registry.resolve(tokens[0]);
        if (id.isEmpty()) {
            return unknownSession(tokens[0]);
        }
        SessionRegistry.RenameResult result = registry.rename(id.get(), tokens[1].strip());
        return switch (result) {
            case SessionRegistry.RenameResult.Renamed renamed ->
                    new Outcome.SessionRenamed(renamed.id(), renamed.alias());
            case SessionRegistry.RenameResult.Refused refused -> new Outcome.SessionAliasRefused(refused.reason());
        };
    }

    private Outcome switchTo(String target) {
        Optional<SessionId> id = registry.resolve(target);
        if (id.isEmpty()) {
            return unknownSession(target);
        }
        registry.switchTo(id.get());
        return new Outcome.SessionSwitched(id.get(), registry.aliasOf(id.get()));
    }

    private Outcome unknownSession(String attempted) {
        List<String> live = new ArrayList<>();
        for (SessionRegistry.Entry entry : registry.list()) {
            live.add(entry.alias().map(alias -> entry.id() + " " + alias).orElse(entry.id().toString()));
        }
        return new Outcome.UnknownSession(attempted, live);
    }

    /** Every live session's rule base, released - {@code /exit}'s own call. */
    @Override
    public void close() {
        registry.close();
    }
}
