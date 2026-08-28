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

`docs/tasks/M1/` holds per-story task plans — working material, not authority, and deletable
once the story ships. `us-07.adoc`, `us-08.adoc`, `us-16.adoc`, `us-20.adoc`, `us-21.adoc` and
`us-24.adoc` all shipped in full and are kept only for reference. The active plan is
[`docs/tasks/M1/milestone-working-memory.adoc`](docs/tasks/M1/milestone-working-memory.adoc):
the smallest set of stories that makes the shell usable end to end — insert a fact, fire the
rules, read a query's results. `US-25` (read results as a table) is the one story left in it —
`/query` (`US-24`) already renders a basic aligned table sufficient for its own scenarios;
`US-25` hardens it (wide-value truncation, `--wrap`/`--vertical`, the exact empty-result
wording, and a deterministic-ordering proof).

## Before touching the rule-base layer

Read constraints `C-1`–`C-11` in the design document first. Each was found by experiment,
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
  for it, unless `fireAllRules()` is called once, as a no-op, in between (`C-10`). Currently
  unreachable in production — nothing calls `fireAllRules()` yet — but `US-21` (`/fire`) must
  resolve it before a real user can trigger it.
- **A rule's non-default `agenda-group`/`ruleflow-group` crashes `fireAllRules()` outright,**
  not merely stays inert — added, as every rule is, after this project's one long-lived
  session already exists. No workaround found (`C-11`); `agenda-group` is unusable until
  `US-22` resolves it.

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
