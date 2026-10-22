# Working in this repository

## Required reading

Two documents govern this project. Read both before making a change; they are the
authority, not this file.

| Document | Authority |
| --- | --- |
| [`docs/constitution.adoc`](docs/constitution.adoc) | **How** work is done. 17 binding principles, a compliance checklist, and the amendment procedure. |
| [`docs/stories/index.adoc`](docs/stories/index.adoc) | **What** the shell does. Stories `US-01`–`US-71` with Gherkin acceptance criteria, plus open technical questions in Appendix C. |
| [`docs/solution-design.adoc`](docs/solution-design.adoc) | **How** it is built. Components, decisions `D-1`–`D-35`, and — most importantly — the constraints `C-1`–`C-28` that the Drools engine imposes and that were established by running it. |

The constitution binds human and AI authors equally. Reporting a change as done asserts
that its compliance checklist (Part II) is satisfied.

## The four that are violated most easily

The full set is in the constitution. These are the ones that fail silently:

- **P-1 — no behaviour without a story.** Amend `docs/stories/index.adoc` first, then
  implement. Refactoring and build work need no story; behaviour does.
- **P-2 — the failing test comes first,** and must be *seen* to fail for the intended
  reason. A test never observed failing is untrusted.
- **P-3 — verification is empirical.** Run `mvn clean verify`. Resolve versions,
  coordinates and resource names from the artifact or registry, never from memory. Test
  what ships in the jar, against the jar.
- **P-6 — failure never corrupts session state.** A rejected snippet or failed command
  leaves the rule base and working memory exactly as they were, and a test proves it.

## Where the record lives

`docs/stories/` holds one file per story, grouped by **release and then epic** —
`docs/stories/v1.1.0/epic-b-defining-the-rule-base/us-51-….adoc`. A story lives under the release
*working on it*, not the one that first accepted it, so a story an amendment touches moves into
the new release's tree when that work starts; the index's Release column is what records every
release that has touched it. The index and the appendices are not versioned. Each file carries
the story, its acceptance criteria, and the implementation notes for the behavior it describes —
what was measured, what was tried and rejected, which defects it has already produced, and any
question still open. `docs/stories/index.adoc` is the index.

That is the first place to look before changing behavior, and the place to write down whatever
the change teaches. The sections below are the exceptions: knowledge that belongs to no single
story, and that has bitten more than once.

Two documents besides the stories are authoritative. `docs/constitution.adoc` governs how work
is done. `docs/solution-design.adoc` governs how the shell is built — its components, its
decisions `D-1`–`D-35`, the engine constraints `C-1`–`C-28` established by experiment, and a
summary of the recurring defect shapes seven whole-tree code reviews have found.

Milestones M1–M14 shipped as `1.0.0`; M15 shipped as **`1.1.0`**, and closed everything `1.0.0`
left open. Its four stories live under `docs/stories/v1.1.0/`:

- **`US-50`** — a classpath entry deleted from disk mid-session is dropped on `/reset`, named on
  the reset's own outcome, and the reset still completes.
- **`US-51`** — an editor exiting non-zero abandons the edit (`EditResult.Abandoned`,
  `Outcome.EditAbandoned`): nothing is submitted, the pending buffer survives, and the status is
  reported.
- **`US-52`** — `/classpath remove` is a **generation replacement, not a subtraction**. The
  session classloader stays append-only *within* a generation (`C-18`), so the command probes a
  narrower classpath, then rebuilds the rule base on it with every resource replayed under its own
  path — which is what keeps every snippet id addressing what it addressed. Live facts cannot
  cross that boundary (`C-14`, `C-3`), so they are named, confirmed or `--force`d, and retracted.
- **`US-53`** — a compile diagnostic carries a caret wherever the engine's message quotes an
  identifier occurring exactly once in a **masked** view of the author's own line
  (`DiagnosticMapper.locateColumn`, reached from all three mapping entry points). Everywhere else
  it falls back to `1.0.0`'s line-only diagnostic, which is the design and not a gap: the
  measurement behind it (`CompileMessageShapeContractTest`) records that only the
  unresolved-*type* message quotes an identifier at all, so an unresolved *field* gets no caret
  from us — a partial satisfaction of that story's first scenario, recorded in its own notes.

Open questions 8 and
11 are closed, and `D-11` carries a correction in place. Each `1.1.0` story had a task plan under
`docs/tasks/M15/`, which also recorded the milestone's own decisions and was deleted once every
story's lasting content was folded into its own implementation notes. Candidate work beyond
this release is in `docs/next-release-proposal.adoc`, which is a proposal and binds nothing.

Its **Epic G** — attaching the shell to a rule engine in another process — has since been
**accepted for 1.2.0**: `US-42`, `US-43` and `US-55` live under `docs/stories/v1.4.0/`, which amends them, and
`US-44` is deliberately unwritten because `Q-15` gates it. The nineteen design questions behind that
acceptance, their answers, and the JDI measurements that produced them are in
`docs/epic-g-engines-the-shell-does-not-own.adoc` — working material, not authority. Two things
there are worth knowing before touching that epic: an attached session **does** block the service
(briefly and measurably — the shell holds its thread 0.7–3.4 ms per command), and the shell parks
that thread at the *exit* of Drools' own `StatefulKnowledgeSessionImpl.endOperation`, where
`opCounter` reads zero, which is engine-internal and needs a characterization test the way `C-15`
does.

`Q-19` closed on 2026-09-07, and its answer is the largest thing outstanding in that epic:
**a shell holds many live sessions, local and attached** — one of them the *current target*,
switched with `/session`, addressed for a single command with `--session <id|alias>`, named in the
prompt whenever more than one is live, and optionally aliased. Two consequences bite anything
written before it: **`$N` fact ids and snippet ids are per session** (that answer's own `D-8`
went on to say they *qualify* — `api:$3` — once a second session exists; that half was designed
and dropped on 2026-09-08, see `D-26`), and **capability is per session**, which is what
grew `US-43`. Most of it needs no connector at all — `US-55` is implementable against two *local*
sessions, which is why it is the cheapest way to prove the addressing scheme before any JDI code
exists. The nine design decisions that answer obliged, and the options rejected for each, are in
`docs/epic-g-q19-many-live-sessions.adoc` — working material, not authority.

**The word "session" is the shell's, not the engine's** (`Q-19`'s `D-10`, decided 2026-09-07).
A *session* is one rule base with its snippets, its classpath, its `$N` id space and its buffer —
what `/session` lists and `--session` addresses, local or attached. The engine's thing — one
`KieSession`'s facts and agenda — is the **working memory**, which is Drools' own term and already
this project's, from `/reset --facts` onwards. In code, `KieSession` keeps its name because it is
somebody else's; `SessionClassLoader`, `SessionHistory` and `resetSession` are the shell's and stay;
`sessionGeneration`, `SessionRefreshed` and `remapAfterSessionReplacement` are the engine's and get
renamed (`M17`'s `T-0`). *Do not use the bare word "session" for a `KieSession` in anything new* —
21 of the 22 shipped strings carrying the word already mean the shell's, and the one that did not
is what made this a decision.

**M16** turned that acceptance into the module layout Epic G obliges: an `Engine` SPI
(`dev.kierat.drlshell.spi`, per `docs/tasks/M16/spi-extraction.adoc`) extracted
first, inside the single module that existed through `1.1.0`, then split into the five-module
reactor (seven since `drlshell-jdi`, M20, and `drlshell-maven-plugin`, M27 — both below)
`docs/solution-design.adoc` now records as `D-25` — `drlshell-spi`, `drlshell-engine`,
`drlshell-cli`, `drlshell-dist`, under a reactor parent. `D-25` is the authority for the
layout and, importantly, for the one place it departs from what the epic document originally
proposed: `drlshell-cli` does depend on `drlshell-engine` at compile time, because
`TypesCommand`, `RulesCommand`, `ClasspathCommand`, `DropCommand`, `QueryCommand`, `EvalCommand`,
`PatternAddress` and `Shell`'s own ownership of `RuleBase` all act on real submitted content that
M16 never moved behind the SPI — doing so would have meant moving `Shell`'s entire
snippet-submission pipeline too, which the plan named out of scope in its own words ("Not a
rewrite of the engine"). `docs/tasks/M16/` was deleted once its lasting content was folded
into `D-25` and into `ImportGuardTest`'s own module-scoped successor in `drlshell-cli`.

**M19** turned `US-56` into shipped code, against the nine-task plan in `docs/tasks/M19/us-56.adoc`
— `solution-design.adoc`'s own `D-28` is the authority for what shipped, and `docs/tasks/M19/` was deleted once its lasting content was folded there. `/delete`, `/update` and `/drop` all ask
before they change a session under the standing `ask` policy (`none`/`local`/`remote`/`all`,
defaulting `remote` — the value under which no shell before `1.2.0` could have begun asking, since
none could attach to anything) — reachable as `--ask[=<value>]` at startup or `/set ask <value>`
mid-session — or skip the question outright on `--force`, the identical per-command flag `D-21`
already defined. One collaborator, `ConfirmationGate.shouldAsk` (in the `command` package beside
`CommandAvailability`), is the only place that decides; no command reads the policy itself.
`/drop`'s own reason to ask (a `DECLARE`'s live facts) composes with the policy rather than being
replaced by it — one question, not two, since `--ask=none`/`--force` both skip everything a
command would otherwise have asked, and every other policy value still asks when either says to.
`Outcome.ConfirmationRequired` now implements `Outcome.SessionAttributable`, reusing `US-43`'s own
attribution seam in `SessionRouter` unchanged, so a confirmation names which session is asking
once more than one is live, without `Shell` learning its own identity (`D-1`). **`/drop` can never
be asked about on an attached session at all** — it declares `needsLocalContent()` (`D-27`), so
`CommandAvailability`'s gate refuses it above dispatch before any confirmation could be reached —
which is why the acceptance suite (`confirm-a-mutation.feature`) proves every "attached session
asks" scenario through `/delete`/`/update` instead, a deliberate, named deviation from the story's
own generic wording, not a gap.

**M26** turned `US-67`, `US-68` and `US-70` into shipped code, against the nine-task plan in
`docs/tasks/M26/what-a-listing-reads.adoc` — `docs/solution-design.adoc`'s own `D-33` is the
authority for what shipped, and `docs/tasks/M26/` was deleted once its lasting content was folded there and into each story's implementation notes. A listing on an attached session now
costs what it returns: narrowed to a type, it reads only that type's stores and is bounded by that
type's own count; `/facts --limit <n>` bounds the read itself and says how many it left out, in no
particular order; `/facts --max-facts <n>` raises the 2000-fact budget for one command, and there
is no setting for it. A fact addressed by `$N` — read, updated or deleted — pays no listing
budget at all, two `US-42` repairs made on the way. **The SPI gained vocabulary the plan said it
would not** (`Engine.facts(typeName, limit)`, `LimitedFacts`, `ReadBudget`), a deviation `D-33`
names. The three stories' acceptance suites run in `drlshell-jdi`, against the real transport —
see the JDI section below for what that costs to get right.

**M25** turned Epic F's own gap into `US-63`–`US-66`, against the nine-task plan in
`docs/tasks/M25/completing-options.adoc` — `docs/solution-design.adoc`'s own `D-32` is the
authority for what shipped, and `docs/tasks/M25/` was deleted once its lasting content was folded there and into the "Before touching the interactive layer" section above. `US-33` shipped
Tab completion for every name this shell knows in `1.0.0`; it never reached an *option*, and three
releases of new flags (`--force`, `--wait`, `--after=`, `--mode`, `--ask`) had arrived with none of
them reachable by typing until now. All nine tasks are done: the option source and its
registry-enumerating guard (`CommandOptions`, `d-source`/`d-guard`), the command-agnostic option
branch (`d-before`), the session address moved into `SessionAwareCompleter` alone (`US-63`'s fifth
scenario), availability filtering against the addressed session's own capability set
(`d-available`), the one value-source table replacing what had been two hand-wired call sites
(`d-value`), `/set` name and value completion branching on `Settings.ValueType` (`d-type`), the six
argument positions nothing reached before (`d-vocab`), and four acceptance suites, one per story,
shipped in this milestone rather than found missing by a later review. **`US-33` is deliberately
not amended** — its six scenarios pass unchanged, and its own seventh scenario in this milestone
(`US-63`'s "completing an argument is unaffected") is what proves it, run and seen passing before
any of this shipped. **Found while wiring `T-8`'s own acceptance suite, not before:** `/types --`
against `SessionAwareCompleter` legitimately offers `--session` even though `/types` declares no
option of its own, since `--session` belongs to the router, not to any command — a plain-emptiness
assertion had to be corrected to check the command-declared options specifically, which is now
`complete-command-options.feature`'s own third scenario.

**M24** turned `Q-22`'s answer into shipped code, against the ten-task plan in
`docs/tasks/M24/waiting-and-watching.adoc` — `docs/solution-design.adoc`'s own `D-31` is the
authority for what shipped, and `docs/tasks/M24/` was deleted once its lasting content was folded there. Unlike `M20`–`M23`, **this is behaviour** — a command waits where it used to give
up, Ctrl-C reaches an attached session, and `/watch` exists — so three stories carried it,
`US-60`–`US-62`, each written before any of the code (`P-1`). `--wait <duration|forever>`/
`/set wait` resolve into a `Duration` applied around a command's own engine calls through the
SPI's new `WaitDeadline` (an ambient `ThreadLocal`, never an `Engine` parameter); Ctrl-C reaches an
attached session for the first time through a new `Engine.cancel()` primitive, wired from
`Shell.haltFiring()`. **The interactive/script asymmetry is one predicate read twice**, not a
second script-mode flag: `ShellContext.confirmationsDisabled()` chooses the implicit default
(`forever` interactively, "no override" in a script) and separately gates the refusal of an
*explicit* `--wait forever`/`/set wait forever` — what is refused is unboundedness, not duration,
so `--wait 24h` in a script is accepted. The waiting line itself is shown by `WaitAnnouncer`,
`EditorInvoker`'s own free-of-`Terminal` shape reused rather than reinvented, wired in once by
`DrlShell.runInteractive` — printing it from inside `command` would break `D-7`.
**`--after=<op>`/`--before=<op>` ship on `/facts`, both phases**: `T-8`'s own invocation-safety
spike (fifty rounds of construct-insert-fire from a breakpoint at `startOperation`'s own exit,
`opCounter >= 1`, zero lost or torn state) unblocked `--before`, which had shipped parsed-and-
refused since `T-6` — the grammar never changed shape, only the refusal lifted. `/watch ... /end`
(`US-62`) is a fourth pending-buffer state on `Shell`, `SnippetBuffer`'s own mirror image (accepts
only `/command` lines, refuses DRL) — never promoted to `ShellContext`, the session-layer hazard
this file already names below. A block shares one hold and so **one operation and one phase**,
never the plan's own illustrative mixed-phase transcript — a deliberate, named scope decision, not
a gap, since spanning before an occurrence through its own after would mean two holds bridged
across one instance. One confirmation per block, composed from whichever actions mutate (never
asked at all if none do); each action then replays through `Shell.execute` with `--force`
prepended when it mutates, so its own independent confirmation never asks twice. A local session
declines `Primitive.AWAIT` alone among every primitive `LocalEngine` otherwise answers `true` for
(`d-local`) — found, like a `GuardedEngine` delegation gap `cancel()`/`await`/`resume` each hit in
turn, by a command-layer test seen red first: a new `default` method on `Engine` arrives at every
existing implementation unmodified, including the wrapper this shell puts every connector behind,
and nothing about adding it to the interface makes that wrapper forward it.

**M23** is `Q-22`'s own transport-only opening move — *waiting for a service that is not doing
anything yet* — against the plan in `docs/tasks/M23/waiting-for-a-service.adoc`; `D-30`'s own
amendment of 2026-09-15 is the authority for what shipped, and `docs/tasks/M23/` was deleted once its lasting content was folded into `D-31`. The question came from use: **throwing an
error after two seconds makes little sense given that JDI is for debugging**, and the case neither
`M20` nor `M21` covered is a service that is neither working nor stopped, but *between* pieces of
work, about to be poked through a REST call or a UI. Only the transport corrections shipped here
(`T-2`–`T-5`, all inside `drlshell-jdi` plus one `catch` in `Shell.execute` for an exception no
command could yet throw, so a shell built from it behaved byte for byte as `M21`'s and needed no
story): a park that can no longer leave the target suspended, `EngineCancelledException`, and a
250 ms park bound for the reads that fall through to a frozen read. **The three things the
question actually asked for — an indefinite interactive wait, `--wait <duration|forever>`, and
before/after actions on an operation — shipped in `M24`, above.** The `InternalOperationType` a
hook filters on is a *nested* enum (`org.drools.core.common.ReteEvaluator$InternalOperationType`)
with exactly five constants — `FIRE`, `INSERT`, `UPDATE`, `DELETE`, `SET_GLOBAL`, and **no
`QUERY`**.

**M21** turned `Q-20`'s answer into shipped code, against the nine-task plan in
`docs/tasks/M21/idle-reads.adoc` — `solution-design.adoc`'s own `D-30` is the authority for what
shipped, and `docs/tasks/M21/` was deleted once its lasting content was folded there and
into `docs/epic-g-engines-the-shell-does-not-own.adoc`'s own `Q-20` entry. All nine tasks are
done, entirely inside `drlshell-jdi` — no line of `drlshell-cli` changes, and
`drlshell-dist` gains no new dependency, so a shell built from this milestone behaves byte for
byte as `M20`'s did, which is why (the identical argument `M20` itself made) it needed no story of
its own; the one accepted acceptance criterion this milestone touches is amended in `US-42`
instead. **A frozen read is now the JDI transport's main path for an idle service, not a fallback
of last resort:** `JdiAttachment.frozen` (`vm.suspend()`, the work, `vm.resume()` in a `finally`
that runs even on a throw) and `JdiAttachment.frozenAtQuiescence` (the same, gated on `opCounter
== 0` read structurally, retried with a bounded backoff) sit beside `park`, never replacing it —
`JdiEngine.facts`/`fact` try the ordinary park first and only freeze on `EngineIdleException`
(`d-order`), because a working service answers through the shallower `kie-api` coupling and only
a target that could never offer a park needs the deeper one. **No write, and no
`pendingActivations`, ever takes the frozen path** (`d-nowrites`) — not a scope decision, `Q-1`'s
own measurement re-confirmed on this JDK: `invokeMethod` against a fully suspended target still
throws, so there is no "suspend it and ask" mode. `JdiEngine`'s own write dispatch is exhaustive
by construction, not by discipline: a switch over every `Primitive` with no `default` branch, so
a ninth write primitive added without a matching case fails the *build*, by name, rather than
silently reaching the frozen path. `attach` itself stops parking (`d-preflight`): `threadSafe` is
read structurally off `session.ruleSessionConfig.threadSafe` instead of invoked, so an
already-idle service is attachable, with a narrower capability set, rather than refused outright
with "the service never quiesced during preflight" — closing the one gap `M20` had left an idle
service worse off than merely reduced. `types`/`rules`/`queries` are now read exactly
once, at `JdiEngine` construction, and served from a cache for the attachment's whole life
(`d-metadata`) — delivering `D-29`'s own deferred `d-park` ideal, since a rule base changes only
when someone updates it and this transport never offers a way to; a target already idle at
construction leaves the cache empty rather than failing the attachment over it. **`globals` was
cached alongside them and is not any more** (corrected by `US-59`): that argument is false for a
global's *value*, since `setGlobal` ships — so it parks and reads live, falling back to the
snapshot on `EngineIdleException` (`d-order`'s own shape). `WritesIT` had been red since `M21`
for precisely this.
`pendingActivations` is deliberately not covered, since it is genuinely dynamic and every step of
walking it invokes. Nine more names join `DroolsInternals` — `entryPointsManager`,
`defaultEntryPoint`, `objectStore`, `concreteStores`, `identityMap`, `facts`, `size`,
`ruleSessionConfig` and `threadSafe` — the ninth (`ruleSessionConfig`) found while building on the
plan's own count of eight, not assumed from it; `IdentityHashMap.table` and
`CopyOnWriteArrayList.array` are JDK names and stay local to the reader rather than joining this
list, the same treatment `Park`'s own `AtomicInteger.value` hop already got, and every one of the
nine is pinned by `DroolsInternalsCharacterizationIT` the identical way the M20 names already
were. **What a frozen read renders** (corrected 2026-09-14 — see the JDI section below, and
`D-30`): `ValueRendering.renderStructural` renders `null`/`String`/primitive fields identically to
the parked path and an object value as its own fields, bounded. It used to *refuse* an object
field, on a premise that turned out to be false and with a consequence worse than the wording
implied — `M21` shipped that limit unmeasured, because every fixture and scenario it proves reads
a type with only `String`/primitive fields, and a real service found it. The numbers `Q-20` recorded from scratch probes are now reproducible by running one test
(`T-8`): a frozen read of 1/20/200/2000 facts against a generous bound, and twenty frozen reads
against a target genuinely busy (not idle), each agreeing with `ClassAwareObjectStore.size` and
none perturbing the fixture's own self-checked invariant.

**M20** turned Epic G's own step 6 into shipped code, against the thirteen-task plan in
`docs/tasks/M20/jdi-machinery.adoc` — `solution-design.adoc`'s own `D-29` is the authority for
what shipped, and `docs/tasks/M20/` was deleted once its lasting content was folded there
and into `docs/epic-g-engines-the-shell-does-not-own.adoc`'s own `Q-1`/`Q-18` entries (`T-5`'s and
`T-9`'s measurements). A sixth reactor module, `drlshell-jdi`, depending on `drlshell-spi`
alone — never `kie-api` or `drools-core`, every Drools name it touches held as a string in one
file, `DroolsInternals`, pinned by `DroolsInternalsCharacterizationIT` so an upgrade fails that
test by name rather than hanging or misreporting. No connector shipped from this repository at
`M20`, and `drlshell-dist` gains no dependency on the new module, so a shell built from that
milestone behaves byte for byte as `1.1.0`'s did — which is why it needed no story (`P-1`) of its
own. **One connector ships from this module now** — `US-59`'s generic `JdiConnector`, below — and
`drlshell-dist` still does not depend on it.

Every read and write primitive parks once, through `JdiAttachment.park` — including the four
rule-base-metadata reads (`types`/`rules`/`queries`/`globals`) the plan's own `d-park` ideal
describes as unparked and cached; that property is a named, deferred gap, not built, since the
structural path would need the same depth of internal-shape reverse engineering the facts probe
did and nothing measured showed it was worth it. `pendingActivations()` has no point-in-time
`kie-api` query at all — this project's own local engine tracks matches with a persistent
`AgendaEventListener`, which a stateless remote reader cannot install — so it walks
`session.getAgenda()`'s own internal `RuleAgendaItem`/`TupleList` structure by name instead,
found by reflecting a throwaway session before any JDI code was written. **Ids are the target's
own object identity** (`ObjectReference.uniqueID()`) **but generations are minted locally, never
read from the target** — measured mid-milestone that `uniqueID()` is unique only within one
target VM, so two independent restarts regularly mint the identical session id, which would have
made a restart invisible to `d-ids`' own staleness check.

**Writes are unblocked on ordinary mutating invocation, not on every hazard `Q-1` named.** `T-9`'s
own spike measured fifty rounds of construct-insert-fire safe at a mean hold of *51.02 ms*; the
unbounded-block hazard (invoked code blocking on a monitor another thread holds, with no
JDI-level timeout) was reasoned from `T-2`'s own deadlock — hit first-hand while writing
`JdiAttachment.attach`, confirmed via `jstack` — rather than re-measured with a second live
demonstration, which would have meant invoking from a background thread while the park's own
resume/disable bookkeeping ran concurrently on the caller's thread. `insert`/`update`/`delete`/
`setGlobal`/`fire`/`fireAgendaGroup` ship, each constructing the author's value text target-side
for a literal-only subset (a quoted string, a number, `true`/`false`, `null`) — anything else is
refused, naming the limit, since the module depends on nothing that could evaluate a general
expression. `install`/`remove` and `runQuery` do not ship; neither was ever in the plan's own
scope.

**Composition is proved, not assumed** (`T-11`): a real, external-package connector, built on
this module's own public types and loaded exactly the way `ConnectorDiscovery` builds its child
`URLClassLoader`, resolves `Connector`/`Engine` to the parent's copy even when its own classpath
duplicates them — the shape a shaded connector jar takes by accident — and fails loudly under the
one construction mistake that matters: a child loader built without the shell's own loader as
parent. Building that connector is what found `Capability` was package-private while `JdiEngine`'s
own public constructor took a `Capability.Mode` — uncallable from outside the package, invisible
until something outside it actually tried; both are public now.

**The post-M19 whole-tree review (2026-09-09, revisions 1.42 and 1.43)** — the eighth, and the
first since M13 — found nine things across everything M15–M19 shipped, and **all nine are now
closed**, two of them by new stories that shipped in the same round. The repairs worth knowing
about as rules rather than as history: `Y1` (four attached-session `InternalError` branches — see
the attachment-layer section below), `Y7` (a connector that declares a primitive supported and
then answers empty is an engine refusal, never an internal error), `Y9` (`US-42` and `US-43` have
acceptance suites at last), and `Y10` — found *by* those suites — an attached `$N` now carries the
generation it was **seen** under, so a restarted service is reported as such rather than as a
retracted fact. **`US-57`** put every write primitive under the standing `ask` policy, not the
three `US-56` named, and **`US-58`** made `/session` and `/connect` visible to `/help`. `D-27`
and `D-28` carry the full account; the smaller ones (`Y4`–`Y6`, `Y8`) are in revision 1.42.

**M18** turned `US-42`/`US-43` into shipped code, against the twelve-task plan in
`docs/tasks/M18/us-42-us-43.adoc` — `solution-design.adoc`'s own `D-27` is the authority for what
shipped, and `docs/tasks/M18/` was deleted once its lasting content was folded there. All
twelve tasks are done: the `d-requires` gate (`ShellCommand.requires()`/`needsLocalContent()`/
`reducedWithoutLocalContent()`, evaluated by `CommandAvailability`, enforced once above
`Shell.execute`'s dispatch and read again by `/help`'s own marking), `Shell`'s attached
construction path (an `Engine`, no `RuleBase` — `ruleBase()` throws rather than returning
`null`), the `Connector` SPI and its `ServiceLoader` discovery over a child classloader
(`--connector-path`, never `SessionClassLoader`), `/connect` (handled in `SessionRouter`, exactly the
way `/session` already is), `d-mode` (the mode is data on the attachment, worded from
`Connector.supportedModes()`), the two connector-earned refusals (`EngineIdleException`, and an
ordinary `Connector.AttachResult.Refused` for "more than one user"), `d-stale`
(`FactHandleRegistry` now remembers the generation each `$N` was minted under — closing a real
defect the M16 extraction had left as a stated placeholder in `LocalEngine.fact`, not merely a
gap this milestone happened to fill), and completion's own cached snapshot for an attachment
(`Shell.completionTypesSnapshot()`, populated once at `/connect` time, never by
`ShellCompleter` itself). The JDI machinery that would attach to a real JVM is deliberately *not*
here — every scenario above is proved against the fake connector `Q-14` obliges this repository
to ship (`dev.kierat.drlshell.fixtures.FakeConnector`, test-only) — and no concrete
connector ships in this repository at all. Four questions the plan's own X-numbers left open —
whether `/insert`'s value expression is ever evaluated against an attachment's own classes,
whether an attached session gets its own `SnippetStore`, what `/reset` means remotely, and what
distinguishes a closed attachment from a dropped connection — are recorded in `D-27` and block
nothing accepted so far.

**M17** turned `Q-19`'s answer into `US-55`, against the ten-task plan in
`docs/tasks/M17/us-55.adoc` — `solution-design.adoc`'s own `D-26` is the authority for what
shipped. `T-0` through `T-5`, `T-7`, `T-8` and `T-10` are done: the vocabulary rename,
`ShellContext`, `SessionRegistry`, `SessionRouter` (`/session` and `--session`), the
target-naming prompt, session-name completion, script mode, and the interactive wiring (`T-10`,
a task the plan's own table never named) that makes all of it reachable by typing.
**`T-6` — qualified ids (`api:$3`) — was designed and then dropped (2026-09-08), so M17 is
complete and this is not an outstanding task.** Every `$N`/snippet id anywhere in this shell is
unqualified, exactly as `1.1.0` rendered and parsed it, however many sessions are live. `D-8`
had accepted qualification on the claim that it makes the wrong-session mistake *unrepresentable*;
the design pass written to build it (`docs/tasks/M17/t-6-qualified-ids.adoc`) measured that it
does not — a bare `$3` stays legal and still means the addressed session either way — so what was
left on offer was paste safety, priced at a grammar in seven argument parsers, 27 rendering sites,
a wrapper for `/! n`, and `Shell` learning its own identity. `D-26` carries the decision and
`US-55`'s own amendment carries the argument.


**M27** turned `US-71` into a further reactor module, `drlshell-maven-plugin`, whose one goal
(`mvn compile drlshell:run`) forks the shaded jar on a Maven project's own classpath;
`solution-design.adoc`'s own `D-34` is the authority for what shipped, and `docs/tasks/M27/` was deleted once its lasting content was folded there and into `US-71`'s own implementation notes.
Two small changes to the shell itself came with it — `--drl` is repeatable and several `--classpath`
entries are added as one batch, reported once (`US-32`, amended) — and one `1.1.0` defect was
repaired on the way: `/insert` of a classpath class failed until some type was declared
(`RuleBase.declaredTypeClassLoader`; `US-16`, amended). The numbers `US-71` and `D-34` skip
`US-56`–`US-70` and `D-28`–`D-33` because those were taken on the branch
`t-6-dropped-us-56-accepted`, unmerged when M27 shipped and rebased onto it since. Not done, and recorded as open in `D-34`: recognising `mvnd` (the goal
hangs under it), any IDE's Maven runner, and a project built on the executable model. (`/insert`'s
assignment notation for project classes, also listed there, was closed in 1.2.2 by `US-16`.)

**M28** turned `US-49` into shipped code, against the nine-task plan in `docs/tasks/M28/us-49.adoc`
— `solution-design.adoc`'s own `D-35` is the authority for what shipped, and `docs/tasks/M28/` was
deleted once its lasting content was folded there and into `US-14`'s, `US-22`'s and `US-49`'s own
implementation notes. **A `declare` redefinition keeps every fact that fits, under the `$N` it
had,** and retracts and lists only the facts of a type that does not — `D-5` is narrowed, not
reversed, since nothing is ever migrated into a shape needing a value the author did not write.
The facts are captured before the replace (`DeclaredFactCapture`, retracting without releasing
ids), judged once per type after it (`TypeFit`, a pure function of the two definitions and of what
the facts were seen holding), and rebuilt into the **same** working memory — measured to survive
the replace, so the shadow session open question 12 had deferred was never needed. Four things
bite anything that touches this path: **`FactType.set` converts and never refuses** (narrowing,
`null` to `0`), so it is never the check that a value fits; **the in-place remap does not bump the
generation**, since the working memory is the same one, while an agenda-group swap does; **a
genuine change re-arms every live fact** (`C-27`), so the refresh report counts every one, kept or
classpath; and **the probe and the live build can disagree** — a rule whose constraint throws over
a live classpath fact fails only the live promotion — in which case the facts are put back into the
definitions the compensation restored. The plan's `T-7` also found that `D-27`'s `d-stale` had
never been true on the paths a typed rule and a global's rewrite take; fixed, with `US-22` amended.
**Fixed after it, 2026-10-22 (`C-28`):** the engine cannot promote in place a change that
regenerates a declared subtype before its supertype — hash order of the names, so any genuine
redefinition failed once an unlucky pair existed, and left the session unable to build the
subtype. `RuleBase.build` now takes a fresh container and session on the same release, carrying
facts and globals; every `Shell` install or removal adopts the remap through
`adoptReplacedWorkingMemory`. An agenda-group swap dropped every assigned global's value until
the same day (`C-11`, `US-22`); every replacement path now hands its successor facts and globals
through `RuleBase.carryInto`.


## Before touching the input layer

M6 is the first milestone since M1 whose hard parts are not `C-1`–`C-21` — nothing below is a
Drools engine constraint, all of it is this project's own line-classification code, and every
line is worth reading before changing `Shell.classifyFresh`, `Shell.continueBuffering`,
`InputClassifier`, or either driver:

* **A comment is skipped only where a fresh line is being classified, never where a line is
  being appended to a pending buffer** — the milestone plan's own `<<comments>>` decision,
  stated once in `Shell.isIgnorable` (called only from `classifyFresh`) rather than as a
  helper both call sites share. `//`/`/*` collide with DRL itself: at the top level nothing
  legitimate starts with either, but inside a pending multi-line snippet a `//` line is part
  of the definition's own text, and stripping it there is `US-30`'s own reproduced defect
  (a rule compiled successfully *without* the comment the author typed). `#` has no such
  collision and is a script-file convention only — tempting to handle identically to `//`,
  and wrong to, since the difficulty that matters is unique to `//`.
* **`Shell.continueBuffering`'s `startsWith("/")` guard exists to refuse a genuine command
  typed mid-snippet (`US-12`), and must stay narrow, not disappear.** It excludes `//` and
  `/*` specifically; a fix that instead removed the guard would silently re-accept a real
  command (e.g. `/cancel` typed with a typo) as though it were DRL text, buffering it into a
  definition that then fails to compile with no indication why.
* **A line reaching `Shell.execute` must be the line the author wrote — no caller may strip,
  trim, or otherwise alter it first.** Every classification `Shell`/`InputClassifier` perform
  strips a *local* copy for matching (`line.strip()`, `buffer.stripLeading()`) while storing
  or forwarding the original, so passing a raw, indentation-and-all line is always safe and is
  the only way `/list <id>`'s "verbatim, ready to copy" promise (`US-26`) and `/save`'s
  fidelity can hold. `InteractiveDriver` violated this from `US-01` onward — it stripped every
  line before calling `Shell.execute`, so an interactively-typed, indented `rule`/`declare`
  body was stored flush against the left margin — found and fixed in M6's own milestone review
  (the M6 milestone review), not by any story's own acceptance criteria; `/open`
  (`US-30`) and `ScriptDriver` (`US-35`) never had this defect, since neither ever calls
  `String.strip()` on a line before handing it to `Shell.execute`.
* **`ScriptRunner` judges a command versus a DRL definition structurally — the unit's own
  first line starts with `/` or it does not — never by inspecting the `Outcome` a line
  produced.** Enumerating command-shaped `Outcome` variants instead would silently go stale
  the next time one is added, the same class of defect M5's own review found twice over in
  prose that stopped tracking shipped code.

## Before touching the interactive layer

M7's Wave 2 (`US-31`, `US-34`, `US-33`, `US-13`, plus `US-21`'s interrupt fragment) is the first
work since M6 to touch JLine again, and it adds three collaborators around the one
`LineReaderBuilder` call site — worth reading before changing `DrlShell.runInteractive`,
`ShellCompleter`, or any of the three history classes:

* **`DrlShell.buildLineReader`, called from `runInteractive`, is the only place any of this is
  wired together, and the wiring order is load-bearing.** `LineReaderBuilder` gets a
  `SessionHistory` (via `.history(...)`) and a completer (via `.completer(...)`) in the same
  call; `HistoryPersistence.configure(...)` runs against the builder *before* `.build()`, because
  `LineReader.HISTORY_FILE` and its siblings are read only at build time. The completer is a
  `SessionAwareCompleter` over the registry (`T-10`), which delegates every non-session case to a
  `ShellCompleter` built around whichever session the line addresses.
  The reader's parser is `ShellCompleter.parser()` (no escape characters), and that is not
  cosmetic. JLine filters candidates by *its* word, split on whitespace only, so a candidate for
  the token after `Person(` must carry `Person(` in its value or it is silently dropped -
  `ShellCompleter.complete` does that alignment, and only for a candidate continuing the token, or
  every path in a directory matches. With JLine's default parser a chosen `name = ` is inserted as
  `name\ =\ `. A test that calls the completer directly sees none of this, which is why field
  completion never worked in a terminal until 1.3.0; the completion steps now apply JLine's filter
  and insertion, and anything they cannot reach is measured through a pseudo-terminal.
  `Terminal.handle(Signal.INT, ...)` (`US-21`'s interrupt fragment) is registered separately, on the built `LineReader`'s own terminal, once, before
  `InteractiveDriver.run()`'s read loop starts — see that class's own Javadoc for why one
  registration is correct for the whole session. Nothing below `Shell.execute` (`D-7`) knows any
  of this exists; a script or a startup option builds no `LineReader` at all.
* **The history store is three collaborators, not one, because JLine's own `History` interface,
  this project's own recording, and on-disk persistence are three different concerns that do not
  share a lifecycle.** `HistoryStore` (`US-31`) is the `Shell`-package source of truth — no JLine
  dependency, one entry per *complete* unit, recorded at the exact points `Shell.execute` already
  knows a unit finished, and it is what `/history`/`/! n` read. `SessionHistory` (`US-31`) is a
  `DefaultHistory` subclass that discards JLine's own automatic per-line `add(Instant, String)`
  and exposes a second, non-interface `record(String)` method `InteractiveDriver` calls to mirror
  `HistoryStore`'s own decision into JLine, so Up/Down/Ctrl-R recall exactly what `/history`
  lists, once per unit, never once per keystroke. `HistoryPersistence` (`US-34`) only decides
  *whether* to set `LineReader.HISTORY_FILE`/`.HISTORY_SIZE`/`.HISTORY_FILE_SIZE` on the builder
  and verifies the location is writable once at startup; it never touches `HistoryStore`, so
  `/history`'s own listing still shows only the current session even though Up-arrow reaches a
  previous one. Conflating any two of these three re-introduces a defect this project has already
  found and fixed once (see `US-31`'s and `US-34`'s own write-ups above for which).
* **`ShellCompleter` reads `Shell` through dedicated, non-JLine accessors and never calls
  `Shell.execute` — this is what makes "completion never mutates the session" true by
  construction, not by a test hoping nothing changed.** It reaches `ruleBaseInspector()`,
  `factCodec()`, `snippetStore()`, `sessionClassLoader()` and `commandRegistry()`, mirroring the
  seam `commandRegistry()` already established, and constructs no `Outcome` and calls no command.
  `tab-completion.feature`'s own "Completion never blocks" scenario asserts both halves of this —
  a prompt call returns quickly and the session is byte-for-byte unchanged after — and, like every
  Tab-keypress scenario in that file, does so by calling `ShellCompleter.complete(...)` directly
  rather than simulating a keypress through this project's own fake terminal harness, which cannot
  reach an escape sequence (the same substitution `US-31`'s own history scenarios already needed).
  **M18 (`T-11`) extended this discipline across a process boundary, not just past one:** every
  method above that would otherwise reach `ruleBaseInspector()`/`classpathEntries()` — which
  throw for an attached session, `D-attached` — now checks `Shell.hasLocalContent()` first and
  degrades to no candidates rather than crashing; type/field completion for an attachment reads
  `Shell.completionTypesSnapshot()` instead, a cache `SessionRouter` populates exactly once, at
  `/connect` time, never something `ShellCompleter` itself triggers — which is what keeps
  "completion never makes a round trip" true even against a real connector's network call, not
  only against `LocalEngine`'s own always-fast reads.
* **`M25` (`D-32`) widened what `ShellCompleter` completes — options, their values, and `/set` —
  without adding a second declaration of any command's own vocabulary anywhere.** Five rules, each
  costly to undo by reflex:
  - **Do not add `options()` to `ShellCommand`.** An option is read from the command's own
    `syntax()` string (`CommandOptions.of`, in the `command` package) — the obvious alternative is
    exactly the defect shape `scope()`/`requires()`/`needsLocalContent()` were introduced to avoid,
    and `CommandOptionsTest`'s own table is checked against behaviour, not against `syntax()`
    itself, for the identical reason.
  - **The option-name branch (`ShellCompleter.isTypingAnOption`/`completeOptionName`) is
    command-agnostic, ahead of `dispatchArgumentCompletion`'s per-command `switch` — never a new
    arm inside it.** A command declared tomorrow completes its options with no change here.
  - **An option needing `Primitive.AWAIT` (`--wait`/`--after`/`--before`) is filtered by
    `Shell.engine()::supports` alone, never a call that could round-trip** — `CommandOptions
    .primitiveFor` is the one map from option to primitive, beside the extraction.
  - **`ShellCompleter.VALUE_SOURCES` is the one table from an option (spelled with the separator
    its own command accepts) to its candidate values — `--mode`, `--after=`/`--before=`,
    `--connector`, `--wait`, `--agenda-group`, `--rerun`.** Do not normalise `=` and space, and do
    not hand-wire a seventh call site instead of adding a row. `--session` stays in
    `SessionAwareCompleter` on purpose — its source is `SessionRegistry`, which no `Shell` ever
    holds — the one option this table cannot reach.
  - **`/set` value completion (`ShellCompleter.completeSettingValue`) branches on `Settings
    .ValueType`, never on the setting's name, with no `default` arm** — `Settings.typeOf`/
    `enumValuesOf` are the read accessors; `Settings.ASK_VALUES` has no completer-side copy.
    `ValueType` is package-private, not `private`, for exactly this call site.

  A snippet id is not one vocabulary either: `/edit` resolves `SnippetStore.byId` over the whole
  store (a superseded snippet is a legitimate target), while `/save`'s trailing ids and `/drop`
  both accept `ACTIVE` only — each of `US-66`'s six new argument positions is its own arm in the
  per-command `switch`, on purpose, mirroring `/list`'s plural `filterKeyword()` versus `/drop`'s
  singular `label()` (`d-vocab`, `D-32`).

## Before touching the session layer

M17's own new seam, above `Shell.execute` — `SessionRegistry`, `SessionRouter`,
`SessionAwareCompleter`, `ShellContext` — worth reading before changing any of them, or before
wiring a new driver-layer entry point to them:

* **A session is a `Shell`, and `Shell` is never handed the registry.** `SessionRouter` is what
  reads `SessionRegistry`; nothing below `Shell.execute` (`D-7`) may. This is why `/session`
  cannot be an ordinary `ShellCommand` — a command only ever sees the one `Shell` it was built
  for — and why a pending buffer or a pending confirmation in the current session can never
  block a `/session` switch: the router decides before either ever reaches `Shell.execute`.
* **`ShellContext` holds five fields now, and adding a sixth needs the same justification each
  of these got** (`docs/tasks/M17/us-55.adoc`'s own measurement, plus M18's own addition):
  `historyStore`, `settings`, `editorInvoker`, `confirmationsDisabled` are shell-wide because
  nothing in `Shell`'s own `replaceRuleBase`/`resetSession` ever touched them; `connectors`
  (M18, `D-27`) joins them because a connector is discovered once, at startup, and every session
  `/connect` ever attaches is attached through the identical registered instance, regardless of
  which session happens to be current when it runs. `snippetStore`, `factHandleRegistry`, the
  pending `SnippetBuffer` and the pending confirmation are *not* here — they stay fields of
  `Shell` itself, which is what makes every per-session invariant hold by construction rather
  than by discipline. Moving one of those four into `ShellContext` by reflex, because "state" and
  "shell-wide" sound alike, reopens exactly the hazard `D-8` warns about for `$N` — silently
  sharing what must stay per session.
* **`--session <id|alias>` is recognized in first position only — the token immediately after
  the command name — and `--` in that position ends address scanning outright.** This is what
  keeps `/insert new Order("--session")` from being misread as an address: the router never
  inspects argument text past the command name for the flag, so a value that merely *contains*
  the words is never a candidate. Widening the check to scan anywhere in the argument string
  would reopen this.
* **The router strips the address before forwarding, and that is a named, permanent deviation
  from this file's own input-layer rule** (`a line reaching Shell.execute must be the line the
  author wrote`) — never extend the deviation to anything the router does *not* already do
  (trimming, normalising, or stripping anything besides `--session <id|alias>` itself). The
  compensation is `HistoryStore.replaceLastText`, called immediately after an addressed line
  executes, and it is why `HistoryCommand`/`BangCommand` read `Shell.replayExecutor()` fresh on
  every call rather than capturing `shell::execute` at construction — replaying a stored line
  that named `--session` has to go back through the router to be re-addressed, not straight to
  whichever `Shell` happens to own the command that asked.
* **Scope is declared by the command, never kept in a second list.** `ShellCommand.scope()`
  defaults `SESSION`; `HistoryCommand`, `BangCommand` and `SetCommand` override it `SHELL`. A
  router-side table of shell-scoped command names would be the identical defect shape
  `ScriptRunner`'s own note (below) already names for judging a line by inspecting its outcome
  instead of its own shape — it goes stale the next time a command is added.
* **Ids never qualify, and that is the design** (`D-26`, decided 2026-09-08 — `T-6` was
  designed and dropped, not deferred). A bare `$N`/snippet id always means whichever session the
  command is addressed at, and **there is no spelling for another session's id at all**, which is
  the invariant worth protecting: no id can carry a command across a session boundary, because no
  id names a session. Do not add qualification to one command's own argument parsing — not as a
  convenience, and not to unblock a feature that seems to need it. The known residual is that
  reading one session's listing and then typing an unaddressed `/delete $3` acts on the session
  you are addressing; that is accepted and named in `US-55`. Requiring an explicit `--session` for
  mutating id commands was considered and **rejected** — it defeats the concept of a current
  session — and what was accepted instead is `US-56`, which asks for confirmation before a
  mutation on a session **attached to an engine this shell does not own**, on a different axis
  entirely (whose engine, not which of my sessions). The local case stays unguarded by design.
* **Both drivers go through `SessionRouter`, and neither may hold a `Shell` in a field.**
  `InteractiveDriver` (`T-10`) and `ScriptDriver` (`T-8`) each take the router and resolve
  `registry.currentShell()` fresh on every read — prompt, renderer settings, history mirror,
  Ctrl-C handler. A captured `Shell` survives the `/session close` that released its rule base
  and goes on calling into a closed `KieSession` (`C-21`), which is the whole reason the field
  is gone rather than merely discouraged. `DrlShell.buildLineReader` is the one place the
  `LineReader` is composed, and its completer is a `SessionAwareCompleter` over the *registry*,
  never a `ShellCompleter` over one session.
* **A `/session` line is never recorded in history.** The router answers it above
  `Shell.execute`, and `HistoryStore` records only what `Shell.execute` sees — so Up-arrow does
  not recall `/session api`, and `/history` does not list it. True in script mode since `T-8`
  and interactively since `T-10`; making the router record its own lines is new behaviour and
  needs a story (`P-1`), not a quiet fix.

## Before touching the attachment layer

M18's own new seam on top of M17's — the `d-requires` gate, `Connector`/`ConnectorDiscovery`,
`/connect`, and `Shell`'s attached construction path — worth reading before changing any of
them, or before adding a command that touches `Engine` or local content:

* **`ruleBase()` throwing is the safety net, never the mechanism.** `CommandAvailability`'s gate
  above `Shell.execute`'s dispatch is what is supposed to keep any command declaring
  `needsLocalContent()` from ever reaching a `null` `RuleBase` on an attached session — reaching
  `ruleBase()`'s own `IllegalStateException` at all means that gate failed, not that it worked. A
  bare DRL construct (`declare`/`rule`/`query`/`function`/`import`/`global`) never goes through
  `CommandRegistry` at all, so the gate cannot see it either — `Shell.submit`'s own `null` check,
  first thing in the method, is what actually protects that path, and it is not optional cover
  for the same reason.
* **The gate guards a command; a command has branches, and nothing guards those.** A command
  declaring only SPI primitives (`/insert`, `/delete`, `/update`, `/facts`, `/fire`, `/global`,
  `/globals`, `/agenda`) is *available* on every attachment, so **not one of its branches may
  read local content** — no `ruleBase()`, no `factCodec()`, no `PatternAddress`, no
  `snippetStore()` read that assumes content. Four branches shipped in M18 violating this and
  answered `Outcome.InternalError` on every attached session until the post-M19 review found
  them (`D-27`'s own `d-degrade` amendment, finding `Y1`): `/insert`, `/delete <pattern>`,
  `/delete --all`, `/update <pattern>`. **A new branch that needs a pattern resolved calls
  `ReducedPatternAddress`, never `PatternAddress`,** and branches on `Shell.hasLocalContent()`
  to choose between them — `ReducedPatternAddress.NOTE` is the one wording for "this shell
  matched it, the engine did not", shared by `/facts`, `/delete` and `/update` rather than
  copied. **A value is constructed by `Engine.insert`/`Engine.update`, never by a local
  `FactCodec`,** which is what the SPI's own contract already said.
* **A command declares what it needs; nothing outside the command declares it for that
  command.** `requires()` (SPI primitives), `needsLocalContent()` (a `RuleBase`/`SnippetStore`/
  session classloader this shell itself built) and `reducedWithoutLocalContent()` (still
  answers, under different rules) are self-declarations on `ShellCommand`, read by
  `CommandAvailability` and by nothing else — the identical reason `scope()` already is one, and
  `ScriptRunner`'s own note above already names the defect shape a router-side or help-side table
  of command names would be. A command needing both `needsLocalContent()` and a nonempty
  `requires()` is a defect `CommandCapabilityDeclarationsTest` asserts against; do not add one.
* **`d-mode`'s wording is computed from `CommandAvailability.ModeContext`, never hand-rolled per
  command.** The three-way refusal text (unsupported outright; read-only with read-write on
  offer; read-only with nothing else on offer) lives in exactly one place,
  `CommandAvailability.reasonFor`, applied only when *every* missing primitive in an
  `UnsupportedPrimitives` result is one of the eight write primitives — a mixed read/write
  refusal falls back to the plain listing on purpose, since naming "reconnect in read-write"
  would be a half-true claim for the read half. `--force` has no path into any of this: it keeps
  skipping a local confirmation about losing facts (`D-21`) and is not, and must not become, a
  way out of a read-only attachment.
* **`d-stale`'s two maps must move together.** `FactHandleRegistry.generationById` and `byId` are
  cleared together by `reset()` but *not* the same map — `remapAfterEngineReplacement` updates
  `byId` for every remapped id and `generationById` for the identical set, deliberately leaving
  an orphaned id's generation untouched so a later lookup sees the mismatch. `bumpGeneration()`
  must be called *before* `remapAfterEngineReplacement` for the same swap, never after — reversed,
  every id (remapped or orphaned) reads as current, and no reference can ever be reported stale
  again. **Every path that replaces the working memory bumps, and only those:** `Shell.submitRule`
  and `Shell.commitRewrites` (an agenda-group swap) do, a rejection's recovery remap does not, and
  neither does a `declare` redefinition's in-place remap (`D-35`), whose working memory is the same
  one. The first two went unbumped until M28, behind a test that simulated the bump instead of
  driving a swap — drive the real path. `LocalEngine.engineGeneration`/`currentGeneration` is one counter now, owned by the
  registry — do not reintroduce a second field on `LocalEngine` that has to be kept in lockstep
  with it by discipline instead of by construction.
* **Completion for an attachment reads a cache; it does not populate one.** `Shell.
  refreshCompletionSnapshot()` is `SessionRouter.handleConnect`'s own call, once, right after a
  successful attach — `ShellCompleter` only ever reads `completionTypesSnapshot()` back. Wiring a
  new completion source for an attached session means adding another field `SessionRouter`
  refreshes at a similar, explicit, non-completion-triggered point — never a call to `Engine`
  from inside `ShellCompleter.complete` itself, which is the one thing `US-33`'s "never blocks"
  promise cannot survive against a real connector's own network latency.
* **A mutating command calls `Confirmations`, and nothing else does the asking.** `US-57` put all
  eight write primitives under the standing `ask` policy, so `/insert`, `/fire` and `/global` ask
  alongside `/delete`, `/update` and `/drop`. `ConfirmationGate.shouldAsk` is still the only place
  the policy is *read* (`D-28`); `Confirmations` is the only place the park-and-ask is *wired*.
  **A new mutating command declares its write primitive, calls `Confirmations.maybeAsk`, and
  accepts `--force` through `ForceFlag.strip` — never a fourth spelling of any of the three.**
  `CommandAvailability.WRITE_PRIMITIVES` is the one set answering both "is this a write for
  read-only mode?" and "is this a mutation the policy governs?", and a registry-enumerating test
  fails by name if a mutating command is added without a representative invocation.
* **An `Engine` call made above `Shell.execute` is outside every guard.** `Shell.execute`'s own
  catches are what turn `EngineIdleException`/`EngineUnavailableException`/`EngineRefusedException`
  into outcomes; `SessionRouter` has no such ambient mapping, which is why
  `refreshCompletionSnapshot` (its one such call) swallows and leaves the cache empty. Adding a
  second router-level engine call means giving it its own mapping, deliberately.
* **The child classloader `--connector-path` builds is never `SessionClassLoader`, and
  `ConnectorDiscovery` drives `ServiceLoader`'s iterator by hand.** The option is a
  colon-separated search path (`US-42`, amended 2026-09-14), split exactly as `--classpath` is,
  and every entry on it goes into **one** loader rather than one loader per entry — a connector
  jar must be able to resolve a class from a sibling jar, which is the shape a real connector
  ships in. A bad *entry* is refused by name before any loader is built; "nothing registered" is
  a judgement about the path as a whole, since an entry carrying only dependencies registers
  nothing and is not an error. Do not confuse it with `/connect`'s own `--connector <name>`,
  which selects among what was discovered and is unchanged. `hasNext()`/`next()` are
  called individually inside their own `try`/`catch (ServiceConfigurationError)`, never wrapped
  in one `forEach` around the whole iteration — the latter abandons every provider after the
  first bad one, defeating `Q-7`'s own "one bad connector must not stop the shell starting."
* **`/connect` is handled in `SessionRouter`, never as a `ShellCommand`, for the identical reason
  `/session` is not one.** Minting a session needs `SessionRegistry`, which no single `Shell` is
  ever handed (`D-7`). An `--alias` is validated *before* `Connector.attach` is ever called, so a
  doomed alias never spends a real attach attempt — validating only after a successful attach
  would mean a refused alias leaves a connection open with nothing addressing it.

## Before touching the JDI transport layer

`drlshell-jdi` (`D-29`) is the machinery a JDI-based `Connector` is assembled from, plus
`US-59`'s one **generic** connector built on it. Nothing in `drlshell-cli` or
`drlshell-dist` depends on this module: a shell reaches the connector by naming this module's
own jar on `--connector-path`, never by the dist bundling it. Worth reading before extending it or
writing a service-specific connector against it:

* **`JdiConnector` is generic, and that is the whole of why it may live here** (`US-59`, narrowing
  `Q-14`). It knows nothing about any service: it declares every `Primitive` and lets
  `Capability`'s own `declared ∩ possible` reduce that to what the transport can do; it reads
  `host:port` (or a bare port meaning `127.0.0.1` — all `JdiAttachment.attach` accepts) and
  refuses anything else rather than guessing; it passes every preflight refusal through verbatim,
  because the transport is what knows why it said no. **A connector that knows something about the
  service it attaches to does not belong in this repository** — that is `Q-14`'s line, unmoved.
  Its registration lives in this module's own `META-INF/services`, pinned *in the built jar* by
  `ConnectorPackagingIT`, since the jar is all a shell ever sees.
* **`Capability.WRITES_IMPLEMENTED` is the set that decides what a write-capable attachment
  offers, and implementing a primitive on `JdiEngine` does not add it.** It held nothing at all
  from `M20` until `US-59`, though `T-10` had shipped six writes with ITs behind them — so every
  write was denied in both modes and nothing noticed, because `WritesIT` calls the primitives
  directly and no connector existed to ask `supports()`. Adding a primitive here is a deliberate
  widening of this machinery's upper bound; `INSTALL`/`REMOVE` stay out because no implementation
  exists.
* **A JDWP agent accepts one debugger connection per process lifetime.** After a detach it stops
  listening, so an attach against a fixture that has already been attached to fails with
  "connection refused" — measured. A test needing two attachments needs two fixture processes,
  which is why `JdiConnectorIT` splits its two modes across two test methods rather than
  attaching twice in one.

* **Every Drools name is a string in `DroolsInternals`, and nowhere else.** The module never
  imports `org.drools`/`org.kie` (`ImportGuardTest` enforces it structurally), because every
  engine type it touches lives in another process and arrives as a JDI mirror looked up by name.
  A new primitive that needs a new method or field name adds the string there, not inline at the
  call site — `DroolsInternalsCharacterizationIT` is what fails, by name, the day a Drools
  upgrade moves `endOperation`/`opCounter`/`isThreadSafe`.
* **One park, through `JdiAttachment.park`, and everything expensive resolved before it.** The
  request is disabled the instant a park's own callback needs to invoke anything — enabled during
  an invocation is a deadlock with no exception and no timeout, measured first-hand while writing
  `T-2` and never worth re-proving live a second time. A new read or write adds one `park` call
  and does every lookup (`vm.classesByName`, `methodsByName`, `kiePackages()` navigation) inside
  it, batched (`WorkingMemoryReader`, `d-batch`) — never a second park for what one already
  suspended thread can answer.
* **A wait is not free, and the cost is the trigger, not the bound** (`M23`, `Q-22`, measured by
  `ArmedRequestCostMeasurementIT`). Holding a park's own `MethodExitRequest` armed and drained
  costs an ordinary service (~196 units/s) **half its throughput**, because such a request can
  only be filtered *by class* and so fires on every method exit of `StatefulKnowledgeSessionImpl`
  — `endOperation`, the only one `Park` wants, is **5.8%** of what arrives. A `BreakpointRequest`
  at `endOperation`'s own last line location is the same instant (past the `opCounter` decrement,
  so quiescence reads identically), fires 8.4× less often, keeps **94%**, and carries an
  *instance* filter a method-exit request cannot express. **`Park` has used the breakpoint since
  `M24`'s own `T-1`** — this is no longer a proposal to weigh, it is what ships; the numbers above
  are what `ArmedRequestCostMeasurementIT` still re-confirms on every run, unaffected by the
  production switch since it exercises both trigger shapes independently. **Measure this at an
  ordinary rate, not a saturated one:** against a fixture running flat out both mechanisms sit at
  ~4% of baseline because both queue behind the same wire, and the difference that decides the
  design is invisible — the first reading of that measurement was taken there and concluded the
  wrong thing. Structural `opCounter` polling costs nothing measurable and is a *presence*
  detector, never an event catcher (6 detections in 951 polls at ~196 units/s).
* **`BoundaryWatch` (`M24` `T-5`/`T-8`) is `Park`'s sibling for a different question: not "is the
  target quiescent" but "did operation `X` just start or finish."** Two `BreakpointRequest`s, one
  per phase — `endOperation`'s own last line for `AFTER` (`Park`'s own instant), `startOperation`'s
  for `BEFORE` — neither filtered by type (JDI's own filters cannot express it); a hit is matched
  by reading `frame.getArgumentValues()`'s first value and comparing it, by object identity,
  against one of the five `InternalOperationType` constants resolved once at construction with no
  invocation. **`BEFORE` carries no nested-exit guard the way `AFTER`'s `opCounter == 0` check
  does** — `T-8`'s own spike (fifty rounds of construct-insert-fire at `startOperation`'s exit,
  `opCounter >= 1`) invoked without distinguishing an outer bracket from a nested one and found it
  safe either way, which is what let `--before` ship at all.
* **One suspension serves a whole action list, never one per action** (`d-held`, `M24` `T-5`).
  `JdiAttachment.park` checks a held suspension before arming anything and reuses it instead —
  never a timeout, since the thread is already suspended. Guard every read of the hold with the
  identical lock (`holdLock`) the hold-budget watchdog takes to release it: a park mid-reuse must
  never be able to race the watchdog releasing that same hold out from under it. **Protecting the
  target beats completing the list** (`d-budget`): an unresumed hold is force-released by a
  lazily-started, one-per-attachment daemon thread after a generous, fixed bound (5 s) —
  `command.WatchBlockRunner` (the shell side) keeps its own, independent, identically-valued
  reporting bound, deliberately not required to equal this one, since the JDI-side watchdog
  protects the target even if the shell's own loop hangs.
* **Disabling an event request does not resume what it has already suspended.** `Park` disables in
  a `finally`, and that was not enough: an event raised in the window before `disable()` took
  effect left the service's own thread suspended with nobody reading the queue — **the service
  stops, silently and permanently.** Measured at 60 timed-out parks followed by *zero* units of
  work in a full second, and reachable in practice, since saturating the event channel is exactly
  how a park times out against a busy service. `Park.disableAndReleaseAbandonedEvents` (disable,
  then drain to empty, resuming every set) is the fix; **any new wait that stops reading the queue
  while a request is armed needs the same ending**, and it costs the shell rather than the
  service, so the drain probe can be generous.
* **Thread interruption does nothing on this transport, so cancellation is an explicit flag.**
  Two measurements, together decisive (`CancellationIT` pins both): `EventQueue.remove` does *not*
  throw `InterruptedException` when the calling thread's flag is already set — a park with the
  flag set served out its whole 5 s bound and then reported the service idle — and **JDI silently
  *clears* the flag** on any call that round-trips to the target, while leaving it alone on calls
  answered from its own caches, which is what makes it so easy to miss. Use
  `JdiAttachment.requestCancellation()`, set from another thread, never `Thread.interrupt()`.
  **A cancellation is `EngineCancelledException`, never `EngineIdleException`** — `d-order` treats
  the latter as permission to `vm.suspend()` the whole target, so confusing them turns a Ctrl-C
  into a stop-the-world of the service it was asking the shell to leave alone.
* **A read's park is bounded at `FALLBACK_PARK_TIMEOUT` (250 ms), not `DEFAULT_PARK_TIMEOUT`.**
  For `facts`/`fact`/`globals` the park's timeout is a detour, not an answer — `d-order` always had
  a frozen read waiting behind it, and the old bound spent two seconds reaching it. A working
  service parks in 6.8–7.8 ms (`Q-1`). Everything with no fallback — every write, and
  `pendingActivations` — keeps the 2000 ms bound, because there the timeout *is* the answer.
* **`JdiAttachment.frozen`/`frozenAtQuiescence` (`M21`, `D-30`) are `park`'s sibling, not its
  replacement, and the containment discipline is identical: `vm.suspend()`, the work, `vm.resume()`
  in one `finally` that runs on every path including a thrown one — a leaked suspend has no
  diagnostic and freezes the target forever, the same failure shape a leaked `MethodExitRequest`
  already had. `frozenAtQuiescence` layers the one precondition a frozen walk needs — `opCounter
  == 0`, read structurally — with a bounded retry; never add a second suspend call site instead of
  extending this one method, for the identical reason there is only ever one `park`.** Reads fall
  back park-then-frozen (`JdiEngine.facts`/`fact`, on `EngineIdleException`, `d-order`) and nothing
  else does: no write, and no `pendingActivations`, ever reaches `frozen` (`d-nowrites` — `Q-1`'s
  own measurement, invocation needs an event-suspended thread a fully frozen target cannot offer),
  which is why `JdiEngine`'s write dispatch switches over every `Primitive` with no `default`
  branch — a new write primitive without a case there fails the *build*, not merely a test.
  `WorkingMemoryReader.readAllFactReferencesFrozen` walks `ClassAwareObjectStore`'s own internals
  by field (`session.entryPointsManager -> .defaultEntryPoint -> .objectStore -> .concreteStores ->`
  each store's `.identityMap.facts`) — `concreteStores`' own JDK-named `array` field can hold
  `null`s between a removal and its own compaction, and `facts`' own JDK-named `table` field is
  key/value-interleaved with **even** slots the facts, so skip both kinds of gap or double-count or
  crash.
* **The two read paths render an object differently, and the spelling is the contract**
  (corrected 2026-09-14, by a real service, after `M21` shipped the limit unmeasured). Parked,
  `ValueRendering.render` asks the object (`toString()`); frozen, `renderStructural` reads its
  fields and renders `Type{f=v}` — bounded by `MAX_DEPTH` (2 levels), `MAX_EXPANSIONS` (48
  objects, the bound that protects `d-bounds` against *width*, which depth does not), `Type{...}`
  past a bound and `<cycle>` for a value already on the path being walked. **Do not make the two
  spellings converge:** they are different answers, and an author copying a value out of a listing
  has to be able to tell which one they have. A boxed primitive (`42`) and an enum constant
  (`MONDAY`) are the two deliberate exceptions, special-cased so they agree across both paths; a
  JDK collection is not special-cased and renders as the JDK's own internals. **An array is a
  third, partial exception, and the shape is shared rather than the answer** (2026-09-23): both
  paths bracket and elide identically (`[a, b, ... N more]`, `MAX_ARRAY_ELEMENTS`), and each then
  renders the *elements* its own way — so an array of primitives agrees across the two and an
  array of objects does not. Parked, this branch must come **before** the `ObjectReference` one:
  an `ArrayReference` is an `ObjectReference`, and an array type declares no `toString()`, so
  without it `JdiInvoke` threw `IllegalStateException` on any fact carrying a `byte[]` — the same
  fact rendering on an idle service and crashing on a working one. Reached only by a domain type,
  never by a fixture here, since every declared fixture type is `String`/primitive/enum/object.
* **`WorkingMemoryReader.instanceFields` is the one answer to "which fields are the fact's",
  and both read paths call it** (2026-09-23). `allFields()`, minus static, minus synthetic:
  statics belong to the class and cost a round trip and a `toString()` each, per fact, per
  listing; synthetics are the compiler's; inherited fields *are* the fact's, and `fields()` omits
  them, which is what a `declare X extends Y` needs. `readAllFields` used `referenceType()
  .fields()` and so got all three wrong while the structural walk beside it got all three right —
  invisible against a declared DRL type, which has no statics at all, and worth eleven values for
  one `java.lang.String` fact of which one is the string. Do not reintroduce a second field-
  selection rule next to this one. **A frozen read's
  own failure is an `EngineRefusedException`, never an `IllegalStateException`** — `Y7`'s rule,
  which is exactly what the old refusal broke: `Shell.execute` maps a refusal to a plain rejection
  and maps nothing else to `Outcome.InternalError`, so an unmapped throw tells the author to
  report a shell bug for what is this transport's own limit. `WorkingMemoryReader.requiredField`
  had the same shape and is fixed with it.
* **JDI does not autobox.** A method parameter declared `Object` refuses a bare primitive `Value`
  argument outright (`InvalidTypeException`). `JdiInvoke.box` is the one place a primitive is
  turned into its wrapper before being passed anywhere — matched to the parameter's own type
  name, not merely its argument count, since more than one wrapper class overloads `valueOf`.
* **A generation is minted locally, in `JdiAttachment`, never read from the target.**
  `ObjectReference.uniqueID()` is unique only within one target VM; two independent restarts
  regularly mint the identical session id, which would make `d-ids`' own staleness check
  meaningless if reused as the generation. `FactIdRegistry` mints the shell-facing `$N` the
  identical way, keyed by the target's own `uniqueID()`, but per-attachment, never across one.
* **Capability is `declared ∩ possible`, computed in one pure function (`Capability`), never
  hardcoded on `JdiEngine`.** `possible` excludes every write primitive in every mode today —
  `T-9`'s spike cleared ordinary mutating invocation, but nothing wider — so adding a ninth write
  primitive means adding it to `Capability.WRITES_IMPLEMENTED` deliberately, not merely
  implementing it on `JdiEngine` and assuming `supports()` follows.
* **A connector is loaded through a classloader with the shell's own loader as parent, never
  without one.** `T-11`'s own composition test is the worked example: a connector jar bundling
  its own copy of `drlshell-spi` resolves correctly when the child loader is built the right
  way, and fails with `ServiceConfigurationError: ... not a subtype` under the one construction
  mistake — proof, not assumption, that `ConnectorDiscovery`'s own parent-passing is load-bearing.
* **`FixtureService` (test-only) watches its own stdin for EOF, not a signal.** `Process.destroy()`
  does not reliably reach a child JVM's own shutdown hook in every environment this project's
  tests run in — measured directly against the identical process, where a raw `kill -TERM` worked
  and `Process.destroy()` did not. A new fixture-based test stops the process by closing its
  stdin (`FixtureServiceHandle.stopAndAwaitReport`), never by expecting a signal-driven shutdown
  hook to run.
* **A listing's budget is a listing's only.** `WorkingMemoryReader` has a bounded and a budget-free
  form of each reference gather. A listing uses the bounded one, with `ReadBudget.current()` or the
  default of 2000; anything that addresses one fact by `$N` — a read, an update, a delete — uses the
  budget-free one, and so does a `--limit` listing, which is bounded by its limit instead. A new
  path that reaches a fact by reference and calls the bounded form is `US-42`'s defect again; it
  has shipped twice, once for reads and once for writes.
* **A narrowed listing walks the stores, at a park too** (`D-33`). `getObjects()` answers every
  fact, so it cannot narrow and cannot bound by a type's count; do not route a narrowed listing
  back through it "because the park allows invocation" — the refusal would then depend on whether
  the service happened to be busy.
* **Ambient values are per thread, and a park's work may run on another.** Read `ReadBudget` and
  `WaitDeadline` before calling `JdiAttachment.park`, on the caller's thread, as `JdiEngine.facts`
  does — never inside the parked lambda.
* **The listing acceptance suites (`RunListingAcceptanceIT`, `src/test/resources/features`) drive
  the real shell and pay for three things measured while writing them.** An interactive shell waits
  for a quiet service *forever* by default (`US-60`), so `ListingFixture.attach` sets a 30 s wait
  as a hang guard and a quiet-service scenario sets `1s` itself, which is how an author reaches a
  frozen read. `JdiEngine` reads the rule base's types once, at attach, and a service already quiet
  then leaves them unknown, so the fixture attaches while the service is working and then waits for
  it to settle. And this JVM's debug agent does not accept a second debugger within 10 s of the
  first detaching, so a second fact type cannot be inserted from outside before the shell
  connects: `FixtureService` takes an optional fifth argument, a `String` it inserts itself when
  its active window closes.

## Before touching the Maven plugin

`drlshell-maven-plugin`, M27's own module. Its design is in `D-34`; these are the rules that
cost a measurement each to find:

* **The plugin never compiles against the shell, and its `drlshell-dist` dependency must keep
  its `*:*` exclusion.** It carries the jar's bytes and starts it. Dist's pom still declares all of
  Drools (`createDependencyReducedPom` is `false`), so dropping the exclusion puts Drools, JLine and
  SLF4J in Maven's plugin realm — and the goal still works, which is why nothing fails. Never add
  a dependency on `drlshell-cli`, `-engine` or `-spi`.
* **The fork is the design: never run the shell in Maven's JVM,** not "just when there is no
  terminal" either. Maven carries its own JLine and SLF4J, the shell's entry point ends in
  `System.exit`, and Ctrl-C reaches Maven first.
* **The `INT` handler (`sun.misc.Signal`, `InterruptIgnoring`) and the shutdown hook are both
  load-bearing, and both are undone in the one `finally` in `RunMojo.runAndWait`.** Without the
  handler, Maven exits on the first Ctrl-C and orphans the shell; without the hook, a killed Maven
  does the same. Each leaves the terminal raw. Moving either out of that `finally` leaks a
  process-wide handler.
* **The interrupt scenario has no automated test, and no test can reach it.** After any change to
  the fork, re-measure it by hand through a pseudo-terminal (Ctrl-C at the prompt, Ctrl-C during a
  runaway fire, then `/exit`, checking Maven survives the first two and the terminal is `icanon
  echo` afterwards) and record the result in `US-71`'s notes. A green build says nothing about it.
* **NEVER run the goal under `mvnd` when testing: it hangs.** The shell inherits the daemon's
  standard input, not the client's. Use plain `mvn`, with standard input from `/dev/null` or a
  file and a timeout.
* **The ITs must never `mvn install`.** `NestedMaven` stages the packaged plugin in an isolated
  repository under `target/` and chains the real one behind it with `maven.repo.local.tail`; that
  is the mechanism, and an install would write into `~/.m2`, which a test must never do. The
  `-am` rule applies here more than anywhere: this module depends on dist, which depends on
  everything.
* **The shutdown-hook IT holds standard input open through a FIFO** (`mkfifo`, POSIX only), because
  a plain pipe closes when the launcher exits and a shell that sees end of input leaves by itself —
  a false green. Do not "simplify" it to `ProcessBuilder`'s default input.
* **The goal's classpath is the project's, exactly, in Maven's order.** The one exception is an
  entry that is not on disk: refused when the project has sources for it and has not been built,
  otherwise left out and named (`ClasspathCheck`). Do not filter, reorder or deduplicate anywhere
  else, and do not pass `--quiet` to shorten the report — it silences the whole session.
* **The batch add is startup-only and bypasses `Shell.execute`.** `Shell.addClasspathEntries` →
  `ClasspathCommand.addAll` is not reachable by typing and is not recorded in history, while a
  single startup `--classpath` entry still goes through the router and is. Giving it a typed
  spelling is a change to the command surface and needs a story (`P-1`).
* **Maven injects an empty element of a list parameter as `null`.** `LoadFiles` filters it before
  anything reads it; so must any new list parameter.
* **The shell's Drools version reaches the plugin as a filtered resource, never from the jar's
  manifest** (a shaded jar's manifest reports the shell's own version), and filtering stays
  confined to `shell-drools.properties` so no other resource has a `${...}` rewritten.

## Before touching the rule-base layer

Read constraints `C-1`–`C-28` in the design document first. Each was found by experiment,
usually after a plausible design had already been written down, and each is invisible until
it bites:

- A rule cannot see a **global** declared in a sibling resource — not from its consequence and
  not from its constraint — and the incremental build reports success anyway (`C-1`, `C-5`).
  **An `import` and a `function`, by contrast, both cross resources fine** — a `function`
  measured with the identical four-position control discipline, M5 — which is why `C-1` now
  carries three corrections and why the preamble is a globals mechanism only, prepended to
  rule and query resources alone (`C-1`, `D-3`, `D-13`, amended 2026-08-30 and again M5). Do
  not reason about `import`/`function` and `global` as one thing; an earlier version of this
  file did, twice. **A `function` cannot see a global at all**, with or without a preamble
  copy — measured identical either way — so it is excluded from `D-3`'s invalidation set for
  the opposite reason `import` is included in nothing: there was never anything a preamble
  could enable for it. **And measure it through a live container** — a cold `buildAll()` shows
  every half green and proves nothing (`C-1`'s second correction, `US-06`).
- **A fact handle from a discarded session is null to one session and fatal to another**
  (`C-21`). `getObject` answers `null` — indistinguishable from a retracted fact — and `delete`
  throws a raw `NullPointerException` out of `drools-core`, past every guard this shell has. A
  session that is merely dropped keeps working silently; one whose `RuleBase` was closed throws
  `IllegalStateException` on every call. That is why a swap must close what it discards.
- **A simple name can be bound by an import only once per session, and the binding outlives the
  resource** (`C-20`). Replacing or dropping the import does not release it; the engine accepts
  the rival silently and blames a later rule. `Shell.submitImport` refuses it up front — the one
  deliberate departure from `D-6`'s "never second-guess the compiler", and it is named in
  `US-14`'s amendment note.
- **A clean `IncrementalResults` does not mean the snippet compiled.** The second error
  channel is `updateToVersion`'s returned `Results`, read *after* promotion, so installing a
  snippet needs a compensating rollback (`C-5`, `D-2`).
- A snippet must hold **exactly one** definition (`C-2`).
- Rewriting a `declare` resource is destructive **even byte-identical**, and
  `FactType.getFactClass()` conceals it — so never compare `Class` identity to decide
  whether facts need migrating (`C-6`, `D-13`).
- A redefined `declare` makes the engine stop matching existing facts *silently* (`C-3`).
- Diagnostic line numbers are offset by the generated preamble, and the offset varies
  (`C-4`).
- **A fact inserted but never fired over is matched *twice*** by the first rule later added
  for it (`C-10`) — **and if what is added is a *query*, that resource can then never be removed
  again** (`C-23`, M11): removing it throws a raw `NullPointerException` out of `drools-core`
  (`SegmentMemory$SegmentPrototype.getNodesInSegment()`), reached by `/query`, `/facts <pattern>`,
  `/update <pattern>`, `/delete --all <pattern>`, `/drop query`, and an ordinary `global`
  declaration (which rewrites every active query resource, `D-3`). Both are closed by one
  unconditional `session.fireAllRules(0)` — `RuleBase.flushPropagation()`, at the top of
  `RuleBase.install`. **No caller needs to reason about either any more, and none should try:**
  `US-21`'s `Shell.primeAgendaIfSafe` and its `safeToPrimeUnconditionally` gate are gone, along
  with the `primeIfSafe` `Runnable` four commands used to thread through. A bound-0 fire fires
  nothing and *preserves* the pending activation (measured — it is not the destructive
  `AgendaFilter` this project already rejected), so it needs no gate; the gated, *unbounded*
  version did, and its gate declining is what exposed `C-23` for three milestones. `/fire`
  itself still never reasons about `C-10` at all. **It does not throw, either (M14, `X2`):** a
  bound-0 fire propagates, propagating evaluates the author's own constraints, and one of those
  can throw — which used to make the flush the reason an unrelated install or *removal* failed,
  defeating `QueryRunner`'s own cleanup `finally`. It swallows and logs; nobody asked for it, and
  the next real fire propagates the same thing and does tell the author.
- **The author's own rule code runs during a promotion and during a bound-0 fire, not only
  during a fire** (`C-25`, M14) — and *a promotion that throws still promotes*. Three engine
  calls this shell makes for reasons of its own (`container.updateToVersion`, `fireAllRules(0)`,
  `fireAllRules()`) all execute arbitrary user code, so every one of them needs its own guard:
  `RuleBase.build` (phase two → an ordinary `BuildFailure`, which is what makes `install`'s
  restore-and-compensate run), `RuleBase.compensate` and `RuleBase.flushPropagation`
  (swallow-and-log — neither is something the author asked for), `QueryRunner.run`/`matchFacts`
  (around the results read, as `runNamed`/`evaluate` always did), and `AgendaInspector.fire`.
  **A fire-time failure is not always one of the two named exception types:** an `eval()` throws
  a plain `RuntimeException` (the real message on its *cause*), and a runaway function throws a
  `StackOverflowError`, which no catch of `RuntimeException` sees at all.
- **A rule's non-default `agenda-group`/`ruleflow-group` crashes the raw engine** — not because
  of the attribute itself, and not because a rule is "added after the session exists" (`C-11`,
  corrected M7): the real trigger is a *live session attached at update time*, only for the
  KieBase's own zero-to-one agenda-group transition (a second group, or a removal, is safe
  live, measured). `RuleBase.installCarryingAgendaGroup` (`US-22`) is now what the engine
  actually needs: prove the candidate clean in a throwaway build first (no live state touched
  on a rejection), then dispose the live session, promote for real, and take a fresh one from
  the same container, setting every assigned global on it and re-inserting every fact by the same
  object reference (`RuleBase.carryInto`), pairing old and new `FactHandle`s *by list position*,
  never by `equals()` (two handles from different
  sessions can be equal to each other, measured). `C-19`'s re-armed-agenda hazard is the
  unavoidable cost, reported via `Outcome.SessionRefreshed`. **The pre-check that routes a
  resource into this path must scan masked text, never raw text** (M10, `T1`/`T2`) — a rule
  named `"notify when late"`, or one carrying a `//` comment mentioning `when`, defeats an
  unmasked scan for the real header keyword either direction: the attribute goes unseen (this
  crash reappears, permanently) or is wrongly seen (a needless session replacement).
  `RuleBase.hasAgendaGroupAttribute`/`checkExtendsClause` (`C-7`) both scan
  `RuleBase.maskCommentsAndLiterals`'s masked view now, a deliberately independent copy of
  `InputClassifier`'s own masking algorithm.
- **Removing a classpath entry is a generation replacement, never a subtraction** (`US-52`,
  `C-18`). `SessionClassLoader` is append-only *within* a rule-base generation, so
  `/classpath remove` builds a candidate loader (`without(entry)`), proves every current resource
  still compiles against it (`probeWith` — the compiler's refusal *is* the dependency check,
  `D-20`), and only then calls `RuleBase.rebuiltOn`, which replays `currentContent` by path so no
  snippet id moves. **Never reach for `SnippetStore.reinstall` here** — it renumbers, which is
  right where a resource genuinely moved and wrong where only the classloader changed. Facts and
  assigned global values are read *before* the swap (`C-16`) and reported, never carried.
- **A failed `buildAll()` leaves no `KieModule`, so `newKieContainer` throws** (`C-26`) rather
  than answering with an empty container — the errors are on the documented `Results` channel,
  but the container call is what fails first. Any new build-then-containerize path needs the
  whole sequence in one `try`, not a `Results` check followed by a container.
- **A genuine change to a `declare` re-arms every rule over every live fact** (`C-27`), classpath
  facts included, though none is retracted or re-inserted; a byte-identical one, a rule change and
  an added type do not. Any report of what a redefinition costs the agenda has to count every live
  fact, not only the ones the shell rebuilt. A *failed* genuine redefinition re-arms them too, and
  because the re-evaluation runs during promotion (`C-25`), a constraint that throws over a live
  fact fails the live build of a redeclaration the throwaway probe accepted.
- **A container cannot promote in place a change that regenerates a subtype before its
  supertype** (`C-28`) — the engine redefines regenerated classes in the hash order of their names,
  so whether a genuine `declare` change fails depends on which subtype/supertype pairs exist, not
  on what changed, and a throwaway probe never sees it. `RuleBase.build` recovers in a fresh
  container on the same release; a new build path that promotes must go through `build`, and a new
  caller of `install`/`remove` must adopt `BuildResult.Success`'s remap, or its `$N`s point into a
  disposed session (`C-21`).
- **A stale fact handle cannot be retracted** (`C-13`). After a `declare` is replaced,
  `delete(handle)` against a fact of that type returns normally and does nothing. Resolved for
  real callers by `US-14`: `Shell.submitDeclaration` now collects, renders and retracts every
  live fact of *every* declared type *before* attempting the replace, never after — since M28
  without releasing their ids, so the facts that fit can be rebuilt afterwards under them (`D-35`).
- **A genuine `declare` change regenerates every declared type's class, not only the one
  changed** (`C-14`) — `RuleBase.replace`'s own full-rebuild strategy (`C-8`'s fix) has this
  as an unavoidable side effect; a byte-identical redeclare, or adding a brand-new type or
  rule, does not have it. This is why `US-14`'s retraction sweeps every declared type rather
  than only the one named in the resubmitted snippet — and why, since `US-49`, a type the author
  did not change always fits and keeps its facts.
- **`kie-api`'s own `Rule` exposes neither salience nor agenda group**, and
  `KiePackage.getRules()` silently includes queries (`C-15`) — both read instead through
  `org.drools.base.definitions.rule.impl.RuleImpl`, confirmed identical under both engine
  profiles, and `getKnowledgeType() == KnowledgeType.RULE` filters queries out, never
  `instanceof Query`, which is not reliable.
- **The classloader the `KieContainer` gets is not the one the build gets** (`C-17`). Before
  `US-04`, `RuleBase` passed its `URLClassLoader` to `newKieContainer` and nothing else, so a
  type reachable only through the session classpath could not be named in DRL at all — and the
  diagnostic says the opposite of what is true (`Only a type can be imported. com.acme.Order
  resolves to a package`). Fixed: `newKieBuilder(fileSystem, classLoader)`, in all three places
  `RuleBase` builds. Pinned by `SessionClasspathContractTest`.
- **An appended classpath entry can invalidate what already built, and cannot be taken back**
  (`C-18`). The live session survives the append; the *next* build is what fails, blaming
  resources nobody touched. `/classpath add` therefore proves an entry harmless in a candidate
  rule base (`RuleBase.probeWith`) before appending — any *new* path that extends the session
  classpath must do the same, or it reopens this.
- **Removing a `declare` resource is not the destructive operation *replacing* one is**
  (`C-16`) — unlike `C-13`/`C-14`, a live fact of the removed type stays counted, readable
  through its handle and retractable afterward. What breaks instead: the fact's *fields*
  become unreadable once the type is gone, so they must be read before the removal is
  attempted, never after.
- **A `global` registration is sticky, like `C-20`'s import binding, but with no functional
  effect** (`C-22`, M9). Removing the one resource that ever declared a global leaves
  `KiePackage.getGlobalVariables()` still reporting it, even after a fresh whole-project
  `buildAll()` — measured directly against a bare `RuleBase`. Unlike `C-20`, nothing can
  actually reach the name through this: a rule submitted afterward still fails to resolve it,
  since `C-1` means it only ever sees what its own resource's preamble declares. The
  stickiness is confined to `KiePackage`'s own listing — any caller reading global names
  from it as "currently declared" must cross-check `SnippetStore` first, or reproduce
  `GlobalsCommand`'s own pre-M9 defect. **Stated once, missed twice** (M10, `T4`/`T5`):
  `RulesCommand`'s own `/rules` summary and `GlobalCommand`'s own `/global` assignment guard
  both predated this note and neither applied it — fixed the identical way `GlobalsCommand`
  already was.

Several claims in earlier versions of that document were wrong and are marked as corrections
in place. Prefer the document's measurements to its prose where the two disagree, and prefer
the tests to both.

Those constraints are enforced by the characterization tests in
`src/test/java/dev/kierat/drlshell/engine/`. They assert how *Drools* behaves,
not how this project's code behaves, and they are the regression suite for every Drools
upgrade. When one of them fails, the engine's behaviour has changed and the design needs
revisiting — do not adjust the assertion to make it pass.

## Build

```bash
mvn verify                          # unit tests, package, acceptance + shaded-jar tests,
                                    # and the Maven plugin's ITs (a real nested mvn)
mvn test                            # unit tests only
mvn -Pexecutable-model verify       # swap in the executable-model engine
mvn checkstyle:check                # style report; on demand, never fails, not part of verify
java -jar drlshell-dist/target/drlshell.jar
```

`config/checkstyle/checkstyle.xml` is stock `google_checks.xml` from the checkstyle version the
pom pins, with two modules changed and nothing else: `Indentation`'s widths doubled for this
project's four spaces, and `LineLength`'s max raised from 100 to 120. The file's own header
comment carries the exact values and the one-line diff that re-checks it against stock — keep
that list in step with the file, since it is the only record of what is local. The existing tree
still has thousands of findings against this configuration, none of them addressed, which is why
nothing is bound to a lifecycle phase; the pom's own comment records what to change to make it a
gate. Upgrading checkstyle means re-extracting `google_checks.xml` from the new jar and
re-applying those two blocks.

`*Test` runs under surefire, `*IT` under failsafe after packaging. `ShadedJarIT` guards the
distributable artifact and must not be weakened (P-3).

## Deviating from a principle

Permitted, but never silently. Name the principle, the reason, and what would have to be
true to comply — in the change description. An unstated deviation is a defect regardless of
the code's quality.
