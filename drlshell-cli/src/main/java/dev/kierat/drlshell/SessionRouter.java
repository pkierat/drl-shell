package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import dev.kierat.drlshell.command.CommandAvailability;
import dev.kierat.drlshell.command.ConnectCommand;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.spi.Connector;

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

    /**
     * Registers {@code connector}, exactly as {@code DrlShell}'s own {@code --connector-path}
     * discovery does at startup ({@code registry.context().registerConnector(connector)}) - a
     * public seam for a caller that cannot reach {@link SessionRegistry#context()} directly
     * because it lives outside this package, e.g. an acceptance step under {@code
     * dev.kierat.drlshell.acceptance} that needs a {@code FakeConnector}.
     */
    public void registerConnector(Connector connector) {
        registry.context().registerConnector(connector);
    }

    public Optional<Outcome> execute(String line) {
        Optional<String> sessionArgs = sessionArguments(line);
        if (sessionArgs.isPresent()) {
            return Optional.of(addressed(sessionArgs.get())
                    ? new Outcome.CommandNotSessionScoped("session")
                    : handleSession(sessionArgs.get()));
        }
        Optional<String> connectArgs = connectArguments(line);
        if (connectArgs.isPresent()) {
            return Optional.of(addressed(connectArgs.get())
                    ? new Outcome.CommandNotSessionScoped("connect")
                    : handleConnect(connectArgs.get()));
        }
        return executeAddressed(line);
    }

    /**
     * {@code US-58}: both commands this router answers are shell-scoped, so {@code --session}
     * written where an address would go is refused rather than being read as an argument -
     * the same answer {@link #executeAddressed} gives for {@code /history}, {@code /!} and
     * {@code /set}. Checked here because these two lines never reach that method at all.
     */
    private static boolean addressed(String arguments) {
        return arguments.equals(SESSION_FLAG) || arguments.startsWith(SESSION_FLAG + " ");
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
            return viaCurrent(line);
        }
        int firstSpace = stripped.indexOf(' ');
        String commandToken = firstSpace < 0 ? stripped : stripped.substring(0, firstSpace);
        String rest = firstSpace < 0 ? "" : stripped.substring(firstSpace + 1).stripLeading();

        if (rest.equals("--") || rest.startsWith("-- ")
                || !(rest.equals(SESSION_FLAG) || rest.startsWith(SESSION_FLAG + " "))) {
            return viaCurrent(line);
        }
        String afterFlag = rest.length() == SESSION_FLAG.length()
                ? "" : rest.substring(SESSION_FLAG.length() + 1).stripLeading();
        if (afterFlag.isEmpty()) {
            // "--session" with nothing after it names no address - left for the command itself.
            return viaCurrent(line);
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
        return attributeSession(result, id.get());
    }

    /** No {@code --session} address in {@code line} - forwarded to whichever session is current. */
    private Optional<Outcome> viaCurrent(String line) {
        return attributeSession(registry.currentShell().execute(line), registry.current());
    }

    /**
     * {@code US-43}'s fifth scenario: once more than one session is live, a reduced or refused
     * answer names which one it came from. {@code Shell} never knows this about itself ({@code
     * Q-19}'s {@code D-1}), so this is the one place it is filled in - by {@code instanceof}
     * against {@link Outcome.SessionAttributable}, the outcome's own declaration, never a switch
     * over every {@code Outcome} case naming the ones that qualify (the identical defect shape
     * {@code ScriptRunner}'s own note in {@code CLAUDE.md} already names). A one-session shell's
     * wording is untouched: this is a no-op whenever {@link SessionRegistry#size()} is 1.
     */
    private Optional<Outcome> attributeSession(Optional<Outcome> result, SessionId id) {
        return CommandUnavailableAttribution.attribute(result, registry.size(), id, registry.aliasOf(id));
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

    /**
     * {@code /connect} recognized the same way {@code /session} is - above {@link Shell#execute},
     * because attaching mints a session and only {@link SessionRegistry} can do that ({@code
     * D-attached}, T-7, M18). Unlike {@code /session}, {@code /connect} takes no bare form: an
     * address is always required, so {@code "/connect"} alone falls through to {@link
     * #executeAddressed} and reaches {@code Shell} as an unknown command - naming that plainly
     * ("usage: ...") is this method's own job, not a silent no-op.
     */
    private static Optional<String> connectArguments(String line) {
        String stripped = line.strip();
        if (stripped.startsWith("/connect ")) {
            return Optional.of(stripped.substring("/connect ".length()).strip());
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

    /**
     * {@code T-7}, {@code US-42}'s first four scenarios. The alias, when given, is validated
     * before {@link Connector#attach} is ever called ({@code US-42}'s fourth scenario: "no
     * connection was opened") - {@link SessionRegistry#attach} validates it again, which is
     * harmless and keeps that method the single source of truth for the grammar, but this
     * earlier check is what keeps a doomed alias from spending a real attach attempt first.
     */
    private Outcome handleConnect(String arguments) {
        String[] tokens = arguments.isBlank() ? new String[0] : arguments.split("\\s+");
        if (tokens.length == 0) {
            return new Outcome.NoOp(ConnectCommand.USAGE);
        }
        String address = tokens[0];
        String modeToken = null;
        String alias = null;
        String connectorName = null;
        for (int i = 1; i < tokens.length; i++) {
            String flag = tokens[i];
            boolean hasValue = i + 1 < tokens.length;
            if (flag.equals("--mode") && hasValue) {
                modeToken = tokens[++i];
            } else if (flag.equals("--alias") && hasValue) {
                alias = tokens[++i];
            } else if (flag.equals("--connector") && hasValue) {
                connectorName = tokens[++i];
            } else {
                return new Outcome.NoOp(ConnectCommand.USAGE);
            }
        }
        if (modeToken == null) {
            return new Outcome.NoOp("/connect requires --mode read-only|read-write - "
                    + "Q-8's own decision: the mode is chosen when the connection is made");
        }
        Connector.Mode mode = switch (modeToken) {
            case "read-only" -> Connector.Mode.READ_ONLY;
            case "read-write" -> Connector.Mode.READ_WRITE;
            default -> null;
        };
        if (mode == null) {
            return new Outcome.NoOp("--mode must be read-only or read-write, not '" + modeToken + "'");
        }
        if (alias != null) {
            SessionRegistry.AliasResult validated = registry.validateAlias(alias);
            if (validated instanceof SessionRegistry.AliasResult.Refused refused) {
                return new Outcome.SessionAliasRefused(refused.reason());
            }
        }

        List<Connector> discovered = registry.context().connectors();
        Connector connector;
        if (connectorName != null) {
            Optional<Connector> found = registry.context().connector(connectorName);
            if (found.isEmpty()) {
                return new Outcome.NoOp("no connector named '" + connectorName + "' - discovered: "
                        + names(discovered));
            }
            connector = found.get();
        } else if (discovered.size() == 1) {
            connector = discovered.get(0);
        } else if (discovered.isEmpty()) {
            return new Outcome.NoOp("no connector discovered - pass --connector-path <path> at startup");
        } else {
            return new Outcome.NoOp("more than one connector discovered - name one with "
                    + "--connector: " + names(discovered));
        }

        Connector.AttachResult attachResult = connector.attach(address, mode);
        return switch (attachResult) {
            case Connector.AttachResult.Refused(var reason) -> new Outcome.ConnectRefused(connector.name(), reason);
            case Connector.AttachResult.Attached(var engine, var attachedMode) -> {
                var modeContext = new CommandAvailability.ModeContext(
                        Optional.of(attachedMode), connector.supportedModes());
                SessionRegistry.CreateResult created =
                        registry.attach(Optional.ofNullable(alias), engine, modeContext);
                yield switch (created) {
                    case SessionRegistry.CreateResult.Created c -> {
                        // T-11: once, here, at attach time - never from ShellCompleter itself.
                        registry.shellOf(c.id()).orElseThrow().refreshCompletionSnapshot();
                        yield new Outcome.Attached(
                                c.id(), registry.aliasOf(c.id()), connector.name(), address, attachedMode);
                    }
                    // Unreachable in practice - the alias was already validated above - but
                    // SessionRegistry.attach's own signature can still refuse, and a caller must
                    // not assume a check performed twice can never disagree with itself.
                    case SessionRegistry.CreateResult.Refused r -> new Outcome.SessionAliasRefused(r.reason());
                };
            }
        };
    }

    private static String names(List<Connector> connectors) {
        return connectors.isEmpty() ? "(none)" : String.join(", ", connectors.stream().map(Connector::name).toList());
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
