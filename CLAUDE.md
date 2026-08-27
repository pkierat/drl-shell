# Working in this repository

## Required reading

Two documents govern this project. Read both before making a change; they are the
authority, not this file.

| Document | Authority |
| --- | --- |
| [`docs/constitution.adoc`](docs/constitution.adoc) | **How** work is done. 17 binding principles, a compliance checklist, and the amendment procedure. |
| [`docs/user-stories.adoc`](docs/user-stories.adoc) | **What** the shell does. Stories `US-01`–`US-36` with Gherkin acceptance criteria, plus open technical questions in Appendix C. |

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
