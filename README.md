# DRLShell

An interactive, stateful REPL for the Drools rule engine, in the spirit of `jshell` for Java.

Two documents govern the project:

| Document | Authority |
| --- | --- |
| [`docs/constitution.adoc`](docs/constitution.adoc) | How work is done — binding principles, compliance checklist, amendment procedure. |
| [`docs/stories/index.adoc`](docs/stories/index.adoc) | What the shell does — stories `US-01` … `US-53` with acceptance criteria. Source and tests cite these ids. |
| [`docs/solution-design.adoc`](docs/solution-design.adoc) | How it is built — components, key decisions, and the Drools constraints established by experiment. |

[`CLAUDE.md`](CLAUDE.md) points AI coding agents at both. This README explains how to
build and run; it decides nothing.

**Status:** project skeleton. The launcher, terminal and exit paths exist; snippet
compilation, working-memory commands and querying are not implemented yet.

## Requirements

- JDK 21 or newer
- Maven 3.9 or newer

Both are enforced by `maven-enforcer-plugin`, so a wrong toolchain fails the build
immediately rather than at some later, confusing point.

## Build and run

```bash
mvn verify                       # unit tests, package, acceptance tests
java -jar dist/target/drlshell.jar
```

`mvn test` runs the unit tests only. The Cucumber suite and the shaded-jar checks are
`*IT` classes and run under `mvn verify`, after the jar has been built.

## Layout

```
docs/constitution.adoc                  binding development principles
docs/stories/<release>/<epic>/          one file per story: specification and
                                        implementation notes, grouped by epic
docs/solution-design.adoc               architecture and design decisions (D-25: this layout)
CLAUDE.md                               agent entry point
pom.xml                                 reactor parent - versions, plugins, shared config
spi/                                    drlshell-spi: the engine abstraction (Engine,
                                        Primitive, the failure vocabulary) - no Drools/kie-api
engine/                                 drlshell-engine: RuleBase, LocalEngine, the DRL-
                                        facing memory/ package, and every engine
                                        characterization test
cli/                                    drlshell-cli: Shell, the commands, the renderers,
                                        the drivers, Outcome - and the acceptance suite
                                        (src/test/resources/features/, Cucumber runner)
dist/                                   drlshell-dist: the shaded, runnable jar
                                        (target/drlshell.jar) and ShadedJarIT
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

- **Shading.** `dist/target/drlshell.jar` is self-contained. `ServicesResourceTransformer`
  is load-bearing: `drools-wiring-static` and `drools-wiring-dynamic` each ship a
  `META-INF/services/org.drools.wiring.api.ComponentsSupplier`, and overwriting rather
  than merging them breaks the engine at runtime with no build-time symptom.
  `ShadedJarIT` asserts the merge survives.
- **Engine version reporting.** Taken from the `drools.versions.properties` resource, not
  from a package manifest: in a shaded jar every package resolves against the single
  merged manifest and would report the shell's own version.
- **Test terminals.** Surefire and failsafe set `org.jline.terminal.dumb=true`, so a test
  can never block waiting on a real TTY.
