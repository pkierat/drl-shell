package dev.kierat.drlshell.definitions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The definitions layer's repository (solution-design.adoc D-1, "shell" architecture
 * overview). Pure domain code: no engine, no I/O - every test here runs in well under a
 * millisecond, which is the point of keeping this layer free of {@code kie-*}.
 *
 * <p>What this store deliberately does <em>not</em> cover: whether a submitted declaration
 * compiles. That decision belongs to {@code RuleBase} (task T5) and {@code Shell} (task T8),
 * which call {@link SnippetStore#installDeclaration} only once the engine has already
 * accepted the snippet. A rejected snippet therefore never reaches this class at all - P-6's
 * "leaves the session unchanged" is satisfied by never calling in, not by this store having
 * a rollback path of its own. Every method here either succeeds outright or throws before
 * touching any state; there is no partial-failure code path to test.
 */
class SnippetStoreTest {

    @ParameterizedTest
    @EnumSource(value = SnippetKind.class, names = {"DECLARE", "RULE", "FUNCTION", "QUERY", "GLOBAL"})
    @DisplayName("redefining a name marks the previous snippet overwritten, leaving exactly "
            + "one active snippet for that name, for every installable kind (US-08 task T2, "
            + "US-14, US-09, US-10, US-11)")
    void redefiningMarksThePreviousSnippetOverwritten(SnippetKind kind) {
        SnippetStore store = new SnippetStore();

        SnippetStore.InstallResult first = install(store, kind, "adult", "v1", "shell/snippet-1.drl");
        assertThat(first.previous()).as("nothing existed before the first installation").isNull();

        SnippetStore.InstallResult second = install(store, kind, "adult", "v2", "shell/snippet-2.drl");

        assertThat(second.previous())
                .as("the redefinition names what it replaced")
                .isEqualTo(first.installed());
        assertThat(store.byId(first.installed().id()))
                .as("the old snippet is retained, not deleted, so /list --all can show it")
                .contains(first.installed().withStatus(SnippetStatus.OVERWRITTEN));
        assertThat(store.activeByName(kind, "adult"))
                .as("exactly one ACTIVE snippet remains for the name")
                .contains(second.installed());
        assertThat(second.installed().status()).isEqualTo(SnippetStatus.ACTIVE);
        assertThat(second.installed().kind()).isEqualTo(kind);
    }

    private static SnippetStore.InstallResult install(SnippetStore store, SnippetKind kind,
            String definedName, String verbatimSource, String resourcePath) {
        return switch (kind) {
            case DECLARE -> store.installDeclaration(definedName, verbatimSource, resourcePath);
            case RULE -> store.installRule(definedName, verbatimSource, resourcePath);
            case FUNCTION -> store.installFunction(definedName, verbatimSource, resourcePath);
            case QUERY -> store.installQuery(definedName, verbatimSource, resourcePath);
            case GLOBAL -> store.installGlobal(definedName, "java.util.List", verbatimSource, resourcePath);
            default -> throw new IllegalArgumentException("no install method for " + kind + " yet");
        };
    }

    @Test
    @DisplayName("a chain of redefinitions overwrites only the currently active snippet at "
            + "each step, never re-touching earlier ones")
    void chainedRedefinitionsOverwriteOnlyTheCurrentlyActiveSnippet() {
        SnippetStore store = new SnippetStore();

        var s1 = store.installDeclaration("Person", "v1", "shell/snippet-1.drl").installed();
        var s2 = store.installDeclaration("Person", "v2", "shell/snippet-2.drl").installed();
        var s3 = store.installDeclaration("Person", "v3", "shell/snippet-3.drl").installed();

        assertThat(store.byId(s1.id())).contains(s1.withStatus(SnippetStatus.OVERWRITTEN));
        assertThat(store.byId(s2.id())).contains(s2.withStatus(SnippetStatus.OVERWRITTEN));
        assertThat(store.byId(s3.id())).contains(s3);
        assertThat(store.activeByName(SnippetKind.DECLARE, "Person")).contains(s3);
    }

    @Nested
    @DisplayName("snippet ids")
    class Ids {

        @Test
        @DisplayName("are monotonic and never reused, including across different names")
        void idsAreMonotonicAndNeverReused() {
            SnippetStore store = new SnippetStore();

            var person = store.installDeclaration("Person", "v1", "shell/snippet-1.drl").installed();
            var order = store.installDeclaration("Order", "v1", "shell/snippet-2.drl").installed();
            var personAgain =
                    store.installDeclaration("Person", "v2", "shell/snippet-3.drl").installed();

            assertThat(person.id().value()).isEqualTo(1);
            assertThat(order.id().value()).isEqualTo(2);
            assertThat(personAgain.id().value())
                    .as("the id superseded by this redefinition is never handed out again")
                    .isEqualTo(3);
        }

        @Test
        @DisplayName("start at 1; a non-positive id is rejected at construction")
        void idsStartAtOneAndRejectNonPositiveValues() {
            assertThatThrownBy(() -> new SnippetId(0)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new SnippetId(-1)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("previewNextId names the id the next install will actually get, without "
                + "reserving it (task T8: a caller needs the id before it knows a build "
                + "will succeed)")
        void previewNextIdMatchesTheNextInstall() {
            SnippetStore store = new SnippetStore();

            assertThat(store.previewNextId()).isEqualTo(new SnippetId(1));
            var first = store.installDeclaration("Person", "v1", "shell/snippet-1.drl").installed();
            assertThat(first.id()).isEqualTo(new SnippetId(1));

            assertThat(store.previewNextId())
                    .as("a preview never consulted again leaves no trace")
                    .isEqualTo(new SnippetId(2));
            assertThat(store.previewNextId())
                    .as("previewing twice without installing does not advance the sequence")
                    .isEqualTo(new SnippetId(2));
        }
    }

    @Test
    @DisplayName("US-03 task T1: reset() clears every snippet and restarts ids at 1, unlike "
            + "drop() which leaves an id addressable forever")
    void resetClearsEverySnippetAndRestartsIdsAtOne() {
        SnippetStore store = new SnippetStore();
        store.installDeclaration("Person", "v1", "shell/snippet-1.drl");
        store.installRule("adult", "v1", "shell/snippet-2.drl");

        store.reset();

        assertThat(store.all()).isEmpty();
        assertThat(store.activeByName(SnippetKind.DECLARE, "Person")).isEmpty();
        assertThat(store.previewNextId()).isEqualTo(new SnippetId(1));

        var installed = store.installDeclaration("Order", "v1", "shell/snippet-1.drl").installed();
        assertThat(installed.id()).isEqualTo(new SnippetId(1));
    }

    @Test
    @DisplayName("reset() on an empty store is a no-op, and idempotent")
    void resetOnAnEmptyStoreIsANoOp() {
        SnippetStore store = new SnippetStore();

        store.reset();
        store.reset();

        assertThat(store.all()).isEmpty();
        var installed = store.installDeclaration("Person", "v1", "shell/snippet-1.drl").installed();
        assertThat(installed.id()).isEqualTo(new SnippetId(1));
    }

    @Test
    @DisplayName("verbatim source is preserved byte for byte, unusual whitespace included "
            + "(US-26 /list, US-29 /save depend on this)")
    void verbatimSourceIsPreservedByteForByte() {
        SnippetStore store = new SnippetStore();
        String source = "declare  Person\n\tname : String   \n    age  :   int\nend\n\n";

        SnippetStore.InstallResult result =
                store.installDeclaration("Person", source, "shell/snippet-1.drl");

        assertThat(result.installed().verbatimSource())
                .as("not reformatted, not trimmed, not normalised")
                .isEqualTo(source);
        assertThat(store.byId(result.installed().id()))
                .get()
                .extracting(Snippet::verbatimSource)
                .isEqualTo(source);
    }

    @Test
    @DisplayName("looking up a name or id that was never installed finds nothing, and leaves "
            + "no trace of the attempt")
    void unknownLookupsReturnEmpty() {
        SnippetStore store = new SnippetStore();
        store.installDeclaration("Person", "v1", "shell/snippet-1.drl");

        assertThat(store.activeByName(SnippetKind.DECLARE, "Order")).isEmpty();
        assertThat(store.byId(new SnippetId(999))).isEmpty();
        assertThat(store.activeByKind(SnippetKind.DECLARE)).hasSize(1);
    }

    @Test
    @DisplayName("lookup by kind returns only currently active snippets of that kind, in id order")
    void lookupByKindReturnsOnlyActiveSnippetsOfThatKind() {
        SnippetStore store = new SnippetStore();
        var person = store.installDeclaration("Person", "v1", "shell/snippet-1.drl").installed();
        var order = store.installDeclaration("Order", "v1", "shell/snippet-2.drl").installed();
        store.installDeclaration("Person", "v2", "shell/snippet-3.drl"); // overwrites `person`

        assertThat(store.activeByKind(SnippetKind.DECLARE))
                .as("the overwritten Person snippet is excluded; the redefinition and Order remain")
                .extracting(Snippet::id)
                .containsExactly(order.id(), new SnippetId(3));
        assertThat(store.activeByKind(SnippetKind.DECLARE))
                .as("a returned list is a snapshot, not a live view callers could corrupt")
                .isUnmodifiable();
        assertThat(person.status()).isEqualTo(SnippetStatus.ACTIVE); // the value returned, unaffected
    }

    @Test
    @DisplayName("T2 (US-26): all() enumerates every snippet ever installed, in id order, "
            + "regardless of status")
    void allEnumeratesEverySnippetInIdOrderRegardlessOfStatus() {
        SnippetStore store = new SnippetStore();
        store.installDeclaration("Person", "v1", "shell/snippet-1.drl"); // becomes OVERWRITTEN
        store.installRule("adult", "v1", "shell/snippet-2.drl");
        store.installDeclaration("Person", "v2", "shell/snippet-3.drl"); // supersedes snippet 1

        assertThat(store.all()).extracting(Snippet::id)
                .containsExactly(new SnippetId(1), new SnippetId(2), new SnippetId(3));
        assertThat(store.all()).extracting(Snippet::status)
                .containsExactly(SnippetStatus.OVERWRITTEN, SnippetStatus.ACTIVE, SnippetStatus.ACTIVE);
    }

    @Test
    @DisplayName("T2 (US-26): all() on an empty store returns an empty list, never null")
    void allOnAnEmptyStoreIsEmpty() {
        assertThat(new SnippetStore().all()).isEmpty();
    }

    @Nested
    @DisplayName("dropping a snippet")
    class Dropping {

        @Test
        @DisplayName("removes it from active lookups but keeps it retrievable by id (US-27)")
        void dropRemovesFromActiveLookupsButKeepsItRetrievableById() {
            SnippetStore store = new SnippetStore();
            var person = store.installDeclaration("Person", "v1", "shell/snippet-1.drl").installed();

            Snippet dropped = store.drop(person.id());

            assertThat(dropped.status()).isEqualTo(SnippetStatus.DROPPED);
            assertThat(store.activeByName(SnippetKind.DECLARE, "Person")).isEmpty();
            assertThat(store.activeByKind(SnippetKind.DECLARE)).isEmpty();
            assertThat(store.byId(person.id())).contains(dropped);
        }

        @Test
        @DisplayName("an unknown id cannot be dropped")
        void droppingAnUnknownIdThrows() {
            SnippetStore store = new SnippetStore();

            assertThatThrownBy(() -> store.drop(new SnippetId(1)))
                    .isInstanceOf(java.util.NoSuchElementException.class);
        }
    }

    @Nested
    @DisplayName("installImport (US-06)")
    class ImportInstallation {

        @Test
        @DisplayName("installs an import keyed on the simple name it introduces into scope")
        void installsAnImportKeyedOnItsSimpleName() {
            SnippetStore store = new SnippetStore();

            SnippetStore.InstallResult result = store.installImport(
                    "Order", "com.acme.pricing.Order", false, "import com.acme.pricing.Order", "p1");

            assertThat(result.previous()).isNull();
            assertThat(result.installed()).isInstanceOfSatisfying(Snippet.Import.class, imported -> {
                assertThat(imported.definedName()).isEqualTo("Order");
                assertThat(imported.fullyQualifiedName()).isEqualTo("com.acme.pricing.Order");
                assertThat(imported.staticImport()).isFalse();
                assertThat(imported.kind()).isEqualTo(SnippetKind.IMPORT);
                assertThat(imported.status()).isEqualTo(SnippetStatus.ACTIVE);
            });
        }

        @Test
        @DisplayName("two static imports of the same member name coexist - supersession keys on "
                + "the full name, so Math.max does not evict Integer.max")
        void twoStaticImportsOfTheSameMemberNameCoexist() {
            SnippetStore store = new SnippetStore();
            SnippetId first = store.installImport(
                    "max", "java.lang.Math.max", true, "import static java.lang.Math.max", "p1")
                    .installed().id();

            SnippetStore.InstallResult second = store.installImport(
                    "max", "java.lang.Integer.max", true, "import static java.lang.Integer.max", "p2");

            assertThat(second.previous()).isNull();
            assertThat(store.byId(first)).get()
                    .extracting(Snippet::status).isEqualTo(SnippetStatus.ACTIVE);
            assertThat(store.activeByKind(SnippetKind.IMPORT)).hasSize(2);
        }

        @Test
        @DisplayName("a second import of the same fully-qualified name supersedes the first")
        void aSecondImportOfTheSameNameSupersedes() {
            SnippetStore store = new SnippetStore();
            SnippetId first = store.installImport(
                    "Order", "com.acme.pricing.Order", false, "import com.acme.pricing.Order", "p1")
                    .installed().id();

            SnippetStore.InstallResult second = store.installImport(
                    "Order", "com.acme.pricing.Order", false, "import com.acme.pricing.Order", "p2");

            assertThat(second.previous()).isNotNull().extracting(Snippet::id).isEqualTo(first);
            assertThat(store.byId(first)).get()
                    .extracting(Snippet::status).isEqualTo(SnippetStatus.OVERWRITTEN);
        }

        @Test
        @DisplayName("an import never supersedes a same-named declaration - they are different "
                + "things that happen to share a name, and the engine judges the real conflict")
        void anImportNeverSupersedesASameNamedDeclaration() {
            SnippetStore store = new SnippetStore();
            SnippetId declared = store.installDeclaration("Order", "declare Order end", "p1")
                    .installed().id();

            SnippetStore.InstallResult imported = store.installImport(
                    "Order", "com.acme.pricing.Order", false, "import com.acme.pricing.Order", "p2");

            assertThat(imported.previous()).isNull();
            assertThat(store.byId(declared)).get()
                    .extracting(Snippet::status).isEqualTo(SnippetStatus.ACTIVE);
        }

        @Test
        @DisplayName("everByKind reports a dropped import too - C-20's pre-check is a question "
                + "about history, since a dropped import still holds its binding")
        void everByKindIncludesDroppedImports() {
            SnippetStore store = new SnippetStore();
            SnippetId id = store.installImport(
                    "Order", "com.acme.pricing.Order", false, "import com.acme.pricing.Order", "p1")
                    .installed().id();
            store.drop(id);

            assertThat(store.activeByKind(SnippetKind.IMPORT)).isEmpty();
            assertThat(store.everByKind(SnippetKind.IMPORT)).extracting(Snippet::id).containsExactly(id);
        }
    }
}
