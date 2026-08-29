# Working in this repository

## Required reading

Two documents govern this project. Read both before making a change; they are the
authority, not this file.

| Document | Authority |
| --- | --- |
| [`docs/constitution.adoc`](docs/constitution.adoc) | **How** work is done. 17 binding principles, a compliance checklist, and the amendment procedure. |
| [`docs/user-stories.adoc`](docs/user-stories.adoc) | **What** the shell does. Stories `US-01`–`US-36` with Gherkin acceptance criteria, plus open technical questions in Appendix C. |
| [`docs/solution-design.adoc`](docs/solution-design.adoc) | **How** it is built. Components, decisions `D-1`–`D-18`, and — most importantly — the constraints `C-1`–`C-14` that the Drools engine imposes and that were established by running it. |

The constitution binds human and AI authors equally. Reporting a change as done asserts
that its compliance checklist (Part II) is satisfied.

## The four that are violated most easily

The full set is in the constitution. These are the ones that fail silently:

- **P-1 — no behaviour without a story.** Amend `docs/user-stories.adoc` first, then
  implement. Refactoring and build work need no story; behaviour does.
- **P-2 — the failing test comes first,** and must be *seen* to fail for the intended
  reason. A test never observed failing is untrusted.
- **P-3 — verification is empirical.** Run `mvn clean verify`. Resolve versions,
  coordinates and resource names from the artifact or registry, never from memory. Test
  what ships in the jar, against the jar.
- **P-6 — failure never corrupts session state.** A rejected snippet or failed command
  leaves the rule base and working memory exactly as they were, and a test proves it.

## Current work

`docs/tasks/` holds per-story task plans — working material, not authority, and deletable
once the story ships.

**M1 (`docs/tasks/M1/`) is complete, released as `0.1.0`.** All five of
[`milestone-working-memory.adoc`](docs/tasks/M1/milestone-working-memory.adoc)'s stories,
`US-16` through `US-25`, shipped, and all seven findings in
[`milestone-review.adoc`](docs/tasks/M1/milestone-review.adoc) are fixed. `us-07.adoc`,
`us-08.adoc`, `us-16.adoc`, `us-20.adoc`, `us-21.adoc`, `us-24.adoc` and `us-25.adoc` are
kept only for reference.

**M2 (`docs/tasks/M2/`) is complete, released as `0.2.0`.** All four of
[`milestone-correcting-a-scenario.adoc`](docs/tasks/M2/milestone-correcting-a-scenario.adoc)'s
stories — `US-18` `/delete`, `US-17` `/update`, `US-14`'s type-redefinition retraction, `US-19`
pattern addressing — have shipped, making a session correctable where M1 made it only
buildable, and both findings in
[`milestone-review.adoc`](docs/tasks/M2/milestone-review.adoc) are fixed. `us-18.adoc`,
`us-17.adoc`, `us-14.adoc` and `us-19.adoc` are kept only for reference.

Load-bearing decisions from this milestone, still relevant to anything touching working
memory or the rule-base layer:

* `FactHandleRegistry` grew both directions it was missing: `release`/`releaseAll` (`US-18`,
  `/delete`'s own primitive — the registry's first removal path) and `idOf` (`US-19`, the
  reverse handle-to-id lookup — a pattern match hands back a fact, `getFactHandle` turns that
  into a handle, `idOf` turns that into a shell id).
* `FactCodec.fieldsEqual` (`US-17`, `D-14`'s no-op comparison): field-by-field via `fieldsOf`
  for a declared type (whose generated class has no meaningful `equals` of its own),
  `Object.equals` for anything else — a record's own generated `equals` is reused, not
  reimplemented, since `FactCodec` has no field-by-field access to a non-declared type's
  internals.
* `US-14` resolved the milestone plan's own "hard problem" (`milestone-correcting-a-scenario.adoc`'s
  own `P-6` deviation question): a redeclaration
  retracts before attempting the replace (`C-13` — a stale handle's retraction is a silent
  no-op), and a failed redeclaration with facts already retracted reports precisely and
  accepts the loss — a declared, narrow `P-6` deviation (`solution-design.adoc` `D-5`).
  Implementing it surfaced `C-14`: a genuine `declare` change regenerates *every* declared
  type's class, not only the one redefined — confirmed with the user mid-implementation, since
  it widened the story's own blast radius past what its Gherkin originally promised, and the
  retraction sweep was expanded to match.
* `US-19` added `QueryRunner.matchFacts` — a second rewrite rule from `/query`'s own `run`,
  guaranteeing a whole-fact binding on exactly one base pattern (no `and`/`or`/`not`/`exists`)
  — and `PatternAddress`, shared by `DeleteCommand`/`UpdateCommand` to resolve a pattern to
  zero, one, or many ids before either command's *existing* mutation path runs unchanged.
  `FactCodec.leadingCallShapeEnd` (a new text scanner, no reflection) splits `/update <pattern>
  <value>`'s two adjacent, call-shaped halves.
* A forward-pointing note, not yet acted on: `solution-design.adoc`'s Open Question 12
  records a cleaner alternative to `US-14`'s `P-6` deviation — build the redefinition on a
  throwaway session, swap it in only once every fact is proven to still fit — deferred because
  it needs a session-supplier indirection `US-03`/`US-04` (also unstarted) already need.
  Revisit `US-14`'s failure path once that indirection exists.

**M3 (`docs/tasks/M3/`) is in progress.**
[`milestone-knowing-the-session.adoc`](docs/tasks/M3/milestone-knowing-the-session.adoc)
scopes `US-05` `/help`, `US-26` `/list`, `US-28` `/rules`+`/types`, `US-27` `/drop` and
`US-29` `/save` — the session becomes legible where M1 made it buildable and M2 made it
correctable. `US-05` has shipped (`docs/tasks/M3/us-05.adoc`): `/help`, grouped by topic in
Story Index order, `/help <command>` with a worked example, and an honest unknown-command
error (up to three edit-distance suggestions) in place of the old "not implemented in this
version" fallback that used to claim `/lst` was a real, merely-unbuilt command.
`CommandRegistry` now preserves registration order (`LinkedHashMap`, not
`Collectors.toUnmodifiableMap`) and owns the suggestion lookup; `ShellCommand` grew
`topic()`/`example()`, required on every implementation, not defaulted. Four stories remain.
Two things to know before starting the next one:

* Unlike M2 — and unlike `US-05` — `US-28` and `US-27` are **not** satisfied by the existing
  stories as written. `US-28` promises columns (`salience`, `agenda group`, `snippet id`)
  that `kie-api`'s `Rule` does not expose, and `US-27` specifies an outcome the engine will
  not produce (dropping a type a rule uses is *rejected*, not warned about). Both need
  `docs/user-stories.adoc` amended **before** implementation, not alongside it.
* Two constraints proposed by the plan's own measurements, to be pinned as tests when the
  owning story lands: **`C-15`** — `kie-api` exposes neither salience nor agenda group, and
  `KiePackage.getRules()` silently includes queries; **`C-16`** — removing a `declare` is
  *not* the destructive operation replacing one is (facts survive, stay readable and stay
  retractable), which is the opposite of what `C-13`/`C-14`'s neighbourhood suggests.
* `US-27`/`US-29` both need the shell to ask for confirmation, which `P-9` forbids solving
  with a blocking read. The plan's recommended shape reuses `SnippetBuffer`'s pending-state
  precedent so `Shell.execute` stays a pure function of one line.

## Before touching the rule-base layer

Read constraints `C-1`–`C-14` in the design document first. Each was found by experiment,
usually after a plausible design had already been written down, and each is invisible until
it bites:

- A rule's **consequence** cannot see a global declared in a sibling resource — and the
  incremental build reports success anyway (`C-1`, `C-5`).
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
  for it, unless `fireAllRules()` is called once, as a no-op, in between (`C-10`). Resolved
  for real callers by `US-21` — `Shell.primeAgendaIfSafe`, called before every rule
  installation and before every ad-hoc query. Any *new* path that installs a rule or a query
  must call it too; `/fire` itself never reasons about `C-10` at all.
- **A rule's non-default `agenda-group`/`ruleflow-group` crashes `fireAllRules()` outright,**
  not merely stays inert — added, as every rule is, after this project's one long-lived
  session already exists. No workaround found (`C-11`); `agenda-group` is unusable until
  `US-22` resolves it.
- **A stale fact handle cannot be retracted** (`C-13`). After a `declare` is replaced,
  `delete(handle)` against a fact of that type returns normally and does nothing. Resolved for
  real callers by `US-14`: `Shell.submitDeclaration` now collects, renders and retracts every
  live fact of *every* declared type *before* attempting the replace, never after.
- **A genuine `declare` change regenerates every declared type's class, not only the one
  changed** (`C-14`) — `RuleBase.replace`'s own full-rebuild strategy (`C-8`'s fix) has this
  as an unavoidable side effect; a byte-identical redeclare, or adding a brand-new type or
  rule, does not have it. This is why `US-14`'s retraction sweeps every declared type rather
  than only the one named in the resubmitted snippet.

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
mvn verify                          # unit tests, package, acceptance + shaded-jar tests
mvn test                            # unit tests only
mvn -Pexecutable-model verify       # swap in the executable-model engine
java -jar target/drlshell.jar
```

`*Test` runs under surefire, `*IT` under failsafe after packaging. `ShadedJarIT` guards the
distributable artifact and must not be weakened (P-3).

## Deviating from a principle

Permitted, but never silently. Name the principle, the reason, and what would have to be
true to comply — in the change description. An unstated deviation is a defect regardless of
the code's quality.
