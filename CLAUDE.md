# Working in this repository

## Required reading

Two documents govern this project. Read both before making a change; they are the
authority, not this file.

| Document | Authority |
| --- | --- |
| [`docs/constitution.adoc`](docs/constitution.adoc) | **How** work is done. 17 binding principles, a compliance checklist, and the amendment procedure. |
| [`docs/user-stories.adoc`](docs/user-stories.adoc) | **What** the shell does. Stories `US-01`–`US-36` with Gherkin acceptance criteria, plus open technical questions in Appendix C. |
| [`docs/solution-design.adoc`](docs/solution-design.adoc) | **How** it is built. Components, decisions `D-1`–`D-18`, and — most importantly — the constraints `C-1`–`C-11` that the Drools engine imposes and that were established by running it. |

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

**M1 (`docs/tasks/M1/`) is complete.** All five of
[`milestone-working-memory.adoc`](docs/tasks/M1/milestone-working-memory.adoc)'s stories,
`US-16` through `US-25`, shipped, and all seven findings in
[`milestone-review.adoc`](docs/tasks/M1/milestone-review.adoc) are fixed. `us-07.adoc`,
`us-08.adoc`, `us-16.adoc`, `us-20.adoc`, `us-21.adoc`, `us-24.adoc` and `us-25.adoc` are
kept only for reference.

**M2 is in progress.**
[`docs/tasks/M2/milestone-correcting-a-scenario.adoc`](docs/tasks/M2/milestone-correcting-a-scenario.adoc)
— `US-18` `/delete`, `US-17` `/update`, `US-14`'s type-redefinition retraction, `US-19`
pattern addressing — makes a session correctable, where M1 made it only buildable.

`US-18` (`/delete`) and `US-17` (`/update`) have both shipped:
[`docs/tasks/M2/us-18.adoc`](docs/tasks/M2/us-18.adoc),
[`docs/tasks/M2/us-17.adoc`](docs/tasks/M2/us-17.adoc). `FactHandleRegistry` gained its first
removal path (`release`/`releaseAll`) for `/delete`; `/update` needed no such path —
`KieSession.update` preserves handle identity — but added `FactCodec.fieldsEqual`, the no-op
comparison: field-by-field via `fieldsOf` for a declared type (whose generated class has no
meaningful `equals` of its own), `Object.equals` for anything else, since `FactCodec` has no
field-by-field access to a non-declared type's internals (a record's own generated `equals`
is used instead, not reimplemented). Only `US-14` and `US-19` remain in this milestone, and
both build on `US-18`'s retraction path. Before starting `US-14`, read the milestone plan's
own `<<p6-tension>>` section — it names an open design question (how a redeclaration's
retraction interacts with `P-6`) that must be decided before that story can be built, not
during it — and its `<<c13>>` measurement (a stale fact handle cannot be retracted, so the
redeclare-destroys-facts defect requires retracting *before* replacing the declared type, the
reverse of `solution-design.adoc`'s current written flow).

## Before touching the rule-base layer

Read constraints `C-1`–`C-12` in the design document first. Each was found by experiment,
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
- **A stale fact handle cannot be retracted.** After a `declare` is replaced, `delete(handle)`
  against a fact of that type returns normally and does nothing — the fact stays in
  `getFactCount()` and `getObjects()` for the life of the session. Retracting *before* the
  replace works. Measured 2026-08-29, not yet recorded in the design document; proposed as
  `C-13` and owned by `US-14`. This is live today: redeclaring a type with facts in working
  memory silently destroys them, and the shell reports success. See
  `docs/tasks/M2/milestone-correcting-a-scenario.adoc`.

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
