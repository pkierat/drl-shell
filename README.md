# DRLShell

An interactive, stateful REPL for writing and running DRL rules on the Drools rule engine of
[Apache KIE (incubating)](https://kie.apache.org/), in the spirit of `jshell` for Java.

DRLShell is an independent project. It is not part of, affiliated with, or endorsed by the
Apache Software Foundation, the Apache KIE project, or the owners of the Drools name. See
[Trademarks](#trademarks).

Two documents govern the project:

| Document | Authority |
| --- | --- |
| [`docs/constitution.adoc`](docs/constitution.adoc) | How work is done — binding principles, compliance checklist, amendment procedure. |
| [`docs/stories/index.adoc`](docs/stories/index.adoc) | What the shell does — stories `US-01` … `US-71` with acceptance criteria. Each acceptance feature file names the story it transcribes. |
| [`docs/solution-design.adoc`](docs/solution-design.adoc) | How it is built — components, key decisions, and the Drools constraints established by experiment. |

[`CLAUDE.md`](CLAUDE.md) points AI coding agents at both. This README explains how to
build and run; it decides nothing.

**Status:** `1.4.0` is the current release, and every story in the index but one is implemented:
defining the rule base, working memory, querying, introspection and persistence, completion,
several sessions in one shell, the Maven plugin, and attaching to a rule engine running in another
JVM. That last one works through a generic JDI connector, built as its own jar by `drlshell-jdi`
and named at startup with `--connector-path`; `drlshell.jar` does not bundle it. The exception is
`US-69`, narrowing a listing by a constraint before it is read, which is written down and not built.

## Requirements

- JDK 21 or newer
- Apache Maven 3.9 or newer

Both are enforced by `maven-enforcer-plugin`, so a wrong toolchain fails the build
immediately rather than at some later, confusing point.

## Build and run

```bash
mvn verify                       # unit tests, package, acceptance tests
java -jar drlshell-dist/target/drlshell.jar
```

`mvn test` runs the unit tests only. The Cucumber suite and the shaded-jar checks are
`*IT` classes and run under `mvn verify`, after the jar has been built.

## Run it on a Maven project

The `drlshell-maven-plugin` module starts the shell from inside a Maven project, with that
project's compiled classes and dependencies already on the session classpath, so a rule can name
the project's own types without a hand-assembled `--classpath`.

```bash
mvn compile drlshell:run
```

The goal does **not** compile the project. Put `compile` (or `test-compile`, for the test scope)
in the same run. On a project that has sources and no output directory the goal fails before any
shell starts, names the missing directory, and prints the command to run instead.

The plugin is not published anywhere by this repository. Where Maven can resolve it, a project
that does not declare it is run by full coordinates, with the version of this repository's root
`pom.xml` (`1.4.0` at the time of writing):

```bash
mvn compile dev.kierat:drlshell-maven-plugin:1.4.0:run
```

Declaring it in the project's `pom.xml` makes the short `drlshell:run` form work, and is the
place to put a `<load>` list:

```xml
<plugin>
  <groupId>dev.kierat</groupId>
  <artifactId>drlshell-maven-plugin</artifactId>
  <version>1.4.0</version>
  <configuration>
    <load>
      <param>src/main/resources/rules/types.drl</param>
      <param>src/main/resources/rules/pricing.drl</param>
    </load>
  </configuration>
</plugin>
```

| Option | Property | Effect |
| --- | --- | --- |
| scope | `-Ddrlshell.scope=runtime` (default) or `test` | Which of the project's classpaths the shell gets. `test` adds the test output directory and test-scope dependencies; use `mvn test-compile drlshell:run -Ddrlshell.scope=test`. Any other value fails the build, naming it. |
| load | `-Ddrlshell.load=a.drl,b.drl` | DRL files loaded after the classpath is in place, in the order given, so a later file may use what an earlier one declares. A relative path is relative to the project's base directory, not to where Maven was started. A file that cannot be opened or does not compile stops the shell before its prompt and fails the build. |

What the goal does, case by case:

- **The classpath is the project's own,** in Maven's order, output directory first. The one
  exception is an entry that is not on disk: an output directory the project has no sources for
  (a project with no tests, under `scope=test`) is left out, and the goal says so.
- **No terminal.** When Maven has no console, the goal says so before starting the shell: the
  shell will read standard input as a script and exit when it ends. A script piped to Maven runs;
  standard input already at end-of-file ends the shell at once.
- **A different Drools.** When the project's `drools-core` (or, without it, `kie-api`) is a
  different version from the Drools the shell carries, the goal warns, naming both. The shell's own
  Drools is the one in effect, and the shell starts anyway. Nothing is removed from the classpath.
- **Ctrl-C** behaves as in the standalone shell: it interrupts a runaway `/fire` or answers
  `Nothing to cancel.`, and Maven keeps running. While the shell lives, Maven's own JVM ignores
  Ctrl-C. If Maven itself is terminated, it stops the shell too.
- **Exit status is the build's result.** `/exit` ends the build successfully; a non-zero exit of
  the shell fails it, naming the status.

### Limits

- **`mvnd` is not supported, and the goal hangs under it.** The shell reads the daemon's standard
  input, not the client's, and waits forever. Measured once with `mvnd` 1.0.6; the goal does not
  yet detect a daemon. Use plain `mvn`.
- **IDE Maven runners are unmeasured.** They are likely to give the build no terminal, which the
  goal reports as above.
- **With `-pl` on one module of a reactor, sibling modules come from the local repository** and
  may be stale. Add `-am`, or build the siblings first.
- **The shell runs on the JVM Maven runs on.** Maven Toolchains are not consulted.
- **The plugin has not been run on Windows.** The classpath is joined with the platform's path
  separator (`;` there), which is what the shell splits `--classpath` on.
- **Rule files are loaded by name, never discovered.** `kmodule.xml` and the `.drl` files under
  `src/main/resources` are not read unless named.
- **A project class is named by its simple name once it is imported,** or once a loaded file's
  `package` line has imported its package: `/insert new Order(...)`, or `/insert Order(total = 900)`
  for a class with a public no-argument constructor and setters.

The plugin never compiles against the shell: it carries the shell's jar and starts it as a child
process (`D-34` in `docs/solution-design.adoc`).

## Layout

```
docs/constitution.adoc                  binding development principles
docs/stories/<release>/<epic>/          one file per story: specification and
                                        implementation notes, grouped by epic
docs/solution-design.adoc               architecture and design decisions (D-25: this layout;
                                        D-34: the Maven plugin module)
CLAUDE.md                               agent entry point
pom.xml                                 reactor parent - versions, plugins, shared config
drlshell-spi/                           the engine abstraction (Engine, Primitive, the
                                        failure vocabulary) - no Drools/kie-api
drlshell-engine/                        RuleBase, LocalEngine, the DRL-facing memory/
                                        package, and every engine characterization test
drlshell-cli/                           Shell, the commands, the renderers, the drivers,
                                        Outcome - and the acceptance suite
                                        (src/test/resources/features/, Cucumber runner)
drlshell-dist/                          the shaded, runnable jar (target/drlshell.jar)
                                        and ShadedJarIT
drlshell-maven-plugin/                  the drlshell:run goal: forks the dist jar on a
                                        project's classpath; integration tests run a real mvn
```

## Rule engine dependency

The engine is contributed by a Maven profile, because the two candidate compilation
strategies (`docs/stories/index.adoc`, Appendix C.2) cannot both be on the classpath:

| Profile | Activation | Engine |
| --- | --- | --- |
| `classic-engine` | default | `drools-engine-classic` — parses DRL and builds a `KieBase` at runtime |
| `executable-model` | `-Pexecutable-model` | `drools-engine` — generates an executable model |

Classic is the default because a REPL compiles every snippet at runtime, which is what
that runtime is for. Activating `executable-model` deactivates `classic-engine`, so the
swap is clean:

```bash
mvn -Pexecutable-model verify
```

## Notes on the build

- **Shading.** `drlshell-dist/target/drlshell.jar` is self-contained. `ServicesResourceTransformer`
  is load-bearing: `drools-wiring-static` and `drools-wiring-dynamic` each ship a
  `META-INF/services/org.drools.wiring.api.ComponentsSupplier`, and overwriting rather
  than merging them breaks the engine at runtime with no build-time symptom.
  `ShadedJarIT` asserts the merge survives.
- **Licences in the jar.** `META-INF/LICENSE` is this repository's own, and `META-INF/NOTICE`
  opens with this repository's notice, followed by the bundled libraries' notices.
  `META-INF/THIRD-PARTY.txt` lists every bundled library with its version and licence, generated
  from their poms by `license-maven-plugin`. The full text of each licence other than Apache-2.0
  is in `META-INF/third-party-licenses/`, one file per groupId. A new dependency under a new
  licence fails `ShadedJarIT` until its text is added there.
- **Engine version reporting.** Taken from the `drools.versions.properties` resource, not
  from a package manifest: in a shaded jar every package resolves against the single
  merged manifest and would report the shell's own version.
- **Test terminals.** Surefire and failsafe set `org.jline.terminal.dumb=true`, so a test
  can never block waiting on a real TTY.

## License

DRLShell is licensed under the [Apache License, Version 2.0](LICENSE). See [`NOTICE`](NOTICE).

## Trademarks

DRLShell's name and avatar are its own. It uses other projects' names only to say what it works
with, and it does not use their logos.

Apache®, Apache KIE and Apache Maven are trademarks or registered trademarks of the Apache Software
Foundation in the United States and/or other countries. Drools is a trademark of its respective
owner. Java is a registered trademark of Oracle and/or its affiliates. Other names may be
trademarks of their respective owners. No endorsement by any of them is implied by the use of
these names.
