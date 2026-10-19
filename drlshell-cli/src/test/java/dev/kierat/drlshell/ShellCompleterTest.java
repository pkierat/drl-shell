package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import org.jline.reader.Candidate;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.ParsedLine;
import org.jline.reader.Parser;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.Primitive;

/**
 * Unit-level completion tests - the edge cases the
 * acceptance feature's own happy-path scenarios do not cover: an empty registry, zero declared
 * types, and the cross-command negatives that keep the type/field arm from silently starting to
 * answer for {@code /rules}/{@code /drop} or vice versa.
 */
class ShellCompleterTest {

    private final Shell shell = new Shell();
    private final Terminal terminal = buildDumbTerminal();
    private final LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
    private final ShellCompleter completer = new ShellCompleter(shell);

    private static Terminal buildDumbTerminal() {
        try {
            return TerminalBuilder.builder()
                    .streams(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())
                    .system(false)
                    .dumb(true)
                    .build();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        shell.close();
        terminal.close();
    }

    private List<Candidate> complete(String typedSoFar) {
        List<Candidate> candidates = new ArrayList<>();
        ParsedLine parsedLine = ShellCompleter.parser().parse(typedSoFar, typedSoFar.length(), Parser.ParseContext.COMPLETE);
        completer.complete(reader, parsedLine, candidates);
        return candidates;
    }

    @Test
    @DisplayName("a line not starting with '/' offers nothing")
    void aLineNotStartingWithSlashOffersNothing() {
        assertThat(complete("declare Pers")).isEmpty();
    }

    @Test
    @DisplayName("a bare '/' offers command names, never throws")
    void aBareSlashOffersCommandNames() {
        assertThatCode(() -> complete("/")).doesNotThrowAnyException();
        assertThat(complete("/").stream().map(Candidate::value)).contains("/fire", "/help", "/insert");
    }

    @Test
    @DisplayName("zero declared types and zero imports offers no type-name candidates, never throws")
    void noDeclaredTypesOrImportsOffersNothing() {
        assertThatCode(() -> complete("/insert Pers")).doesNotThrowAnyException();
        assertThat(complete("/insert Pers")).isEmpty();
    }

    @Test
    @DisplayName("an unknown command offers no candidates")
    void anUnknownCommandOffersNothing() {
        assertThat(complete("/frobnicate some")).isEmpty();
    }

    @Test
    @DisplayName("/rules never reaches the type/field completion arm")
    void rulesNeverReachesTypeOrFieldCompletion() {
        shell.execute("declare Person\n    name : String\nend");
        // A field-shaped argument to /rules must not be mistaken for a pattern - /rules takes only
        // a bare name, and the dispatch arm is /insert|/facts|/delete|/update, not /rules.
        assertThat(complete("/rules Person(")).isEmpty();
    }

    @Test
    @DisplayName("/classpath with no 'add' yet offers no path candidates")
    void classpathWithNoAddYetOffersNothing() {
        assertThat(complete("/classpath ")).isEmpty();
        assertThat(complete("/classpath a")).isEmpty();
    }

    @Test
    @DisplayName("/drop offers 'type <Name>' for a declared type, the "
            + "spelling /drop's own SnippetKind.fromLabel actually parses - not 'declare "
            + "<Name>', DECLARE's own enum constant name lowercased, which /drop refuses")
    void dropOffersTheSpellingDropActuallyAccepts() {
        Outcome.Defined declared = (Outcome.Defined) shell.execute(
                "declare Person\n    name : String\nend").orElseThrow();

        List<String> candidates = complete("/drop ").stream().map(Candidate::value).toList();

        assertThat(candidates).contains("type Person").doesNotContain("declare Person");
        assertThat(shell.execute("/drop type Person").orElseThrow())
                .isInstanceOfSatisfying(Outcome.Dropped.class,
                        dropped -> assertThat(dropped.snippetId()).isEqualTo(declared.snippetId()));
    }

    @Test
    @DisplayName("completion never calls Shell.execute or mutates the session")
    void completionNeverMutatesTheSession() {
        shell.execute("declare Person\n    name : String\n    age : int\nend");
        shell.execute("/insert Person(name = \"Ann\", age = 30)");

        complete("/insert Pers");
        complete("/insert Person(na");
        complete("/rules adu");
        complete("/drop ");

        Outcome after = shell.execute("/facts").orElseThrow();
        assertThat(after).isInstanceOfSatisfying(Outcome.FactsListed.class,
                listed -> assertThat(listed.rows()).hasSize(1));
    }

    @Test
    @DisplayName("a field already present in the current argument is not offered again")
    void anAlreadyTypedFieldIsNotOfferedAgain() {
        shell.execute("declare Person\n    name : String\n    age : int\nend");
        List<String> values = complete("/insert Person(name = \"Ann\", a").stream()
                .map(Candidate::value).toList();
        assertThat(values).contains("age = ");
        assertThat(values).doesNotContain("name = ");
    }

    @Test
    @DisplayName("/update's value slot follows a $id, and the id must not be "
            + "read as part of the type name - the type position")
    void updateOffersTypeNamesAfterTheHandleId() {
        shell.execute("declare Person\n    name : String\n    age : int\nend");
        shell.execute("/insert Person(name = \"Ann\", age = 30)");

        List<String> values = complete("/update $1 Per").stream().map(Candidate::value).toList();

        assertThat(values)
                .as("/update <$id> <value> states the new value in /insert's own notation "
                        + ", and ShellCompleter dispatches \"update\" to the type/field "
                        + "arm on purpose - but the leading \"$1 \" was never stripped")
                .contains("Person");
    }

    @Test
    @DisplayName("/update's value slot offers field names once the type is typed")
    void updateOffersFieldNamesAfterTheHandleId() {
        shell.execute("declare Person\n    name : String\n    age : int\nend");
        shell.execute("/insert Person(name = \"Ann\", age = 30)");

        List<Candidate> candidates = complete("/update $1 Person(na");

        // Displayed as the field; inserted in place of JLine's whole word, "Person(na".
        assertThat(candidates).extracting(Candidate::displ).contains("name = ");
        assertThat(candidates).extracting(Candidate::value).contains("Person(name = ");
    }

    @Test
    @DisplayName("US-63: '/fire --' offers every option /fire declares that the session can honour")
    void fireDashDashOffersAllThreeOptions() {
        // --wait needs Primitive.AWAIT, which a local session declines (US-63 sixth scenario,
        // its own test below) - --force and --agenda-group need nothing and are offered here.
        List<String> values = complete("/fire --").stream().map(Candidate::value).toList();

        assertThat(values).containsExactlyInAnyOrder("--force", "--agenda-group");
    }

    @Test
    @DisplayName("US-63: '/delete --f' completes to '--force'")
    void deleteDashFCompletesToForce() {
        List<String> values = complete("/delete --f").stream().map(Candidate::value).toList();

        assertThat(values).containsExactly("--force");
    }

    @Test
    @DisplayName("US-63: a command with no options of its own offers none")
    void typesDashDashOffersNothing() {
        assertThat(complete("/types --")).isEmpty();
    }

    @Test
    @DisplayName("US-63: an option already on the line is not offered again")
    void anOptionAlreadyOnTheLineIsNotOfferedAgain() {
        // insert declares --force and --wait; --force is already on the line and must not
        // repeat, and --wait needs Primitive.AWAIT, which this local session declines - so
        // nothing is left to offer, which is itself proof --force was not offered a second time.
        List<String> values = complete("/insert --force --").stream().map(Candidate::value).toList();

        assertThat(values).isEmpty();
    }

    @Test
    @DisplayName("US-63: an option already on the line is not offered again, on an "
            + "attachment where the other option is otherwise honourable")
    void anOptionAlreadyOnTheLineIsNotOfferedAgainWhenTheOtherIsHonourable() {
        class AwaitCapableEngine implements Engine {
            @Override
            public boolean supports(Primitive primitive) {
                return primitive == Primitive.AWAIT;
            }
        }
        Shell attached = new Shell(new ShellContext(), new AwaitCapableEngine());
        try {
            ShellCompleter attachedCompleter = new ShellCompleter(attached);
            List<Candidate> candidates = new ArrayList<>();
            String typed = "/insert --force --";
            ParsedLine parsedLine = new DefaultParser().parse(typed, typed.length());
            attachedCompleter.complete(reader, parsedLine, candidates);

            assertThat(candidates).extracting(Candidate::value).containsExactly("--wait");
        } finally {
            attached.close();
        }
    }

    @Test
    @DisplayName("US-63 seventh scenario: option completion does not disturb argument completion")
    void completingAnArgumentIsUnaffected() {
        shell.execute("declare Person\n    name : String\n    age : int\nend");
        shell.execute("/insert Person(name = \"Ann\", age = 30)");

        assertThat(complete("/insert Pers").stream().map(Candidate::value)).contains("Person");
        assertThat(complete("/insert Person(na").stream().map(Candidate::value)).contains("Person(name = ");
        assertThat(complete("/drop ").stream().map(Candidate::value)).contains("type Person");
        assertThat(complete("/frobnicate some")).isEmpty();
    }

    @Test
    @DisplayName("US-63 sixth scenario: a local session declines Primitive.AWAIT, "
            + "so --wait/--after/--before are not offered")
    void awaitOptionsNotOfferedOnALocalSession() {
        assertThat(complete("/facts --").stream().map(Candidate::value))
                .doesNotContain("--wait", "--after", "--before");
    }

    @Test
    @DisplayName("US-63 sixth scenario: an attachment supporting AWAIT offers --wait/--after/--before, "
            + "and the check never reaches beyond Engine.supports")
    void awaitOptionsOfferedOnAnAttachmentThatSupportsThem() {
        class AwaitOnlyEngine implements Engine {
            @Override
            public boolean supports(Primitive primitive) {
                return primitive == Primitive.AWAIT;
            }

            @Override
            public java.util.List<dev.kierat.drlshell.spi.TypeDescriptor> types() {
                throw new UnsupportedOperationException("availability must not read this");
            }

            @Override
            public java.util.List<dev.kierat.drlshell.spi.FactSnapshot> facts(String typeName) {
                throw new UnsupportedOperationException("availability must not read this");
            }
        }

        Shell attached = new Shell(new ShellContext(), new AwaitOnlyEngine());
        try {
            ShellCompleter attachedCompleter = new ShellCompleter(attached);
            List<Candidate> candidates = new ArrayList<>();
            ParsedLine parsedLine = new DefaultParser().parse("/facts --", "/facts --".length());
            attachedCompleter.complete(reader, parsedLine, candidates);

            assertThat(candidates).extracting(Candidate::value).contains("--wait", "--after", "--before");
        } finally {
            attached.close();
        }
    }

    @Test
    @DisplayName("US-64: /connect --mode r<TAB> offers read-only and read-write")
    void connectModeOffersBothSpellings() {
        List<String> values = complete("/connect localhost:8000 --mode r").stream()
                .map(Candidate::value).toList();

        assertThat(values).containsExactlyInAnyOrder("read-only", "read-write");
    }

    @Test
    @DisplayName("US-64: /facts --after=<TAB> offers the five operation names, one spelling of set-global")
    void factsAfterOffersOperationNames() {
        List<String> values = complete("/facts --after=").stream().map(Candidate::value).toList();

        assertThat(values).containsExactlyInAnyOrder(
                "--after=fire", "--after=insert", "--after=update", "--after=delete", "--after=set-global");
    }

    @Test
    @DisplayName("US-64: --before= completes from the same five operation names")
    void factsBeforeOffersOperationNames() {
        List<String> values = complete("/facts --before=fi").stream().map(Candidate::value).toList();

        assertThat(values).containsExactly("--before=fire");
    }

    @Test
    @DisplayName("US-64: /connect --connector <TAB> offers every connector discovered at startup, no attach")
    void connectConnectorOffersDiscoveredConnectors() {
        class NamedConnector implements dev.kierat.drlshell.spi.Connector {
            private final String name;

            NamedConnector(String name) {
                this.name = name;
            }

            @Override
            public String name() {
                return name;
            }

            @Override
            public java.util.Set<dev.kierat.drlshell.spi.Connector.Mode> supportedModes() {
                throw new UnsupportedOperationException("completion must never attach");
            }

            @Override
            public dev.kierat.drlshell.spi.Connector.AttachResult attach(String address,
                    dev.kierat.drlshell.spi.Connector.Mode mode) {
                throw new UnsupportedOperationException("completion must never attach");
            }
        }
        ShellContext context = new ShellContext();
        context.registerConnector(new NamedConnector("jdi"));
        Shell shellWithConnector = new Shell(context);
        try {
            ShellCompleter completerWithConnector = new ShellCompleter(shellWithConnector);
            List<Candidate> found = new ArrayList<>();
            String typed = "/connect localhost:8000 --connector ";
            completerWithConnector.complete(reader, new DefaultParser().parse(typed, typed.length()), found);

            assertThat(found).extracting(Candidate::value).containsExactly("jdi");
        } finally {
            shellWithConnector.close();
        }
    }

    @Test
    @DisplayName("US-64: /facts --wait <TAB> offers 'forever', a duration is free text")
    void factsWaitOffersForever() {
        List<String> values = complete("/facts --wait ").stream().map(Candidate::value).toList();

        assertThat(values).containsExactly("forever");
    }

    @Test
    @DisplayName("US-64: the two values that already completed are unaffected by moving onto the table")
    void agendaGroupAndSessionValuesAreUnaffectedByTheMove() {
        shell.execute("declare Person\n    name : String\nend");
        shell.execute("rule \"r1\"\n    agenda-group \"grp\"\nwhen\nthen\nend");

        List<String> values = complete("/fire --agenda-group ").stream().map(Candidate::value).toList();

        assertThat(values).containsExactly("grp");
    }

    @Test
    @DisplayName("US-64: /session new --alias <TAB> offers nothing - the name is one the author is inventing")
    void aliasOffersNothing() {
        assertThat(complete("/session new --alias ")).isEmpty();
    }

    @Test
    @DisplayName("US-65: /set <TAB> offers every registered setting name")
    void setOffersEverySettingName() {
        List<String> values = complete("/set ").stream().map(Candidate::value).toList();

        assertThat(values).containsExactlyInAnyOrder(
                "table.max-width", "package", "fire.stack-trace", "ask", "wait");
    }

    @Test
    @DisplayName("US-65: /set fire.<TAB> completes to fire.stack-trace")
    void setPartialNameCompletes() {
        List<String> values = complete("/set fire.").stream().map(Candidate::value).toList();

        assertThat(values).containsExactly("fire.stack-trace");
    }

    @Test
    @DisplayName("US-65: /set ask <TAB> offers the four policy values")
    void setAskOffersPolicyValues() {
        List<String> values = complete("/set ask ").stream().map(Candidate::value).toList();

        assertThat(values).containsExactlyInAnyOrder("none", "local", "remote", "all");
    }

    @Test
    @DisplayName("US-65: /set fire.stack-trace <TAB> offers true and false")
    void setBooleanOffersTrueFalse() {
        List<String> values = complete("/set fire.stack-trace ").stream().map(Candidate::value).toList();

        assertThat(values).containsExactlyInAnyOrder("true", "false");
    }

    @Test
    @DisplayName("US-65: /set wait <TAB> offers forever")
    void setWaitOffersForever() {
        List<String> values = complete("/set wait ").stream().map(Candidate::value).toList();

        assertThat(values).containsExactly("forever");
    }

    @Test
    @DisplayName("US-65: a free-form setting offers no value")
    void setFreeFormOffersNothing() {
        assertThat(complete("/set table.max-width ")).isEmpty();
        assertThat(complete("/set package ")).isEmpty();
    }

    @Test
    @DisplayName("US-65: completion never changes a setting")
    void setCompletionNeverChangesASetting() {
        complete("/set ask remote");
        complete("/set wait forever");

        Outcome settings = shell.execute("/set").orElseThrow();
        assertThat(settings).isInstanceOfSatisfying(Outcome.SettingsListed.class, listed ->
                assertThat(listed.rows()).allSatisfy(row ->
                        assertThat(row.value()).isEqualTo(row.defaultValue())));
    }

    @Test
    @DisplayName("US-66: /help fi<TAB> completes to 'fire', exactly as /fi does")
    void helpCompletesBareCommandNames() {
        List<String> values = complete("/help fi").stream().map(Candidate::value).toList();

        assertThat(values).containsExactly("fire");
    }

    @Test
    @DisplayName("US-66: /edit <TAB> offers every recorded snippet id, each showing its definition")
    void editOffersSnippetIdsWithDefinitions() {
        Outcome.Defined declared = (Outcome.Defined) shell.execute(
                "declare Person\n    name : String\nend").orElseThrow();

        List<Candidate> candidates = complete("/edit ");

        assertThat(candidates).extracting(Candidate::value).contains(String.valueOf(declared.snippetId()));
        assertThat(candidates).anySatisfy(candidate ->
                assertThat(candidate.descr()).contains("declare Person"));
    }

    @Test
    @DisplayName("US-66: /list <TAB> offers the plural filter keywords, never /drop's singular labels")
    void listOffersPluralKindsOnly() {
        List<String> values = complete("/list ").stream().map(Candidate::value).toList();

        assertThat(values).contains("imports", "globals", "types", "rules", "queries", "functions");
        assertThat(values).doesNotContain("import", "global", "type", "rule", "query", "function");
    }

    @Test
    @DisplayName("US-66: /save out.drl <TAB> offers snippet ids, and the path position still completes paths")
    void saveOffersIdsPastThePathPosition() {
        Outcome.Defined declared = (Outcome.Defined) shell.execute(
                "declare Person\n    name : String\nend").orElseThrow();

        List<String> idValues = complete("/save out.drl ").stream().map(Candidate::value).toList();
        assertThat(idValues).contains(String.valueOf(declared.snippetId()));

        assertThatCode(() -> complete("/save ")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("US-66: /! <TAB> offers the recorded history indices, reading the same source as --rerun")
    void bangOffersHistoryIndices() {
        shell.execute("declare Person\n    name : String\nend");

        List<String> values = complete("/! ").stream().map(Candidate::value).toList();

        assertThat(values).contains("1");
    }

    @Test
    @DisplayName("US-66: /global au<TAB> offers a declared global, and not one whose declaring snippet was dropped")
    void globalOffersDeclaredNamesOnly() {
        shell.execute("global String audit");
        shell.execute("global String other");
        Outcome dropped = shell.execute("/drop global other").orElseThrow();
        assertThat(dropped).isInstanceOf(Outcome.Dropped.class);

        List<String> values = complete("/global au").stream().map(Candidate::value).toList();

        assertThat(values).contains("audit");
        assertThat(complete("/global ot")).isEmpty();
    }

    @Test
    @DisplayName("US-66: a position nothing can enumerate offers nothing")
    void freeTextPositionsOfferNothing() {
        assertThat(complete("/eval ")).isEmpty();
        assertThat(complete("/connect ")).isEmpty();
    }

    @Test
    @DisplayName("a leading --all flag is not part of the pattern either")
    void deleteAllOffersTypeNamesAfterTheFlag() {
        shell.execute("declare Person\n    name : String\n    age : int\nend");

        assertThat(complete("/delete --all Per").stream().map(Candidate::value).toList())
                .contains("Person");
        assertThat(complete("/delete --all Person(na")).extracting(Candidate::displ).contains("name = ");
    }

    @Test
    @DisplayName("/fire --agenda-group offers every distinct group some active rule declares")
    void fireAgendaGroupOffersDeclaredGroupNames() {
        shell.execute("declare Person\n    age : int\nend");
        shell.execute("rule \"validate\"\n    agenda-group \"validate\"\nwhen $p : Person(age >= 18)\nthen end");

        List<String> values = complete("/fire --agenda-group va").stream().map(Candidate::value).toList();

        assertThat(values).containsExactly("validate");
    }

    @Test
    @DisplayName("/fire with no --agenda-group flag offers nothing - a bare numeric bound has no completion source")
    void firePlainOffersNothing() {
        assertThat(complete("/fire ")).isEmpty();
    }

    // ---------------------------------------------------------------- US-37: inside a definition

    private void pendingRuleAfterWhen() {
        shell.execute("declare Order\n    total : int\n    note : String\nend");
        shell.execute("rule \"r\"");
        shell.execute("when");
        assertThat(shell.isPending()).isTrue();
    }

    @Test
    @DisplayName("US-37: the cursor inside a string literal completes nothing, though the text there names a field")
    void nothingInsideAStringLiteral() {
        pendingRuleAfterWhen();
        assertThat(complete("    $o : Order(note == \"to")).isEmpty();
    }

    @Test
    @DisplayName("US-37: the cursor in a trailing // comment completes nothing, though the text names a type")
    void nothingInsideATrailingComment() {
        pendingRuleAfterWhen();
        assertThat(complete("    $o : // Ord")).isEmpty();
    }

    @Test
    @DisplayName("US-37: the control - the same text outside a literal does complete")
    void theSameTextOutsideALiteralCompletes() {
        pendingRuleAfterWhen();
        assertThat(complete("    $o : Order(to")).extracting(Candidate::displ).contains("total");
        assertThat(complete("    Ord")).extracting(Candidate::displ).contains("Order");
    }

    @Test
    @DisplayName("US-37: a keyword inside a rule's quoted name is not structure - 'when' in the name does not open the conditions")
    void aKeywordInTheRuleNameIsNotStructure() {
        shell.execute("rule \"fires when late\"");
        assertThat(complete("")).extracting(Candidate::displ).contains("salience").doesNotContain("not");
    }
}
