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
correctable. `US-05`, `US-26`, `US-28` and `US-27` have shipped. One story remains —
`US-29`. Load-bearing decisions so far:

* `US-05` (`docs/tasks/M3/us-05.adoc`): `/help`, grouped by topic in Story Index order,
  `/help <command>` with a worked example, and an honest unknown-command error (up to three
  edit-distance suggestions) in place of the old "not implemented in this version" fallback
  that used to claim `/lst` was a real, merely-unbuilt command. `CommandRegistry` now
  preserves registration order (`LinkedHashMap`, not `Collectors.toUnmodifiableMap`) and owns
  the suggestion lookup; `ShellCommand` grew `topic()`/`example()`, required on every
  implementation, not defaulted.
* `US-26` (`docs/tasks/M3/us-26.adoc`): `/list`, `/list --all`, `/list <kind>`, `/list <id>` —
  the first production reader of `SnippetStore`, which had called itself "the model behind
  `/list`, `/drop` and `/save`" since `US-07` with nobody calling it. `SnippetStore` grew one
  new method, `all()` (every snippet ever installed, in id order, whatever its status) —
  resolving the milestone plan's own "one method with a filter, or four named ones" question
  in favour of one enumeration, filtered by the caller. `SnippetKind` grew `label()` (the
  singular noun a listing row shows — `"type"` for `DECLARE`, not `"declare"`) and
  `filterKeyword()`/`fromFilterKeyword()` (the plural `/list <kind>` argument — `"types"` for
  `DECLARE`, deliberately breaking the otherwise-regular "add an s" pattern, per the story's
  own Gherkin). The default listing shows each snippet's own first line ("headline"), not its
  full body; `/list <id>` alone shows the complete verbatim text — mirroring `/facts` vs.
  `/facts $N` (US-20) rather than inventing a new split, and recorded as a `NOTE` on `US-26`
  itself since the story's own Gherkin didn't fix that shape.
* `US-28` (`docs/tasks/M3/us-28.adoc`): `/rules`, `/rules <name>`, `/types`. Unlike
  `US-05`/`US-26`, this story genuinely could not proceed as written — `kie-api`'s own `Rule`
  exposes none of salience, agenda group or snippet id. Resolved by measuring, not guessing:
  a two-profile spike (`classic-engine` and `-Pexecutable-model`) confirmed the runtime `Rule`
  object is always `org.drools.base.definitions.rule.impl.RuleImpl`, with identical
  `getSalienceValue()`/`getAgendaGroup()`/`isMainAgendaGroup()` behaviour under both — pinned
  as **`C-15`** in `solution-design.adoc`, with `RuleIntrospectionContractTest` running it
  under both `mvn verify` and `mvn -Pexecutable-model verify`. `RuleBaseInspector` (new,
  `engine` package) is the one place this project casts to `RuleImpl`, guarded by
  `instanceof`, never an unchecked cast; `drools-base` is now a declared, not merely
  transitive, dependency (`pom.xml`, `P-5`). `RuleBase` grew `kiePackage()`, the same
  centralising accessor `factType`/`hasRule`/`hasQuery` already provide. An agenda group a
  rule never wrote renders `(default)`, never the engine's own literal `"MAIN"`. `D-19`
  records the resulting split: `RuleBaseInspector` reads the `KieBase` alone; `RulesCommand`
  alone joins it with `SnippetStore` for a rule's id and source; `TypesCommand` needs no join.
  A second, unplanned finding while writing `RulesCommand`'s tests: `KiePackage.
  getFactTypes()` does not preserve declaration order (unlike `getRules()`), caught by a
  failing test, not by inspection — `RuleBaseInspector.types()` now sorts by name to give
  `/types` a deterministic order the raw API does not.
* `US-27` (`docs/tasks/M3/us-27.adoc`), the milestone's hard story: `/drop <id>`, `/drop
  <kind> <name>`, `--force`. Also could not proceed on its own Gherkin — "Drop a type still
  in use" bundled live facts and a dependent rule under one "warn, then confirm-or-`--force`"
  consequence, but a dependent rule is *refused outright* by the engine, with its own
  automatic rollback, before any confirmation could matter. `user-stories.adoc`'s `US-27` is
  now two scenarios instead of one. Pinned as **`C-16`** in `solution-design.adoc`: removing
  a `declare` (unlike *replacing* one, `C-13`/`C-14`) leaves facts alive and retractable, but
  a fact's fields become unreadable once the type is gone — so `Shell.factsOfType` (read
  only) must run *before* any removal is attempted, while `Shell.retractByIds` (retraction by
  already-known id, no re-render) is safe to run *after* one succeeds — the opposite ordering
  from `US-14`'s own `C-13` constraint, not the same one. `D-20` records the chosen
  resolution for the dependent-rule case: refuse and name the dependent, reusing
  `RuleBase.remove`'s own rejection (which already computed the answer) rather than building
  a dependency graph this project does not otherwise need — so `--force` only ever skips a
  facts-confirmation, never overrides a dependency refusal, confirmed by a test where both
  conditions apply at once. `D-21` builds the confirmation mechanism itself: `Shell` holds
  `Optional<Supplier<Outcome>>`, resolved the same `SnippetBuffer`-pending-shape way a
  multi-line snippet already is — `"yes"`/`"y"` runs it, `"no"`/`"n"`/`/cancel` abandons it,
  anything else is refused with `continueBuffering`'s own wording, adapted. Built for `/drop`
  only; `US-29` is free to reuse it unchanged or not.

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
