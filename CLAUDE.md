# Working in this repository

## Required reading

Two documents govern this project. Read both before making a change; they are the
authority, not this file.

| Document | Authority |
| --- | --- |
| [`docs/constitution.adoc`](docs/constitution.adoc) | **How** work is done. 17 binding principles, a compliance checklist, and the amendment procedure. |
| [`docs/user-stories.adoc`](docs/user-stories.adoc) | **What** the shell does. Stories `US-01`–`US-36` with Gherkin acceptance criteria, plus open technical questions in Appendix C. |
| [`docs/solution-design.adoc`](docs/solution-design.adoc) | **How** it is built. Components, decisions `D-1`–`D-22`, and — most importantly — the constraints `C-1`–`C-21` that the Drools engine imposes and that were established by running it. |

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

**M3 (`docs/tasks/M3/`) is complete.** All five of
[`milestone-knowing-the-session.adoc`](docs/tasks/M3/milestone-knowing-the-session.adoc)'s
stories — `US-05` `/help`, `US-26` `/list`, `US-28` `/rules`+`/types`, `US-27` `/drop`, `US-29`
`/save` — have shipped, making a session legible where M1 made it buildable and M2 made it
correctable, and both findings in
[`milestone-review.adoc`](docs/tasks/M3/milestone-review.adoc) are fixed. `us-05.adoc`,
`us-26.adoc`, `us-28.adoc`, `us-27.adoc` and `us-29.adoc` are kept only for reference. The
next milestone is under way below.

**M4 (`docs/tasks/M4/`) is complete, released as `0.4.0`.** All of
[`milestone-a-replaceable-session.adoc`](docs/tasks/M4/milestone-a-replaceable-session.adoc)'s
scope — `US-04` `/classpath`, `US-06` `import`, the session-supplier indirection, `US-03`
`/reset` and the bounded retirement of `US-14`'s standing `P-6` deviation (design Open Question
12) — has shipped, making a session that was legible after M3 also *replaceable*: its classpath
extendable, its imports real, and its worst mistakes recoverable with `/reset` rather than a
restart. The milestone's measurements correct `C-1` — read that section before assuming an
import behaves like a global. Both findings in
[`milestone-review.adoc`](docs/tasks/M4/milestone-review.adoc) are fixed — unlike M1–M3's own
reviews, neither was a behavioural gap: both were `solution-design.adoc` itself lagging what the
milestone had already built, one section still naming a refusal wording `US-03` had already
retired, the other a revision-history entry never updated once the spike it described had
shipped. `us-03.adoc`, `us-04.adoc`, `us-06.adoc`, `session-supplier-indirection.adoc` and
`open-question-12.adoc` are kept only for reference; the load-bearing detail below is what
carries forward.

**`US-04` is done** ([`us-04.adoc`](docs/tasks/M4/us-04.adoc)). `/classpath` and
`/classpath add <path>` ship, `C-17`'s classloader split is fixed, and `SessionClassLoader`
exists at last. Two things to know before touching it:

* **An append is irreversible, so `/classpath add` never appends first.** It builds the whole
  current snippet set against a throwaway classloader carrying the candidate entry
  (`RuleBase.probeWith`) and appends only if that build is clean; a breaking entry is named,
  by snippet id, and refused. That is `C-18`, and the only ordering that keeps `P-6` for an
  operation that cannot be undone. The two designs *not* chosen, and why, are in `us-04.adoc`.
* **The refusal now says "`/reset`", not "restart the shell"** — sharpened when `US-03` shipped,
  per `P-11`'s "a command surface is a contract". `/reset` genuinely is the escape hatch: the
  poisoning is carried by the *definitions* that collide with the new entry, not by the entry
  itself, so a `/reset` (which discards every snippet but preserves the classpath) followed by
  the same `/classpath add` has nothing left to collide with — measured in `us-03.adoc`.

**`US-06` is done** ([`us-06.adoc`](docs/tasks/M4/us-06.adoc)). `import com.acme.Order` and
`import static java.lang.Math.max` ship, with or without the trailing `;`. Three things to know:

* **A simple name can be bound by an import only once per session** (`C-20`). The binding
  outlives the resource: replacing the import does not rebind it, and neither does dropping it,
  though dropping does stop the name resolving. The engine accepts the second import *silently*
  and then blames whichever rule first uses the name. `Shell.submitImport` therefore refuses the
  rebinding up front — the one place this project pre-empts the compiler rather than deferring
  to it (`D-6`), stated in `US-14`'s own amendment note.
* **`C-1` can only be measured through a live container.** A cold `buildAll()` resolves a
  sibling global and fires — both halves green, which looks like a refutation and is not.
  `ImportContractTest` keeps the control beside the real pair so nobody deletes the preamble on
  the strength of it.
* **An imported type resolves through the *session* classloader (`D-11`), never the
  declared-type one (`D-15`).** `/types` got this wrong first: with no declared type in the
  session, `D-15`'s supplier falls back to a classloader that cannot see the session classpath,
  and every imported type listed no fields.

**The session-supplier indirection is done**
([`session-supplier-indirection.adoc`](docs/tasks/M4/session-supplier-indirection.adoc)) — `D-22`,
the refactor three milestones deferred work on. No behaviour changed. Three things to know:

* **Never hold a `RuleBase` or a `KieSession`; take a `Supplier` of one.** `Shell.ruleBase` is
  the single replaceable holder, built only by `Shell.newRuleBase()` — which is also the only
  place a rule base's per-instance configuration (`importsInForce`) lives, so a replacement
  cannot silently lose it. Ten constructor arguments across eight command classes are suppliers
  now; a new command that takes a value reintroduces the whole problem and no test will notice
  except `ShellTest.SessionSupplierIndirection`.
* **A bound method reference is a captured value wearing a `Supplier`'s clothes.** The three
  collaborators that already took suppliers — `FactCodec`, `RuleBaseInspector`, `TypesCommand` —
  were all wired `ruleBase::factType`-style and were every bit as stale as the outright values.
  `() -> ruleBase().factType(name)`, always. And they fail *quieter* than a stale session does:
  the first symptom is `unknown type 'X'`, not an exception.
* **A swap makes commands reach the new rule base and nothing else.** `FactHandleRegistry` and
  `SnippetStore` still describe the discarded session — `$1` reads as null and *throws a raw
  `NullPointerException` out of `drools-core`* if deleted (`C-21`), unless the swap's caller
  clears both, which is exactly what `US-03` does. `Shell.replaceRuleBase()` was a
  package-private test seam until `US-03` promoted it into `/reset`'s own swap primitive; it is
  no longer test-only, but still repairs neither store on its own — `Shell.resetSession()`,
  its one production caller, does that.

**A fact id can outlive its fact, and every caller must assume it.** `FactHandleRegistry.reconcile`
adds and never removes, and a rule's own consequence can `delete($p)` without going through this
shell — so `$n` can map to a handle `KieSession.getObject` answers `null` for. `/facts` always
checked; `/update` and `/delete` did not, and threw a raw `NullPointerException` that escaped
`Shell.execute` and *terminated the shell*, taking every definition and surviving fact with it.
`/delete --all` had the same root cause twice over: it counted registry entries, so it
over-reported a retracted fact and silently skipped one a consequence had inserted. All fixed
(found while driving the shaded jar for `D-22`); no story needed amending, because `US-17`'s
"unknown *or has been retracted*" and `US-18`'s "an id *that is not live*" had specified it all
along — only the never-assigned half had ever been tested. **A new command that dereferences a
resolved handle must treat `null` as "not live", and one that reports on working memory must ask
the session, not the registry.**

**`US-03` is done** ([`us-03.adoc`](docs/tasks/M4/us-03.adoc)). `/reset` and `/reset --facts`
ship — the first user-visible consumer of the indirection, and the promotion of
`Shell.replaceRuleBase()` from test seam to production primitive. Three things to know:

* **A full `/reset` preserves the session classpath by *replaying* it, not by keeping the old
  classloader.** `replaceRuleBase()` reads `ruleBase.classLoader().entries()` before building
  the fresh `RuleBase`, then appends each onto the new classloader — a classloader itself
  cannot be handed to a second `RuleBase`. Measured: a poisoning entry (`C-18`) replayed this
  way still poisons the fresh rule base identically, which is correct, not a bug — the
  poisoning is carried by the classpath entry, and the story never promised to un-poison it,
  only to preserve it. What `/reset` actually fixes is the *build queue*: with every snippet
  discarded, there is nothing left for a preserved poisoning entry to collide with.
* **`Shell.resetSession()` is what closes `C-21`, not the swap itself.** `replaceRuleBase()`
  still leaves `FactHandleRegistry` and `SnippetStore` describing the discarded session, exactly
  as `D-22`'s own Javadoc always said it would; `resetSession()` — `/reset`'s own handler —
  calls both stores' new `reset()` methods immediately after. Neither reuses `releaseAll()`/
  `drop()`, which deliberately keep their id sequences monotonic; `/reset`'s own "ids restart at
  `$1`" needs the opposite, so it is a distinct method on each store, not a flag.
* **`/reset --facts` never touches `RuleBase` at all.** It snapshots `session().getFactHandles()`
  into a plain list (deleting while iterating the session's own live collection is not safe),
  deletes each, then resets only `FactHandleRegistry`. Cheaper than a full reset and immune to
  `C-14`'s "a redefinition regenerates every declared type's class", because nothing is
  resubmitted — a declared type's `Class` identity is unchanged across the call.

**Open Question 12's bounded half is done**
([`open-question-12.adoc`](docs/tasks/M4/open-question-12.adoc)) — the milestone's last item,
retiring `US-14`'s standing `P-6` deviation. `US-14`'s own story text was already amended before
this landed (its "Amendment" `NOTE` block predates this work); what shipped is the code and
tests to match. Two things to know:

* **A broken redefinition now costs nothing.** `RuleBase.probeReplacement` builds the
  redeclaration into a second, throwaway `KieFileSystem` — no `KieContainer`, nothing promoted —
  and `Shell.submitDeclaration` calls it *before* `C-13`'s forced retraction, not after. A
  rejected probe returns the ordinary `Outcome.Rejected` with nothing touched; `checkExtendsClause`
  runs inside the probe too, or a broken `extends` clause throws a raw `NullPointerException`
  there just as it would on the live path (`C-7`, measured building this). `Outcome
  .TypeRedefinitionFailed` survives, narrowed: reachable only when the candidate agrees but the
  live build does not.
* **That disagreement was measured, not found.** No trigger was reproduced for a plain
  `declare` with today's construct set — the one confirmed phase-1-vs-phase-2 gap (`C-5`, a
  global visible to the package but not its own resource) needs two resources added to a live
  container at different times, which a single content-overlay redefinition never does. `US-14`'s
  own stated honesty requirement — *"a test must prove the two builds agree"* — is met by
  `RuleBaseTest.RedefinitionProbe` instead of a forced counter-example; `redefine-fact-type
  .feature` says why "The two builds disagree" is not independently transcribed, in its own
  header comment, rather than silently dropping the scenario `US-14`'s text still specifies.

**M5 (`docs/tasks/M5/`) is complete, released as `0.5.0`.**
[`milestone-a-complete-rule-language.adoc`](docs/tasks/M5/milestone-a-complete-rule-language.adoc)
took Epic B's last three constructs — `US-09` functions and `/eval`, `US-10`/`US-23` named
queries, `US-11` globals — plus `US-11a` `/set`, all now shipped, closing Epic B and deleting
`Shell.submit`'s `default -> "... is not supported yet"` branch outright rather than merely
narrowing it. Its measurements were run before it was written; read them before assuming a
construct behaves like its neighbour, because **the three do not**:

* **A `function` crosses resources like an `import`; a `global` does not (`C-1`).** Measured
  with controls in four positions. But a function body *cannot reference a global at all* —
  with or without a preamble copy — so `D-3`'s "rule, query and function resources carry a
  preamble" narrows: function resources are excluded from invalidation, joining `D-13`'s
  declare exclusion for a different reason (pointless, not destructive). A **query** resource
  *does* need its preamble copy, control-verified, and `Shell.submitQuery` (`US-10`, done)
  already gives it `rulePreamble()` — the same value a rule gets, currently empty until `US-11`
  builds invalidation.
* **Two `global` declarations of one name with conflicting types are accepted silently and the
  last one wins** — rules compiled against the earlier type still compile, then fail at fire
  time with a null global. That is `C-20`'s shape, but the contrast matters: unlike an import,
  a global binding is *not* sticky, so dropping and re-declaring one genuinely works. Not yet
  guarded against in code — `US-11`'s own task.
* **A DRL function is unreachable from MVEL**, which is what Appendix C item 6 and Open Question
  6 both assumed for `/eval`. `KiePackage.getFunctionNames()` reports it while no class exists to
  load. `/eval` is therefore `D-10`'s transient query, not an MVEL call — built and working,
  including the `from`-flattens-collections and `from`-rejects-void traps and the
  `singletonList` wrapper that closes both.
* **Preamble invalidation re-fires, confirmed at three sizes** (20 rewritten rules → 20
  re-fires), and it is the *rewrite* that costs, not the rebuild: replacing a function resource
  triggers the same full rebuild and re-fires nothing (measured in `FunctionContractTest`).
  M4's finding stands, and the bill belongs to `US-11` alone now that functions are confirmed
  exempt.

**`US-09` is done** ([`us-09.adoc`](docs/tasks/M5/us-09.adoc)). `function ... { }` and
`/eval <expression>` ship. Three things to know before touching either again:

* **A function is the cheapest construct this shell installs, cheaper even than an import.**
  `Shell.submitFunction` carries no preamble beyond the package line (`declarePreamble()`,
  reused as-is) and, as shipped, primed *never* — verified directly that adding a function
  resource with an unfired fact present and a matching rule already installed does not
  retrigger `C-10`, because a function introduces no new left-hand side for a fact to be
  matched against. (Since M11's `U1` the distinction no longer exists in code: `RuleBase`
  flushes before every install regardless. The measurement stands; the special case is gone.)
  **`US-10` confirmed the prediction the other way**: a named query *does*
  add a left-hand side, and needed the opposite fix.
* **Redefining a function does not retroactively re-fire, and the story was wrong until it was
  amended.** `docs/user-stories.adoc`'s original "Redefine a function" scenario said rules
  calling it "use the new behaviour on the next `/fire`" with no qualification — measured
  false: a fact already matched and fired over stays fired-over; only a fact matched for the
  first time after the redefinition sees the new body. Split into two scenarios so `P-2` had
  something unambiguous to fail against. The general lesson: a redefinition's blast radius on
  an *already-fired* fact is never safe to assume from a construct's own "safe to redefine"
  measurement — the two are different claims, confirmed different here.
* **`/eval` reuses `QueryRunner`'s `D-10` machinery a second time, not MVEL** — `Open Question
  6` assumed MVEL and was wrong: no loadable class exists for a DRL function, even though
  `KiePackage.getFunctionNames()` reports it by name. `QueryRunner.evaluate` wraps the
  expression in `java.util.Collections.singletonList((Object) (...))` rather than a bare
  `from (...)`, closing two traps a bare `from` has: a returned collection flattening into one
  row per element, and a `void`-returning call being rejected at build time. The one residual,
  stated rather than hidden: a genuine `null` result and a `void` call both report no value —
  `/eval` cannot tell them apart, and neither can any caller of `QueryRunner.evaluate`.
  `FactCodec.renderAny` — the same declared-type-or-plain-value rendering rule `/query`'s
  bound cells already needed — was extracted on this, its second real caller; `QueryCommand
  .renderCell` is now a one-line delegate to it.

**`US-10` is done** ([`us-10.adoc`](docs/tasks/M5/us-10.adoc)). `query "name"(args) ... end`
ships — compiles, confirms, redefines, and is visible to `/rules`/`/list`/`/save`/`/drop`, all
free (kind-agnostic infrastructure, confirmed by driving the built jar, not assumed). Three
things to know:

* **`C-10` reaches a named query's own installation, and it is worse there than in the ad-hoc
  case.** `US-24`'s own finding (`QueryRunner` primes before installing its synthetic,
  throwaway query) does not cover `Shell.submitQuery`, a second, genuinely different real
  caller that installs a permanent, user-named resource. Measured directly: without priming,
  a fact inserted but never fired over is reported *twice* in the query's own
  `getQueryResults` — visible on the very first read, before any rule is even involved — and a
  rule added afterward matching the same fact then double-fires too. `Shell.submitQuery` primed
  unconditionally before every build, `submitRule`'s own placement; since M11's `U1` the flush
  lives in `RuleBase.install` and no `submit*` method mentions priming at all.
  **The general lesson, stated plainly because two stories in a row turned on it:** whether a
  new construct needs `C-10`'s priming is not inferable from a neighbouring construct's own
  answer — `US-09`'s function needed none, `US-10`'s query needed it unconditionally, and both
  were confirmed by installing a real caller and reading the fired/row count, never by
  reasoning from the DRL construct's category (both are "things you can add to a `KieBase`",
  and that similarity predicted nothing here).
* **A query's confirmation is not the `name: type` shape `US-09` established for a function.**
  The story's own transcript is `Defined query "adults"(int minAge)  [snippet 5]` — quoted
  name (like `RULE`), raw `type name` parameter order, no colons. Same `Outcome.FieldSpec`
  data as a function's, rendered by a second helper (`TextRenderer.queryParameterList`)
  reversing the pairing — a reminder that two constructs sharing a data shape do not have to
  share a rendering, and the story's own literal transcript is the authority to check against,
  not an existing sibling's convention.
* **A query needs the *rule* preamble (`rulePreamble()`), not the package-line-only one a
  function gets.** Measured with a control: a query referencing a global compiles only with
  the active-globals copy in its own resource. `C-1` reaches queries exactly as it reaches
  rules — the split that matters is `declare`/`function` (can never see a global) versus
  `rule`/`query` (need their own copy), not "constructs with a left-hand side" versus
  "constructs without one," which is a different, coincidentally-overlapping split.

**`US-23` is done** ([`us-23.adoc`](docs/tasks/M5/us-23.adoc)). `/query adults(18)`, `/query
name`, `/query name()` and output holes (`?out`, `_`) all ship, closing the milestone's own
worst-transcribed defect: `/query adults(18)` used to be read as an ad-hoc pattern and refused
with `Unable to resolve ObjectType 'adults'`, blaming the query's own name for not being a fact
type. Three things to know:

* **A named invocation never touches the `KieFileSystem` at all — cheaper than `/eval` and the
  ad-hoc `/query` path both, and it is the reason neither `C-10` priming nor a rollback path is
  needed here.** `QueryRunner.runNamed` calls `session.getQueryResults(name, args...)` directly
  against the query snippet's own already-installed resource; `Shell.submitQuery` (`US-10`) is
  what primes and installs, once, at *definition* time. Confirmed with a control: a named
  query's own resource set is asserted unchanged before and after a call.
* **A bound (non-hole) parameter is real and readable, but is not a result column — the whole
  of "one column per bound declaration."** Measured directly: `getQueryResults("between",
  Variable.v, "Bob")` against `query "between"(int lo, String label) $p : Person(age == lo,
  name == label) end` returns one row with `lo`'s own matched value, genuine, not `null` and
  not the literal `Variable.v`; the identical call with a concrete `40` in `lo`'s place still
  lets `row.get("lo")` read `40` back — noise, not absence. Column *order* comes from a second,
  purely structural `drools-drl-parser` scan of the query's own LHS text (`QueryRunner
  .lhsBoundIdentifiers`, sibling to the ad-hoc path's own `rewrite`) — never from `QueryResults
  .getIdentifiers()`, whose order `US-10`'s own measurement already found is not declaration
  order.
* **A wrong-typed argument is silent with no matching fact live, and throws only once the
  constraint is actually evaluated against one — a trap for whoever "fixes" this by testing the
  empty-session case first.** `getQueryResults("adults", "eighteen")` against `query
  "adults"(int minAge) $p : Person(age >= minAge) end` returns zero rows, no exception, with no
  `Person` present; insert one and fire, and the identical call throws `org.drools.mvel
  .ConstraintEvaluationException`, naming the constraint text and an internal resource path a
  user never wrote. `QueryRunner.runNamed` does not pre-validate an argument's type against the
  declared parameter type — deliberately: the engine's own evaluation is what MVEL's value has
  to agree with regardless, so a second, independently-maintained type checker would only ever
  re-derive what this one call already decides. It maps the thrown exception to a rejection
  naming the expected signature instead. Wrong *arity*, by contrast, is checked up front, before
  evaluating any argument — cheaper, and the engine's own message for that shape names neither
  the parameter names nor their types.

**`US-11` is done** ([`us-11.adoc`](docs/tasks/M5/us-11.adoc)) — the milestone's hard story, the
only one of the four construct stories that touches `D-3`'s preamble-invalidation mechanism.
`global <type> <name>`, `/global <name> = <expr>` and `/globals` all ship, and `Shell.submit`'s
`default -> "... is not supported yet"` branch is **gone**: every `SnippetKind` has had a case
since this landed, and the `switch` is exhaustive over the enum (`P-12`). Four things to know:

* **A global redefinition that would break a dependent rule is refused *before* the global's
  own resource changes live — a third instance of the "probe before mutating" discipline `C-18`
  and Open Question 12 already established, now generalized to several resources at once**
  (`RuleBase.probeMultiReplacement`). Measured directly, and not in the milestone plan itself:
  redefining `global java.util.List auditLog` to `java.lang.String` while a rule calls
  `auditLog.add(...)` is `Rejected`, cleanly, as soon as the *dependent rule's own rewrite*
  is attempted — but a naive design that replaced the global live *first*, then rewrote
  dependents one at a time, would leave that one rule's resource permanently stale on exactly
  this failure, reintroducing the "two live resources, conflicting declarations" hazard the
  redefine-by-name discipline was supposed to close, through the failure path instead of the
  happy one. The whole batch — the global's own new/changed resource, plus every active rule
  and query rewritten under the new preamble — is probed as one candidate overlay first;
  nothing commits until that probe is clean.
* **The milestone plan's own predicted "rejection variant for a global type conflict" turned
  out unneeded.** The existing `Outcome.Rejected`/`Diagnostic` shape already covers it, once
  `DiagnosticMapper` can locate a failure in a snippet *other* than the one just submitted —
  `mapAgainstSnippet`, handed the currently-active snippet directly rather than deriving one
  from the failure's own path (a rejected batch's candidate paths are never installed, so
  `ResourceNamer.idFor` plus a `SnippetStore` lookup would find nothing).
* **The silent "two live conflicting globals" hazard `<<globals-hazards>>` measured is closed
  by construction, the identical fix `US-09` already applied for the duplicate-function
  diagnostic:** `Shell.submitGlobal` always redefines by name (`snippetStore.activeByName` +
  `RuleBase.replace`), so two live resources never simultaneously declare the same global name
  through the real shell. The raw hazard, reproduced directly against `RuleBase` with nothing
  to prevent it, is pinned by `GlobalContractTest` (added concluding this milestone —
  `ImportContractTest`'s own discipline, applied to globals); that it is unreachable through
  the real shell is proven separately by `ShellTest`'s own `Globals` class.
* **The consumed-activation note on a thrown consequence is general, not global-specific** —
  measured directly: the activation for a fact is discarded on *any* thrown consequence,
  whether or not a null global was the cause. `TextRenderer.fireFailed` states it
  unconditionally rather than sniffing the exception's own text, closing the milestone plan's
  own `<<unassigned>>` finding (an author who fixes exactly what the error told them to fix and
  fires again must not see a bare, unexplained `0`).
* **Hazard 3 (an unassigned global in a *constraint*) does not have the single shape the
  milestone plan's own first pass assumed, and the gap was a real, uncaught crash, not a
  documentation lag.** The plan's own table paired "consequence throws" with "constraint fails
  silently", as if which half of the rule decided the behaviour. It is not what decides it —
  *whether a method is invoked on the possibly-null global* is. A constraint calling a method
  on it (`auditLog.size()`) throws `org.drools.mvel.ConstraintEvaluationException`, unrelated to
  `ConsequenceException` and carrying no `getRule()`; only a direct null comparison
  (`auditLog != null`) is genuinely silent. `AgendaInspector.fire` caught only
  `ConsequenceException`, so the first shape escaped it, `FireCommand`, and `Shell.execute`
  entirely — reproduced with a real `Shell` (not just `RuleBase`) before being trusted as real,
  and confirmed to end the process, the same class of raw uncaught exception `C-21`'s own
  discovery once described. Fixed by catching `ConstraintEvaluationException` alongside
  `ConsequenceException`, reported through the same `Outcome.FireFailed`; `drools-mvel` is now
  an explicit top-level `pom.xml` dependency for the same reason `drools-drl-parser`/
  `drools-base` already are, rather than arriving transitively under one profile only.

**`US-11a` is done** ([`us-11a.adoc`](docs/tasks/M5/us-11a.adoc)) — the milestone's last and
smallest story, and the only one that touches neither a rule, a query, a function nor a global.
`/set` and `/set <name> <value>` ship, `D-18`'s shell-side settings materialised at last as
`Settings`. Two things to know:

* **A setting survives `/reset` because nothing reaches it, not because anything guards it.**
  `Settings` sits on `Shell` alongside `snippetStore`/`factHandleRegistry`, and
  `replaceRuleBase()`/`resetSession()` were not touched by this story at all — both already
  addressed exactly three things (`ruleBase`, `snippetStore`, `factHandleRegistry`, per `D-22`'s
  own accounting) and a fourth field neither mentions survives every swap by construction. The
  story's own third scenario — a changed `table.max-width` outliving a `/reset` that erases a
  global in the same session — is `ShellTest`'s own proof, and needed both `/reset` (`US-03`,
  M4) and a global (`US-11`, this milestone) to exist before it was even testable.
* **"Takes effect immediately" was a wiring problem, not a design one.** `InteractiveDriver`
  used to freeze a `TextRenderer.Options` — `table.max-width` included — into a field at
  construction, before the read loop ever started; a `/set` typed mid-session had no way to
  reach a value already copied two layers up. It now holds only the two things that genuinely
  never change for a session's lifetime (`colorEnabled`, `quiet`) and rebuilds `Options` fresh
  on every rendered line, reading `Shell.tableMaxWidth()` each time — `D-22`'s "read through,
  never capture" discipline, already established for `RuleBase`, applied here to a plain `int`
  instead of an object. `DrlShell.call()` primes the initial value from the real terminal
  through a dedicated seam (`Shell.primeTableMaxWidth`) that bypasses `/set`'s own `Outcome`
  plumbing, since nothing was typed for it to report.

`us-09.adoc`, `us-10.adoc`, `us-23.adoc`, `us-11.adoc` and `us-11a.adoc` are kept only for
reference, and all seven findings in
[`milestone-review.adoc`](docs/tasks/M5/milestone-review.adoc) are fixed — one a real code
defect (`AgendaInspector.fire` did not catch `org.drools.mvel.ConstraintEvaluationException`, so
an unassigned global referenced via a method call in a rule's *constraint* could crash `/fire`
outright rather than fail the way `US-11`'s own hazard table predicted; see that story's section
above for the fix), the other six `solution-design.adoc`/`docs/user-stories.adoc`/`CLAUDE.md`
prose that had stopped being updated partway through the milestone — `US-09`'s own commit
correctly amended `D-3`, `D-13`, `C-1` and Open Question 6, but `US-10`'s and `US-23`'s commits
changed no design prose at all despite the milestone plan assigning each one items to add. All
now added; see the review for the full list.

**M6 (`docs/tasks/M6/`) is complete, released as `0.6.0`.**
[`milestone-a-reproducible-session.adoc`](docs/tasks/M6/milestone-a-reproducible-session.adoc)
took `US-30` `/open`, `US-35` `-f`/piped scripts and `US-32`'s `--drl`/`--classpath` startup
options — deferred three times since M3, each time correctly, and each time the milestone plan
named a defect that got worse while it waited: `drlshell -f scenario.dsh` **hung forever**
(`P-9`, this project's own "script mode must not block on a terminal that is not there",
violated outright, before this milestone). Measured directly against the shipped `0.5.0` jar
before any code, not inferred — see that plan's own `<<measurements>>`. Both findings in
[`milestone-review.adoc`](docs/tasks/M6/milestone-review.adoc) are fixed — the first genuine
code defect (not merely stale prose) any of this milestone's own three story commits left
behind: `InteractiveDriver` stripped a typed line's leading indentation before ever handing it
to `Shell.execute`, silently breaking `/list <id>`'s and `/save`'s "verbatim" promise for any
interactively-typed, indented definition — a defect the milestone plan's own `<<m-content>>`
measurement had already found and explicitly left for `US-30` to "fix or state" (`<<p1-note>>`),
and which neither `US-30` nor `US-35` did either. `us-30.adoc`, `us-35.adoc` and `us-32.adoc`
are kept only for reference.

**`US-30` is done** ([`us-30.adoc`](docs/tasks/M6/us-30.adoc)). `/open <path>` ships —
`ScriptRunner` is the new replay primitive `US-35` will reuse for `-f`/a pipe, so building it
here, once, is what keeps that story from rebuilding it. Three things to know:

* **A DRL comment inside a pending multi-line snippet used to be silently deleted, and this
  had nothing to do with `/open`.** `Shell.continueBuffering`'s own `startsWith("/")` guard
  refused any line starting with `/` while a snippet was pending, on the theory that it was an
  attempted command — a `//` or `/*` line is neither, and is legitimate DRL the author typed as
  part of the definition. The rule then went on to compile *successfully*, just without the
  line the author typed; under `--quiet` the refusal that used to at least hint at this was
  itself suppressed, so the deletion left no message at all. Fixed by narrowing the guard to
  exclude `//` and `/*` — `US-12`'s own "commands are refused mid-snippet" needed no change,
  since a genuine command never starts with either.
* **A blank line, a top-level `//`/`#`/`/*` comment, and a `package` declaration are now
  silently accepted wherever a fresh line is classified — one rule, stated once, in
  `Shell.classifyFresh`, reached identically by `/open`, the interactive prompt, and `US-35`'s
  later script/pipe path.** Before this, each was reported `Outcome.NotADefinition`, which
  blocked the most obvious end-to-end property this shell has: `/save`'s own output always
  opens with `package rules;`, so this shell could not read back a file it had just written.
  Measured and fixed together, in that order — see `us-30.adoc` task T3.
* **`ScriptRunner` judges a command versus a DRL definition by whether the unit's own first
  line starts with `/`, never by inspecting the `Outcome` it produced.** The alternative —
  enumerating every command-shaped `Outcome` variant — would silently go stale the next time
  one is added, the same class of defect M5's own review found twice in prose that stopped
  tracking shipped code. `/open`'s own summary ("how many succeeded, how many failed") counts
  DRL definitions only, per `docs/user-stories.adoc`'s own `US-30` amendment — a `/command`
  line inside a loaded script still runs and reports exactly as it would if typed, just
  uncounted.

**`US-35` is done** ([`us-35.adoc`](docs/tasks/M6/us-35.adoc)). `-f <script>` and a piped
standard input ship — closing `P-9`, the one constitution principle this project was violating
outright: `drlshell -f scenario.dsh` used to hang forever. Four things to know:

* **`ProcessBuilder`'s own stdin is always a pipe, never a real tty — so *every* subprocess
  test in `ShadedJarIT` now runs non-interactively, including the three written before this
  story that fed `/exit` and checked for a banner or a prompt.** That was never really testing
  interactive mode; it was testing the *bug* this story fixes — piped input used to reach
  `InteractiveDriver` regardless of whether anyone was there to read a prompt. Fixed forward,
  not preserved: the three tests were re-pointed at the correct non-interactive behaviour they
  now exercise (no banner, no prompt, `/exit` unnecessary — EOF ends a script on its own), and
  the general lesson is stated once here rather than left for the next person touching
  `ShadedJarIT` to rediscover — genuine interactive-terminal behaviour is not testable at the
  subprocess level at all (`P-9`: tests must not depend on a real TTY), only through
  `DrlShellTest`'s own unit-level checks on `banner()`'s text and `resolveTableWidth`.
* **Non-interactive mode is detected once, via `Terminal.TYPE_DUMB`, measured before this
  shipped rather than assumed** — a piped or redirected stdin resolves to a "dumb" terminal
  under `TerminalBuilder.builder().system(true).build()`, confirmed with a throwaway probe
  against `jline-terminal`/`jline-native` directly (`us-35.adoc`'s own measurement table),
  the same signal `resolveTableWidth`/`colorEnabled` already trusted. `-f` needs no `Terminal`
  at all — it reads a named file, never standard input — so it skips building one entirely,
  closing the actual defect (`TerminalBuilder.system(false)` with nothing attached) rather
  than guarding around it.
* **`Outcome.isFailure()` is the general failure signal `US-30`'s own task plan named and
  deliberately deferred — built now because `ScriptDriver` is the caller that actually needs
  it.** A default method, `false`, overridden `true` on every variant `TextRenderer` already
  renders as a never-suppressed error. Deliberately not an exhaustive `switch`: a future
  variant answers `false` until taught otherwise, the same "state what's needed, not what
  might one day be asked" discipline `P-4` names.
* **A script line that would ask `/save`/`/drop`'s own confirmation is now refused outright,
  never left to consume the next line.** Measured and fixed: before this,
  `Shell.pendingConfirmation` resolved on whatever the *next* submitted line said, so a script
  containing two `/save`s to the same existing path would silently answer the first with the
  second — reinterpreting the script rather than running it. `Shell.disableConfirmations()`
  is opt-in, called only by `ScriptDriver`, so interactive behaviour (a confirmation resolves
  on the next *typed* line, exactly as `D-21` always specified) is unchanged.

**`US-32` is done** ([`us-32.adoc`](docs/tasks/M6/us-32.adoc)). `--drl <file>` and
`--classpath <path>` are accepted at startup — the last two options `DrlShell` still refused
as "not implemented". Two things to know:

* **Neither option is new machinery — both compose onto the one `Shell` the process builds,
  through the commands that already existed for them.** `--classpath` is `shell.execute("/classpath
  add " + entry)` (`US-04`) for each entry, then `--drl` is `shell.execute("/open " + drlFile)`
  (`US-30`), applied in that order, before either driver (`InteractiveDriver`/`ScriptDriver`)
  is built. The order is not optional: a `--drl` file naming a type from a `--classpath` entry
  compiles only because the entry was appended first, measured both ways
  (`ShadedJarIT.classpathAndDrlComposeInTheRequiredOrder`). A failing step — a rejected
  classpath entry, a missing or broken `--drl` file — reports and exits before any driver
  starts: no prompt, no script, over a half-loaded session.
* **`-f`'s own `US-35` invariant — a missing script file is reported before any `Shell` is
  constructed — had to survive this story's own refactor, and does.** `DrlShell.call()`
  still checks `-f`'s own file readability first, exactly as before; only after that check
  does it build the one `Shell` startup composition and both drivers now share. Building the
  `Shell` earlier (to run `--classpath`/`--drl` composition ahead of the readability check)
  would have been simpler code and a silent regression of that invariant — worth naming
  because it is the kind of reordering a later refactor could reintroduce without a test
  noticing, since no story's own acceptance criteria mention `-f` and `--drl` interacting.

**M7 (`docs/tasks/M7/`) is complete, released as `0.9.0`.** Not `1.0.0`: the maintainer holds one
more release to polish a few things first, so the version bump below is one step short of what
[`milestone-a-shell-you-can-live-in.adoc`](docs/tasks/M7/milestone-a-shell-you-can-live-in.adoc)'s
own repeated "at `1.0.0`..." framing anticipated — its inventory is fully closed; the major
version itself is not yet cut. That plan named itself the last milestone of the major version and
enumerated a fixed inventory — eight stories (`US-11b`, `US-36`, `US-13`, `US-22`, `US-31`,
`US-33`, `US-34`, `US-35a`), nine fragments left unbuilt inside stories already reported done, and
ten defects — closing with the line "a milestone that claims to close a version and then
discovers a tenth item has not closed it." All eight stories shipped; all nine fragments shipped
or were moved to Appendix B by explicit decision (`US-32`'s "Launch via JBang" is the one, its
blocker always publication, not code); all ten defects, led by `C-11`'s crash — misdiagnosed
since M1 as the `agenda-group` attribute itself, actually a live session attached at update time —
are closed. Three findings
in [`milestone-review.adoc`](docs/tasks/M7/milestone-review.adoc) are fixed, none a code defect:
Open Questions 8, 9 and 10 were left bare "open" rather than resolved or explicitly carried into
v2 with a stated reason; `docs/solution-design.adoc`'s Revision History had shipped `US-33`
without a row of its own, the same class of gap M4's and M5's own reviews each found once; and
this file had no dedicated section for the interactive layer Wave 2 built, despite `CLAUDE.md`'s
own M6-established precedent for exactly this shape of section. `us-11b.adoc`, `us-13.adoc`,
`us-21-interrupt.adoc`, `us-22.adoc`, `us-31.adoc`, `us-33.adoc`, `us-34.adoc`, `us-35a.adoc`,
`us-36.adoc` and `agenda-group-crash-fix.adoc` are kept only for reference.

**The `agenda-group`/`ruleflow-group` crash fix is done — the milestone's own first commit,
not a story.** `C-11` is corrected in place (`solution-design.adoc`): the crash is not caused by
the attribute or by "added after the session exists," but by a *live session attached at update
time* — dispose it first, update, take a new session from the same container, and it works.
Closing the crash itself did not need that workaround, though: `RuleBase
.checkAgendaGroupAttribute` refuses a rule carrying either attribute outright at submission,
before the engine ever sees it, with a located diagnostic naming the attribute — the same
narrow, regex-based pre-check discipline `C-7`'s `checkExtendsClause` already established
(scoped to the text before a rule's own `when`, so it can never reach a query, which has no
`when` at all). A second, deliberate `D-6` departure, alongside `Shell.submitImport`'s `C-20`
pre-check, and named as such rather than left implicit. `US-22` is unblocked by the corrected
diagnosis — the workaround above is what it would need — but is not built by this fix; the
refusal is Design 1 of the milestone plan's own `<<c11-decision>>`, deliberately landed first so
every later commit in this milestone is built on a shell that survives its own crash, whether or
not `US-22` ever ships.

**`US-11b` is done** ([`us-11b.adoc`](docs/tasks/M7/us-11b.adoc)), together with `/facts
<pattern>` — `US-20`'s own handoff to `US-24`, six milestones overdue. Three things to know:

* **A value slot and a constraint slot are told apart by the same technique in opposite
  directions, and both live in `FactCodec`, not in the commands that use them.**
  `FactCodec.firstRelationalSegment` (value slot: `/insert`/`/update`'s value) and
  `FactCodec.firstAssignmentSegment` (constraint slot: `/delete`/`/update`'s pattern/`/facts`'s
  pattern) are quote-aware scans mirroring the existing `bareEqualsIndex`, each returning the
  offending segment and — where the fix is unambiguous — the corrected text. `/insert
  Person(name == "Ann")` used to suggest `new Person(name == "Ann")`, which is not valid Java
  either; it now states the actual rule and suggests `name = "Ann"`.
* **The constraint-slot guard runs *before* `PatternAddress.resolve` calls
  `QueryRunner.matchFacts` at all — closing a real diagnostic leak by never reaching the
  compiler, not by improving what it reports.** `/delete Person(name = "Ann")` used to reach a
  real synthetic query build and let the compiler refuse it, leaking `[ERR 102] Line 3:12
  mismatched input '=' in query` — a line, a column and the word `query`, none of which the
  author typed or can see. `PatternAddress.resolve` now takes an `argumentLabel` parameter
  (`"/delete's argument"`, `"/update's pattern argument"`, `"/facts's argument"`) so the
  located message names the actual command.
* **`/facts <pattern>` is `PatternAddress`'s third caller, not `QueryRunner`'s ad-hoc-query
  path's second one.** `US-20`'s own deferred `NOTE` predicted the latter; measured while
  building this, the former is the better fit — `/facts <pattern>` is exactly the single-
  addressable-pattern shape `/delete`/`/update` already resolve, and reusing it gives `/facts`
  the constraint-slot guard for free. `all` is passed unconditionally `true`: a read-only
  listing has no "ambiguous, refuse and ask for `--all`" concept, so
  `PatternAddress.Resolution.Ambiguous` is unreachable through this call and is asserted so.

**A bare `/` inside a Cucumber Expression string is reserved syntax, not literal text — found
writing this story's own acceptance feature, and worth knowing before writing the next one.**
`@Then("it names /delete's argument as a constraint pattern")` throws
`CucumberExpressionException: Alternative may not be empty` at glue-preparation time, because
Cucumber Expressions use `/` for `word1/word2` alternatives and `/delete's` has an empty left
alternative. The fix is `\/delete's`, the same escaping `FactsSteps.java` already uses for
`\/insert`/`\/update`; `DeleteFactsSteps`'s own `"{int} fact(s) is/are ..."` is the same syntax
used *correctly* (both alternatives non-empty), one file away from the mistake. **The failure
mode is worth naming because it is not confined to the one broken scenario**: a single malformed
Cucumber Expression anywhere in the glue path can throw while `CachingGlue` is preparing an
*unrelated* scenario's steps, which reads exactly like a wide, unrelated regression across
`RunCucumberIT` — dozens of scenarios in unrelated feature files reporting `UndefinedStep`, none
of them actually missing. Isolating the true cause needed `git stash -u`, not a plain
`git stash` — the latter leaves an untracked new file in place, which is exactly where a new,
unescaped `/` would be.

**`/help`'s `/query` syntax line is fixed (D10).** It advertised only the ad-hoc-pattern form
(`/query [--wrap|--vertical] <patterns>`), silent on the named-invocation form `US-23` shipped
in M5 — the same command surface disagreeing with itself Appendix A's own five stale rows named.
`QueryCommand.syntax()`/`help()` now mention both; no story needed amending, since Appendix A
already had the correct text and only `/help`'s own rendering was out of sync.

**`US-36` is done** ([`us-36.adoc`](docs/tasks/M7/us-36.adoc)). Every one of `Outcome`'s 14
`isFailure()`-true variants renders with a uniform `Error: ` marker, every `NoOp` carries
`Warning: `, and rule consequence output is captured and framed `> `, before the fired-count
summary — closing the milestone plan's own measurement that "distinguish channels" held only in
script mode, and that nine of fourteen error-shaped outcomes carried no marker at all. Three
things to know:

* **Nine outcomes had no visual treatment whatsoever before this** —
  `UnknownCommand`/`DropRefused`/`SaveFailed`/`NonInteractiveConfirmationRefused`/
  `FileLoadRefused`/`NotADefinition`/`ImportRebindingRefused`/`UnknownSetting`/
  `ClasspathRejected` — plain, unstyled text, found by reading every `TextRenderer` case before
  writing the fix rather than assumed from the story's own claim. `EvalFailed` was deliberately
  left untouched: already coloured, already starts with "Error," rewriting it would be churn
  with no defect behind it. `TextRenderer.asError`/`asWarning` are the two new shared wrappers
  every case routes through now; a future error-shaped `Outcome` variant gets the marker for
  free by being `isFailure()`-true, the same "state what's needed" discipline `Outcome
  .isFailure()` itself was built under in M6.
* **Rule consequence output used to leak straight to the real terminal, uncaptured, since
  `US-08`'s own first commit** — `AgendaInspector.fire` now wraps `fireAllRules()` in the
  identical swap-buffer-restore technique `RuleBase.withConsoleCaptured` already uses around a
  *build* (`C-5`), a second, independent copy of a ten-line pattern rather than a forced shared
  utility across the `engine`/`memory` package boundary (`D-6`/`P-4`: the two components are
  deliberately decoupled). `Outcome.RulesFired`/`FireFailed` each carry the captured text; a
  silent consequence produces the empty string, never an empty frame (`P-8`) — `TextRenderer`
  checks `isBlank()`, not merely non-null, before emitting anything. **A test in `AgendaInspector
  Test` and one in `ShellTest` both assert the real `System.out` is untouched** around a
  `/fire` call — the architecture change this story makes is not "also capture it," it is "only
  capture it," and a test that merely checked the `Outcome` carried the text would have missed a
  regression back to double-printing.
* **One existing scenario's own assertion was checking the wrong layer, not a genuine
  regression** — `fire-rules.feature`'s "any output produced by consequences appears in the
  terminal" used to assert on `ShellFixture.lastConsoleOutput()` (a raw capture around the whole
  `submit` call), which is now empty by design. Fixed to assert on `Outcome.RulesFired
  .consequenceOutput()` instead — what actually reaches the terminal now, once `TextRenderer`
  and a real driver render it — rather than loosening the scenario's own claim.

**`US-31` is done** ([`us-31.adoc`](docs/tasks/M7/us-31.adoc)), first of Wave 2 — "because it
owns the data the other three [`US-33`, `US-34`, `US-13`] read." `/history [--rerun <n>]` and
`/! <n>` both ship, together with `HistoryStore` and JLine recall. Two things to know:

* **`LineReader.DISABLE_HISTORY` looks like the fix and is not — measured, not assumed, and the
  measurement itself needed a second, more careful pass to find that out.** A first probe (one
  manual `history.add()` call, made *before* any `readLine()`) showed the variable suppressing
  only JLine's own automatic per-line recording, and was nearly trusted as the answer. A second
  probe — manual `add()` calls made both before *and after* a real read cycle, against a
  dumb/streams-backed terminal (the shape every unit test in this project actually uses, not the
  real pty the first probe happened to use) — found the opposite: once the variable is set and
  at least one line has been read, `History.add` silently no-ops for *any* caller, this
  project's own explicit calls included. `SessionHistory` (new) is what shipped instead: a
  `DefaultHistory` subclass that discards JLine's own `add(Instant, String)` outright and
  exposes a second, non-interface `record(String)` reaching the real implementation via
  `super.add(...)` — verified across repeated read/record interleavings, immune to whatever
  internal state the abandoned variable touches. Up/Down/Ctrl-R read entries, never add them, so
  overriding only the write path leaves navigation exactly as JLine already implements it.
  **The general lesson:** a plausible-looking first measurement is not the same claim as a
  measurement made under the conditions the real caller will actually use — the pty-vs-dumb-
  terminal difference here is the whole reason the wrong answer looked right the first time.
* **One recording point, reached by every caller — interactive, script, `/open` — not three.**
  `Shell.execute`'s own `classifyFresh`/`continueBuffering` already know exactly when a unit
  completes (the same branches `submit` itself is called from); `HistoryStore.record` is called
  there, once per complete unit, never per physical line — `InteractiveDriver` then mirrors
  whatever grew into JLine's own `SessionHistory`, reusing `Shell`'s own decision rather than
  re-deriving it from raw keystrokes. `/cancel` — typed explicitly, or via Ctrl-C abandoning a
  pending snippet — records nothing on either path: nothing was ever built, so there is nothing
  to replay. Replaying an entry (`/!`/`--rerun`) is "as if typed" in the fullest sense: the
  replayed text is recorded as its own new entry too, exactly as retyping it would be, with no
  special-casing — a side effect of there being exactly one recording point, not a second
  decision made for replay specifically.

**`US-34` is done** ([`us-34.adoc`](docs/tasks/M7/us-34.adoc)), second of Wave 2 — "`US-31`'s
store, persisted... cheap once `US-31` exists." History now survives a restart: Up-arrow and
Ctrl-R reach a previous session's own input. Three things to know:

* **Nearly everything this story needed already existed inside `DefaultHistory`, unread until
  now.** `LineReader.HISTORY_FILE`/`.HISTORY_SIZE`/`.HISTORY_FILE_SIZE` already implement load,
  save, an exact in-memory cap and a batched on-disk cap (`max + max/4` headroom before a
  rewrite — probed directly: after 8 records against a cap of 5, the file held 6 lines, not 5,
  a real, documented slop worth knowing before assuming the cap is exact), both trimming
  oldest-first. `HistoryPersistence` (new) only decides *whether* to set those three variables
  and reports a write failure once; `us-34.adoc`'s own measurement is what found this, before
  any of this project's own persistence code was written.
* **`LineReaderBuilder.build()` never attaches history to the reader — `LineReaderImpl
  .readLine()` does, lazily, on the session's first keystroke.** Too late for "warns once at
  startup" (the story's fourth scenario): `HistoryPersistence.attachAndVerify` calls `attach()`
  then one real `save()` with nothing new to write — still a genuine write-path exercise
  (`DefaultHistory.save` creates the parent directory and opens the file `WRITE`/`APPEND`
  regardless of how many entries there are to flush) — explicitly, before the banner prints,
  rather than relying on the reader's own lazy, exception-swallowing first attach.
* **`HISTORY_INCREMENTAL` (a `LineReader.Option`, on by default) makes every later `record()`
  attempt its own save internally — a second real defect, found only because the "unwritable"
  test kept running after the first probe failed.** Left alone, a session that started against
  an unwritable location would log JLine's own "Failed to save history" to the console on
  *every* subsequent command, not once — silently contradicting "warns once at startup."
  `attachAndVerify` clears the `HISTORY_FILE` variable on a failed probe, so every later
  internal attempt becomes a silent no-op for the rest of that session; the fix was verified by
  counting occurrences of JLine's own log line before and after, not merely by re-reading the
  code. `HistoryStore` (`US-31`) is untouched by any of this on purpose — `/history`'s own
  listing keeps showing only the current session; only raw Up/Down/Ctrl-R recall reaches across
  sessions, confirmed end to end (`InteractiveDriverTest`: two real `InteractiveDriver` sessions
  sharing one temp file, the second session's own `/list`/`/facts` both empty while its
  Up-arrow-reachable history holds the first session's input verbatim) — the acceptance proof
  this story has in place of a Cucumber feature, since every scenario here is behaviour above
  `Shell.execute` (`D-7`) with nothing to assert against through `ShellFixture`.

**`US-33` is done** ([`us-33.adoc`](docs/tasks/M7/us-33.adoc)), third of Wave 2 — `Tab` now
completes command names, type names, a type's field names, active query/rule/snippet names, and
filesystem paths, and carries `US-21`'s own deferred "pending work is visible" fragment. Three
things to know:

* **`picocli-shell-jline3` was evaluated and rejected before writing any completion code.**
  `picocli` touches this project exactly once — `DrlShell`, parsing four startup flags — and
  every REPL command is dispatched through `CommandRegistry`/`ShellCommand` with deliberately no
  argument-parsing framework at all (`D-8`: `/insert`'s argument is one opaque string until
  `FactCodec` parses it). Adopting `picocli-shell-jline3` would mean rewriting every command as
  an annotated picocli command for a reason unrelated to completion, and would still not reach
  most of what this story needs — a declared type's current fields, a session's live rule/query
  names — since those are dynamic, session-state lookups no annotation framework supplies.
  `ShellCompleter` is a plain `org.jline.reader.Completer`, one new class, no new dependency.
* **"Pending work is visible" tried the identical `kie-internal` cast `US-21`'s own `C-10`
  workaround had already tried and rejected, independently confirmed it still works, and
  rejected it anyway for the same reason.** `session.fireAllRules(0)` (a genuine zero-bound
  fire) flushes the network's lazy propagation without firing anything, after which
  `((InternalAgenda) session.getAgenda()).peekNextRule()` answers non-destructively — measured
  directly, before finding that `solution-design.adoc`'s own `US-21` section had already
  recorded rejecting exactly this trade once, for the then-current `primeAgendaIfSafe`'s own
  narrower question.
  Re-deciding it differently here would leave this project with two contradictory answers to
  "is `kie-internal` worth it for an approximate pending signal" a few hundred lines apart. What
  shipped instead: a `boolean` flag on `Shell`, updated centrally in `Shell.execute` by
  pattern-matching the returned `Outcome` (a working-memory mutation sets it, a fully-consumed
  `/fire` clears it, a bare rule/query definition alone leaves it unchanged — extending it to
  cover that last case would fire on every rule definition regardless of whether any live fact
  could match it, worse noise than the gap it closes). `InteractiveDriver` decorates the prompt
  with it, computed
  fresh every loop iteration, never cached.
* **A dumb `Terminal` does not echo the literal prompt text `readLine(prompt)` is given at
  all** — measured writing this story's own `InteractiveDriverTest` case: it substitutes a fixed
  `"=>...."` placeholder instead, a rendering limitation none of this suite's earlier tests had
  hit, since none previously asserted on prompt *text*. `InteractiveDriver.promptFor(Shell)`
  (package-private, `static`) is what the acceptance proof asserts against directly instead —
  the exact function `run()`'s own loop already calls, not a simulation of it. `ShellCompleter`
  itself has the same class of limitation for a Tab keypress specifically (an escape sequence
  reads as literal characters through this harness, `US-31`'s own already-recorded finding), so
  every completion scenario asserts directly against `ShellCompleter.complete(...)`'s returned
  candidates too — `tab-completion.feature`'s own step glue constructs the collaborator and
  skips the keypress, the same substitution `browse-command-history.feature` made first.
* **`ShellCompleter` self-filters by the prefix already typed**, deliberately not
  `Completer`'s own "let the `LineReader` filter and sort" convention — every candidate this
  class returns already matches what was typed, which is what makes a direct, unit-level
  assertion on `complete(...)`'s own returned list meaningful regardless of how a real
  `LineReaderImpl` would additionally filter it. It reads `Shell` only through new,
  package-private, non-JLine accessors (`ruleBaseInspector()`, `factCodec()`, `snippetStore()`,
  `sessionClassLoader()`, mirroring the existing `commandRegistry()` seam) — `Shell`'s own
  signature still names no JLine type anywhere (`D-7`); `ShellCompleter` lives in the `shell`
  package but is driver-layer code, the same company `InteractiveDriver`/`DrlShell` keep.
  `/fire --agenda-group` offers no candidates yet — `US-22` (Wave 3) is unbuilt; the seam is a
  named, empty `switch` arm rather than an absent one, so it is easy to find once `US-22` ships.

**`US-13` is done** ([`us-13.adoc`](docs/tasks/M7/us-13.adoc)), fourth of Wave 2 and the last
item the milestone plan named as needing genuinely new mechanism — "the only story in the
document that hands the terminal to another process and takes it back." `/edit` and
`/edit <id>` both ship. Four things to know:

* **`EditorInvoker` (`String initialText -> EditResult`) carries no JLine or `Process` type
  in its own signature, and that split is the whole design.** `EditCommand` is an ordinary
  `ShellCommand`, reached through `Shell.execute` exactly like every other one — visible to
  `/help`, Tab completion and `/history` for free, unlike a design considered and rejected
  (intercepting `/edit` structurally in `InteractiveDriver`, the way `/exit` already is, which
  would have made it the first command whose behaviour was not fully observable through
  `Shell.execute` alone). `Shell` holds an `Optional<EditorInvoker>`, empty until
  `DrlShell.runInteractive` calls `enableInteractiveEditing` once, with a real
  `TerminalEditorInvoker` built from the real `Terminal` — the identical "primed once, from
  outside `/set`'s own plumbing" shape `primeTableMaxWidth` already established (US-11a). A
  script or a startup option never calls it, so `/edit` degrades cleanly (P-9) with no
  special-casing at either call site.
* **An empty gateway and a present one answering `EditResult.Unavailable` are two different
  claims, and collapsing them was the first design tried, then rejected once `US-35`'s own
  scenario was read closely.** "Interactive-only commands degrade cleanly" (`US-35`) needs
  `/edit` in a script to be a *warning* that does not stop the script — that story's own
  "execution stops at the first failure unless `--keep-going`" would otherwise halt on the
  very thing this scenario says must not even count as a failure. But this story's own "No
  editor available" scenario, run interactively, genuinely is an error: a real launch was
  attempted and nothing could start. `EditCommand` branches on `editorInvoker.isEmpty()`
  first (script/startup option — nothing ever wired in, an `Outcome.NoOp`) before ever
  invoking a present one (a real, interactive attempt that may still answer `Unavailable`,
  an `Outcome.EditorUnavailable`, deliberately failure-shaped) — a single default lambda
  answering `Unavailable` unconditionally cannot make both scenarios true at once, and a
  `ScriptDriverTest` case (`/edit` as a script's only line, no `--keep-going`) is what caught
  it: exit code was non-zero against the first design, where the story requires zero.
* **`Terminal.pause()`/`.resume()` are documented no-ops on a terminal that does not support
  them, confirmed against the jar before writing `TerminalEditorInvoker`, not assumed from
  the javadoc alone** (`AbstractTerminal`, jline-terminal 3.30.16: `canPauseResume()` returns
  `false`, both methods do nothing). Calling them unconditionally around the subprocess is
  therefore always safe, including on the dumb, streams-backed `Terminal` this project's own
  tests build — no `canPauseResume()` guard needed anywhere, and `InteractiveDriverTest` proves
  it end to end: a real `InteractiveDriver`, a real dumb `Terminal`, and a real subprocess
  wired in as `$EDITOR`, no mock of any of the three.
* **A saved edit is replayed through `ScriptRunner`, the identical primitive `/open` (US-30)
  and `-f`/a pipe (US-35) already use — "one primitive wearing three surfaces" a fourth
  time — which is what makes `/edit <id>`'s "saving replaces it under the redefinition rules
  of US-14" true for free.** No redefinition-specific code was written for this story at all:
  the edited text still names the same rule/type/query, so it collides and replaces exactly
  as retyping it would. The one case no scenario names — an editor session saved with more
  than one complete definition in it — reports every one of them (`Outcome.EditSubmitted`,
  P-8's "nothing is truncated silently"), not only the last; a single unit's own `Outcome` is
  returned directly, indistinguishable from having typed it at the prompt, which is what
  every one of the story's own scenarios actually describes. `docs/user-stories.adoc` gets a
  `NOTE` saying so, the same discipline `US-34`'s own scope-boundary `NOTE` already used.

**`US-22` is done** ([`us-22.adoc`](docs/tasks/M7/us-22.adoc)), third of Wave 3 and the item the
milestone plan itself flagged as "the only remaining item that can still be found to cost more
than it looks." `agenda-group`/`ruleflow-group` now *work* — `/fire --agenda-group <g>` and
`/agenda` both ship, and `RuleBase.checkAgendaGroupAttribute`'s outright refusal (the crash-fix
commit's own Design 1) is gone, replaced by the session-replacement primitive `C-11`'s own
correction predicted. Five things to know:

* **`RuleBase.installCarryingAgendaGroup` probes before it ever disposes anything — a fourth
  instance of this project's own "probe before mutating" discipline (C-18, Open Question 12,
  US-11's globals), and the thing that makes a broken agenda-group rule cost nothing (P-6).**
  The candidate is built once, off to the side, in a throwaway `KieFileSystem`/`KieBuilder`
  with no `KieContainer` at all — the identical "cold build" shape the milestone's own
  measurement already found crash-free for this attribute. Only once proven clean does
  anything live change: every fact is read out of the session (a disposed session throws on
  `getObject`, so this must happen first), the session is disposed, the real build is
  promoted, and a fresh session from the same container gets every fact re-inserted by the
  same object reference.
* **Measured, not merely reasoned, that the dance is needed only for the KieBase's own
  zero-to-one agenda-group transition — a second (or later) grouped rule, or a removal, does
  not reproduce the crash on a live session.** `installCarryingAgendaGroup` does not try to
  detect that distinction and skip the dance for a "later" rule: every install whose own
  content carries the attribute is probed-and-swapped unconditionally. A narrower design would
  save a redundant swap on the common later case; this one trades that for never depending on
  a rule this project has stress-tested exactly once, given a wrong guess here costs a crashed
  process, not a wrong answer.
* **Two `FactHandle`s from two different `KieSession`s can be `equals()` to each other —
  measured directly, and the reason `RuleBase.HandleRemap` pairs are correlated by list
  position, never by a map keyed on the old handle.** The first fact inserted into any two
  sessions prints and compares identically (`.equals()` true, `==` false).
  `FactHandleRegistry.remapAfterSessionReplacement` uses an `IdentityHashMap` for the same
  reason, and an id whose handle is not among the remapped pairs (its fact already retracted
  before the swap) is left untouched — the *existing* "a foreign or stale handle answers null,
  never throws" discipline (C-21) already covers it, confirmed directly against a real
  disposed-session handle before trusting that claim.
* **`/agenda` reads a persistent `AgendaEventListener`, attached for the whole life of
  whichever session is currently live, entirely through public `kie-api` events — not
  `kie-internal`.** `Agenda`/`AgendaGroup` (`kie-api`) expose neither a listing nor a count,
  confirmed by reading the class files directly; `kie-internal`'s `InternalAgenda` was read and
  was not used — this project already declined that exact trade once, for a narrower question
  (`ShellCompleter`'s "pending work is visible", `US-33`). An `AgendaFilter` rejecting every
  match was considered and rejected for a sharper reason: `IncrementalRuleBaseTest`'s own
  already-pinned finding that a filtered-out match is *discarded*, not deferred — using one to
  "peek" would have destroyed the very activations `/agenda` only means to inspect.
  **`RuleBase.session().fireAllRules(0)` must run before every `/agenda` read** — found by a
  failing test, not predicted: Phreak's own propagation is lazy for a fact inserted against an
  *already-existing* rule too, not only for a rule added after a fact (`C-10`'s own narrower
  shape), so a match is invisible to the listener until something forces evaluation. Bound `0`
  is the same genuine no-op `AgendaInspector.Bound.of(0)` already relies on — nothing ever fires
  because of it. **M11's `U1` made this the project's one priming primitive**: the same call is
  what `RuleBase.flushPropagation` runs before every install, closing `C-10` and `C-23` both.
* **`Outcome.SessionRefreshed(inner, refiredEligibleCount)` wraps rather than extends
  `Defined`/`Replaced`, the identical shape `Outcome.EditSubmitted` (US-13) already established
  for "an existing outcome plus one more fact the caller needs."** Touching either of those
  ~fifty-call-site records for one construct's own rare side effect would have been the wrong
  trade. The wrapper appears only when a fact was actually carried over — a grouped rule
  defined before any fact exists renders as a plain `Defined`, no noise (P-8 protects
  information that exists, not the absence of any). `C-19`'s own re-armed-agenda hazard is
  what the count reports: every carried-over fact is eligible to fire again against *every*
  rule it had already fired over, not only the newly (or newly changed) grouped one — stated
  as `US-22`'s own `P-1` amendment, not left to be discovered.

**`US-35a` is done** ([`us-35a.adoc`](docs/tasks/M7/us-35a.adoc)) — "Emit machine-readable
output," the `Could`-priority item the milestone plan itself said might honestly end the
milestone unbuilt. `--format json` and `JsonRenderer` both ship. Three things to know:

* **A small, versioned envelope with a documented core and a generic tail — not one JSON shape
  per `Outcome` variant.** The milestone plan's own `<<json>>` decision left this choice to the
  story; `docs/solution-design.adoc`'s original `D-12` had assumed the exhaustive-per-variant
  shape, written when `Outcome` had roughly a dozen cases. At fifty-nine, freezing every one of
  them under `P-11` the moment this shipped was a cost with no caller asking for it. Every
  `Outcome` gets `{"v":1,"ok":…,"kind":…,"message":…}` — `message` the identical text
  `TextRenderer` would print; a documented, *stated* subset carries real structured fields on
  top: `QueryResult` (the story's own named example), every `/fire`-shaped outcome (the other
  primary machine-actionable signal — the per-rule breakdown a rendered string would lose), and
  `Rejected` (the primary failure diagnostic a CI pipeline needs a line/column from). Every
  other variant, including the two that wrap another one (`SessionRefreshed`, `EditSubmitted`),
  gets the envelope alone — named as such rather than silently, the milestone plan's own "not
  acceptable" clause.
* **`message` is never suppressed by `--quiet`, by construction, not by convention.**
  `TextRenderer.confirmation`'s only suppression path is gated on one boolean;
  `JsonRenderer` always renders with `quiet=false`, so suppression is unreachable, not merely
  unlikely — confirmed directly (`ShadedJarIT.formatJsonIgnoresQuiet`), not only reasoned about.
  A downstream tool needs one JSON object per line deterministically; `--quiet`'s own reason to
  exist (fewer lines for a human watching a terminal) has nothing to say about that.
* **`InteractiveDriver`/`ScriptDriver` both gained a `TEXT`-defaulting constructor overload,
  not a new required parameter at every call site.** Every pre-existing production and test
  call — five of the former, nine of the latter across both classes — keeps meaning exactly
  what it always meant (P-11); only `DrlShell`'s own two real callers pass the parsed
  `OutputFormat` explicitly. `--format`'s own validation runs before even `-f`'s own file-read
  check: neither needs a `Shell`, but this needs nothing at all, not even a file system call —
  a plain stderr message and exit 2, `-f`'s own missing-file shape, not picocli's "Usage:"
  banner (reserved for a genuinely *unknown* option, a different claim from a known option's
  out-of-range value). No Cucumber feature: `--format` is a `DrlShell`-level startup flag
  `ShellFixture` cannot reach any more than `--drl`/`--classpath` can — `ShadedJarIT` is this
  story's acceptance layer, the same one those two already use.

**`US-21`'s own deferred "Runaway rules can be interrupted" fragment is done**
([`us-21-interrupt.adoc`](docs/tasks/M7/us-21-interrupt.adoc)) — the last of the nine unbuilt
fragments the milestone plan's own inventory named, closing at the same time as the milestone's
own two remaining stories. Three things to know:

* **`InteractiveDriver` registers `Terminal.handle(Signal.INT, ...)` once, before its own read
  loop — never re-registered per iteration — because `readLine()` already saves and restores
  whatever handler is installed around every one of its own blocking reads, confirmed by reading
  `LineReaderImpl`'s own source rather than assumed.** This is what makes one handler correct
  for the whole session: it is active for exactly the window `readLine()` is not, which is
  exactly the window `/fire` blocks in, and US-02's own Ctrl-C-cancels-a-pending-snippet
  behaviour (which depends on `readLine()`'s own handler) needed no change at all.
* **`shell.session().halt()` is called unconditionally, and two things about it were measured,
  not assumed: an idle `halt()` (nothing firing) never lingers into a later, unrelated fire, and
  halting one from another thread while `fireAllRules()` blocks makes it return *normally* with
  the true partial count — never throwing.** `AgendaInspector.fire`'s existing `Completed` path
  needed no new exception handling; there is no separate "halted" shape, only whichever
  fire-shaped outcome (`RulesFired`, `FireFailed`, `AgendaGroupFired`, `AgendaGroupFireFailed`)
  the interrupted call already produced, now wrapped in the new `Outcome.FireInterrupted` — the
  identical wrap-don't-extend shape `Outcome.SessionRefreshed` (US-22) and `Outcome.EditSubmitted`
  (US-13) already established, for the identical reason (dozens of existing call sites on each
  of the four, not worth touching for one rare side effect).
* **A genuinely end-to-end test — this project's own fake, streams-backed `Terminal` raising a
  signal from another thread while a real, CPU-bound fire blocks — hung reliably, and the real
  cause, once traced, was the *test's* own timing, not this mechanism.** Polling for the
  declared *type* to exist let the test's own interrupt land during the multi-line rule's own
  compile or the following `/insert` — both of which reset the interrupt flag before `/fire`
  ever started, silently erasing the request, after which the loop simply ran uninterrupted for
  as long as its bound actually took. Polling for the *rule* (and separately the fact) fixed it
  outright. `InteractiveDriver.interrupt()` — a package-private seam exposing exactly the logic
  the registered handler invokes — is what `InteractiveDriverTest` calls directly, the same
  "substitute at the API boundary a test harness cannot reach" discipline already established
  for a keypress (`ShellCompleter`) and for prompt text (`InteractiveDriver.promptFor`).

**Two more deferred fragments are done, and US-32's "Launch via JBang" is formally
discarded.** `US-21`'s "with a stack trace on request" and `US-29`'s `/set package` both
ship; JBang is moved to Appendix B with a stated reason, per the constitution's own rule
that an exclusion must be named, not silent. Three things to know:

* **Both fragments needed the same prerequisite — `Settings` (`D-18`) generalized from one
  `int`-only setting to a typed three-setting model — because `package` (a string) and
  `fire.stack-trace` (a boolean) cannot share `table.max-width`'s own `Integer.parseInt`-only
  validation.** A `ValueType` enum (`INT`/`STRING`/`BOOLEAN`) recorded per name is the
  smallest change that lets three settings share one `set` method without three copies of its
  surrounding plumbing; `STRING` never fails validation, since any value is a legitimate
  package name. `SetCommand` itself needed no change at all — it was already name-agnostic,
  dispatching through `Shell`'s own `listSettings`/`changeSetting`, which iterate
  `Settings.names()` rather than naming `table.max-width` anywhere.
* **`TextRenderer.Options` gained a fourth field, `stackTraceOnRequest`, the identical
  additive-overload pattern already used for `InteractiveDriver`/`ScriptDriver`'s own
  `OutputFormat` parameter (`US-35a`) — a three-argument constructor overload defaulting the
  new field `false`, so every one of the ~50 existing call sites keeps meaning exactly what it
  always meant (`P-11`).** `FireFailed`/`AgendaGroupFireFailed` append the carried exception's
  own stack trace only when the setting is on *and* a cause is actually present — a thrown
  consequence's exception was never lost even before this (it always rode on
  `Outcome.FireFailed.cause()`), only the rendering-layer request mechanism was missing.
  `SaveCommand` reads `package` through a `Supplier<String>` (`D-22`'s "read through, never
  capture" discipline, `table.max-width`'s own shape) so a `/set package` typed mid-session
  reaches the very next `/save`.
* **Neither fragment is reachable through `ShellFixture`, and neither needs to be — both are
  driver/render-layer behaviour, the same class of thing `US-31`'s `SessionHistory` and
  `US-33`'s `ShellCompleter` already established gets a JUnit test instead of a Cucumber
  scenario.** `ShellFixture` operates at the `Shell`/`Outcome` level and never renders through
  `TextRenderer`, so a stack-trace toggle's effect is provable only by asserting on
  `TextRenderer.render`'s own returned string directly (`TextRendererTest`), and a `Shell`-level
  read-through check (`shell.stackTraceOnRequest()`/`shell.packageName()` change after
  `/set`) is what stands in for "takes effect immediately," the same technique `US-11a`'s own
  `table.max-width` scenario already used. `export-as-drl.feature`'s existing "Package
  declaration" scenario tested only the default half — its own step took a string parameter
  and ignored it entirely — so it was split into two scenarios, one exercising `/set package`
  for real and asserting the file's own `package` line changed.
* **"Launch via JBang" is not a code gap — every other `US-32` scenario is code this project
  builds and tests, and this is the one whose blocker was always publication.** `jbang
  drlshell@<org>` resolves against a published JBang catalog entry, a distribution action
  outside this project's own repository — no different in kind from publishing to Maven
  Central, and `docs/tasks/M7/milestone-a-shell-you-can-live-in.adoc`'s own framing had
  already named this before the decision. Moved to Appendix B with the reason stated inline,
  not deleted silently; nothing in `DrlShell`'s own startup composition precludes building
  it later if a catalog entry is ever published.

**M8 (`docs/tasks/M8/`) is complete** — the polish release M7 itself said it was holding
`1.0.0` for. Not a story milestone: `docs/tasks/M8/post-M7-code-review.adoc` is a whole-tree
scan of the shipped `0.9.0` source asking a question no milestone review before it had asked —
not "does an accepted acceptance criterion have a test", but "what is wrong with the code that
no story ever thought to promise." It found seventeen findings; fifteen are fixed
(`docs/tasks/M8/milestone-post-m7-hardening.adoc`), each marked closed in place in the review
document itself rather than deleted. Two remain open by design: `R17` (the editor's discarded
exit code) and `R2`'s own behavioural half (should `/reset` refuse or drop-and-report a
classpath entry deleted from disk mid-session) both change observable behaviour no accepted
scenario describes — `P-1`'s exact trigger — and need a `docs/user-stories.adoc` amendment
before either is decided in code.

* **`Shell.execute` now has a backstop, `Outcome.InternalError` — and it is not a licence to
  stop arguing reachability for a new `throw` site.** Nine `throw` sites on the execute path
  each carried their own "unreachable" argument; eight were sound, and the ninth
  (`SessionClassLoader.append`, reached when a `/reset` tries to replay a classpath entry that
  vanished from disk since it was appended) was sound right up until it was not. This project
  has now met four distinct raw throwables escaping `Shell.execute` in a shipped release
  (`C-21`'s stale-handle `NullPointerException`, M4; the constraint-side
  `ConstraintEvaluationException`, M5; `C-11`'s agenda-group crash, M7; this one, M8) — four
  fixes to one recurring structural gap. The backstop closes the *class* of defect, not the
  instance: every `throw` site still needs its own reachability argument before it is added,
  the same discipline as before. What changes is the cost of being wrong about one: a
  failure-shaped `Outcome.InternalError` line, not the whole session.
* **A "probe already proved it compiles" trust is only as good as capturing what happens when
  that trust is wrong.** Four places committed a build after a probe without reading the
  result (`R9`) — three in `Shell.submitGlobal`'s own commit loops, one in
  `RuleBase.installCarryingAgendaGroup`, whose fix is the harder of the two shapes: the session
  is already disposed by the point its own `build()` call runs, so there is no live session to
  restore *into* the way `RuleBase.install`'s own ordinary path can. The fix mirrors
  `install`'s `restore`/`compensate` primitives to put the `KieFileSystem`/`KieContainer` back
  to the pre-candidate content regardless, then still takes a fresh session from that restored
  container — never left holding the stale, disposed reference `C-21` already names as fatal.
  Neither this nor `Shell.submitGlobal`'s own three sites has ever been reproduced; the fix is
  justified by what `C-5` already proved *can* happen on a different path, not by a trigger
  found for this one.
* **A collection is not immutable because most callers happen to pass an immutable one.**
  `P-13` MUST, not SHOULD — `Outcome`, the API boundary between `Shell` and both renderers, had
  roughly two dozen records carrying a `List` with no compact constructor; most construction
  sites already passed `.toList()`'s own unmodifiable result, and a few passed a live
  `ArrayList` the caller still held. Fixed mechanically, every record, in one commit — the kind
  of gap that costs nothing until the day a caller relies on the assumption every neighbour's
  own `.toList()` call already earned.
* **An enum switched with a throwing `default` is not the same guarantee as a sealed
  hierarchy's exhaustive `switch`, and `docs/solution-design.adoc`'s own patterns table
  conflated the two.** `SnippetKind` is an enum; `TextRenderer` switched it twice with a
  `default -> throw`, on the render path — *after* `Shell.execute` has already returned, so
  `R3`'s own backstop cannot catch it. Fixed by enumerating every kind; the two render-path
  switches degrade to an honest, incomplete string for a kind never actually reaching them
  (`IMPORT`/`GLOBAL`) rather than throw, because asserting an invariant is not a render
  method's job — `SnippetStore.install`, not on the render path, keeps the throw, now
  unreachable by construction rather than by argument.

**M9 (`docs/tasks/M9/`) is complete.** `docs/tasks/M9/post-M8-code-review.adoc` is a second
whole-tree scan, asking M8's own review's question again against the tree its fifteen fixes
produced: *what is wrong with the code that no story ever thought to promise?* M8's own scan
found the last of "a raw throwable escapes `Shell.execute`" — this one found a different and, in
places, worse shape: *the shell reporting something that did not happen.* Twelve findings,
`S1`–`S12`, all fixed.

* **A session replacement has two callers now, and the second one forgot everything the first
  one learned (`S1`, the sharpest finding).** `US-22`'s own `RuleBase.installCarryingAgendaGroup`
  disposes the live session and mints new `FactHandle`s whenever an installed resource carries
  `agenda-group`/`ruleflow-group` — `Shell.submitRule` already reads `BuildResult.Success
  .remapped` and calls `FactHandleRegistry.remapAfterSessionReplacement` for it. `Shell
  .submitGlobal`'s own rule/query rewrite loop reaches the *identical* `RuleBase.replace` path
  (declaring a global rewrites every active rule's preamble, and a rewritten rule can still carry
  the attribute) and, until this milestone, never read `remapped` at all. Silent, not thrown:
  `FactHandleRegistry.reconcile`'s own "already known" check used `equals()`, and two
  `FactHandle`s from two different sessions can be `equals()` to each other (`US-22`'s own
  measurement) — so the new session's real handle was judged already known and never assigned,
  and the stale entry was never replaced. Fixed both ways: `submitGlobal`'s loop now remaps
  exactly as `submitRule`'s does, wrapping the result in the identical `Outcome.SessionRefreshed`
  when a swap happened; `reconcile` now de-duplicates by identity. **Any future caller of
  `RuleBase.install`/`replace` that can reach `installCarryingAgendaGroup` must read `remapped`
  itself — a session-replacement path having exactly one caller today is not a property a second
  caller can be trusted to preserve by copying the surrounding pattern.**
* **`C-22`: a `global` registration is sticky in `KiePackage.getGlobalVariables()`, the same
  shape `C-20` already found for an import's simple-name binding — found finishing `US-27`'s own
  amendment (`S5`, dropping a global).** Measured directly against a bare `RuleBase`: removing
  the one resource that ever declared a global leaves `getGlobalVariables()` still reporting it,
  even after a fresh whole-project `buildAll()`. Unlike `C-20` this has **no functional effect** —
  a rule submitted afterward naming the global is still genuinely rejected, since `C-1` means it
  can only see its own resource's preamble, which no longer declares it — so the fix is narrow:
  `GlobalsCommand`, the one production caller reading `KiePackage.getGlobalVariables()` as
  "currently declared," now cross-checks `SnippetStore.activeByKind(GLOBAL)` first. **Any future
  caller reading global names directly from `KiePackage` must apply the identical filter or
  reproduce this exact defect** — the engine's own listing is not the source of truth for what is
  currently active, the same lesson `US-26`'s `/list` already carries for `SnippetStatus`, now
  true for a second, unrelated reason.
* **`/drop global <name>` needed the mirror image of `submitGlobal`'s own invalidation batch,
  not `RuleBase.remove`'s ordinary rejection.** The general `/drop` mechanism relies on
  `RuleBase.remove`'s rejection as its whole dependency check, which is structurally blind for a
  global: a rule does not depend on the global's own *resource*, it carries its own embedded copy
  of the declaration in its preamble (`D-3`, `C-1`) — so removing only the standalone snippet
  changed nothing a dependent could see, and a `/save` afterward wrote a file that no longer
  compiled. `Shell.dropGlobal` rewrites every active rule's and query's own preamble to exclude
  the global, proven as one `probeMultiReplacement` batch before anything live changes (`C-18`/
  Open Question 12/`US-11`'s own discipline, a fourth instance) — a dependent whose own body
  still names the global fails that probe, and the compiler's own refusal is the dependency
  check, never a second, hand-built graph.
* **`/fire --agenda-group <g>` needed to stop calling an unbounded `fireAllRules()` after
  `setFocus()` — it drains the focused group, then falls straight through to whatever the focus
  stack holds underneath, `MAIN` included, because `kie-api`'s `AgendaGroup` exposes no way to
  ask "is this group still active."** `FireCommand.fireGroupOnly` fires one activation at a time,
  gated each iteration on whether `RuleBase.pendingActivations()` (`/agenda`'s own primitive)
  still holds a match for the group, merging per-rule counts and consequence output across
  iterations. An `AgendaFilter` rejecting non-group matches was considered and rejected for the
  reason `/agenda` itself already declined one: `IncrementalRuleBaseTest`'s own pinned
  `RejectingAgendaFilterIsDestructive` finding — a filtered-out match is discarded outright, not
  deferred for the later, unfiltered fire this command's own loop still needs to reach it.
  `fire-a-single-agenda-group.feature`'s own "Focus one group" scenario had never caught this:
  its fixture gave *every* rule an agenda group, leaving `MAIN` empty and nothing to leak into —
  the scenario's own text (`Then only rules in that group fire`) was always correct, only the
  fixture never reached it. **A scenario that states a criterion correctly is not proof the
  criterion is tested — check what the fixture actually contains, not only what the steps
  assert.**
* **Two recurring shapes explained seven of the twelve findings, and this is the fourth round
  a review has found the second one.** *A guard written for one path, and a second path that
  reaches the same place* — `S1` (remap), `S3` (`/update --all`'s type guard checked only the
  first match, letting a heterogeneous pattern like `Object()` silently coerce a later match's
  type), `S5` (`/drop`'s dependency check). *An enumeration that stopped tracking the type it
  enumerates* — `S4` (`ScriptRunner.run` named two hardcoded failure-shaped outcomes where
  `Outcome.isFailure()`, M6, already existed — its own sibling method `replay` already used it),
  `S8` (`ShellCompleter` spelled a `SnippetKind` with `name()` where `/drop` parses `label()`),
  `S10` (`Shell.updatePendingFlag` predated three wrapper outcomes M7 added). M5's and M8's own
  reviews each found the second shape twice already.

**M10 (`docs/tasks/M10/`) is complete.** `docs/tasks/M10/post-M9-code-review.adoc` is a third
whole-tree scan, asking the same question a third time against the tree M9's twelve fixes
produced. It found a third shape, sharper than the first two, because this project had already
built the tool that would have prevented it and simply never reached for it in two places.

* **Two of `RuleBase`'s own narrow, regex-based pre-checks scanned raw text — the same text
  `InputClassifier` had already lexically classified a resource by, one package away, using a
  masker neither pre-check called.** `checkExtendsClause` (`C-7`) and `hasAgendaGroupAttribute`
  (`C-11`, M7's own crash-fix) each scan for a keyword in the whole submitted text; neither
  masked comments or string/character literals first, even though `InputClassifier
  .maskStringsCommentsAndTextBlocks` exists for exactly that reason. **`T1` is the sharpest
  finding this project's reviews have produced**: a rule named `"notify when late"` — the word
  `when` sitting inside its own quoted name — makes `hasAgendaGroupAttribute`'s scan stop at the
  wrong `when`, before it ever reaches the rule's real header. The `agenda-group` attribute goes
  unseen, the rule takes the *ordinary* live path instead of `installCarryingAgendaGroup`'s
  session-replacement dance, and `C-11`'s own crash — the one `US-22` was built to close —
  reappears, permanently: the very next `/fire` throws a raw `NullPointerException`, and every
  `/fire` after that reports `0 rule(s) fired` for a rule that genuinely matches a live fact,
  because the activation the crash consumed is never recreated. A `//` comment mentioning `when`
  above the attribute line reproduces it identically (`T1`). The same unmasked scan misfires the
  other way too — a rule merely *mentioning* `agenda-group` in its name or a comment pays for a
  session replacement it does not need, re-arming every live fact (`C-19`) for nothing (`T2`) —
  and `checkExtendsClause`'s identical gap refuses a perfectly valid rule because a comment or a
  string in its own consequence happens to contain `declare X extends Y` (`T3`). Fixed once, for
  all three: `RuleBase.maskCommentsAndLiterals`, a deliberately independent copy of
  `InputClassifier`'s own algorithm — `engine` still takes no dependency on anything above it,
  the same `D-6` trade `FactCodec.escape`/`JsonRenderer.writeString` already make for an
  unrelated pair of methods — is what both pre-checks scan now. **The general lesson:** a
  pre-check that decides *which engine path a resource takes* carries a different risk than one
  that only improves a diagnostic's wording — the first crashes the session when it is wrong,
  and this project shipped two of them side by side, under one shared "narrow, regex-based, not
  a parser" justification, for three milestones before either was checked against masked text.
* **`C-22`'s stickiness reached two more callers `S5` never fixed, because they already existed
  the day `S5` shipped.** `RulesCommand`'s own `/rules` summary line and `GlobalCommand`'s own
  `/global <name> = <expr>` guard both read a dropped global's continued presence in
  `KiePackage.getGlobalVariables()` at face value — so `/rules` could report "1 global" three
  lines after `/globals` correctly reported none in the same session (`T4`), and `/global`
  against a dropped name reported a clean `GlobalAssigned` that reached nothing, since no rule
  can resolve a name its own preamble no longer declares (`T5`, `C-1`). Both now cross-check
  `SnippetStore.activeByKind(GLOBAL)` first, the identical filter `GlobalsCommand` already
  applies — restated because it was missed twice: **every** caller reading a global's name from
  `KiePackage`, not only the one a story happened to be building at the time, needs this filter,
  and nothing but discipline enforces that.
* **A file this shell writes with `/save <path> <id>` could not always be read back with
  `/open`.** `DrlWriter.write` laid its selected snippets out in the caller's own list order
  within each kind; `SaveCommand.withMentionedSnippets` returns the explicitly named snippet
  first and whatever dependency it pulled in second, so `/save out.drl <id>` for a `Child`
  extending a `Parent` could write `declare Child extends Parent` before `declare Parent` itself
  — a file `/open` then genuinely refuses (`T6`). Fixed in `DrlWriter`, not `SaveCommand`: that
  class's own Javadoc already promises "a fixed file order," so it, not its one caller, is
  responsible for not trusting an unordered input — it now sorts by `SnippetId` within each
  `EXPORT_ORDER` kind before writing.
* **`--drl`'s own startup composition ran before `Shell.disableConfirmations()` was ever
  called, so a confirming command in the file was misreported as an unterminated definition and
  failed startup outright for a script that had no unterminated definition in it at all (`T7`).**
  `ScriptDriver.run` was already calling `disableConfirmations()` before its own first line —
  `DrlShell.call()`'s `--classpath`/`--drl` composition, which runs *before* either driver is
  even built, was not covered by that call at all. Fixed by disabling confirmations
  unconditionally before startup composition runs, in either mode, and adding a new
  `Shell.enableConfirmations()` to reverse it immediately before an interactive session begins —
  a confirmation typed interactively still resolves on the next line exactly as `D-21`
  specifies. A second, independent half of the same finding: `ScriptRunner`'s own end-of-input
  check read `Shell.isPending()`, which is true for *either* a pending snippet buffer or a
  pending confirmation, and reported the fixed "unexpected end of file" wording for both —
  naming the wrong problem whenever the lingering state was actually a confirmation a
  `/command` had asked and nobody could answer. Fixed by tracking, purely for that end-of-input
  decision, whether the last unit to start was a `/command` — a DRL construct's own first line
  never starts with `/`, so this tells the two apart with no new state beyond what `run()`
  already tracked for a different reason, and `replay()` gained the identical tracking to reach
  the same fix.
* **Two smaller crashes, both downstream of the same root cause.** `T8`: `/fire --agenda-group`
  called `session().getAgenda().getAgendaGroup(group).setFocus()` unconditionally once
  `RuleBaseInspector.rules()` confirmed *some* rule declares the group — two different
  authorities (what the `KieBase` declares versus what the live session's own agenda actually
  created) that `T1`'s own reproduction drove apart, reaching a second raw
  `NullPointerException`; now guarded directly. `T9`: `/fire`'s own advertised syntax,
  `/fire [n] [--agenda-group <g>]`, implied the two compose; they never did — `/fire 1
  --agenda-group g` and `/fire --agenda-group g 1` both fail, in different ways.
  `US-22`'s own four scenarios never mention a bound, so *building* the combination would be new
  behaviour needing its own story amendment — narrowing the advertised line to
  `/fire [n] | --agenda-group <g>` needed none, since it only corrects a command surface that
  was already contradicting itself (`P-11`).
* **A fourth round of "a guard written for one path, and a second path that reaches the same
  place."** `T11`: `Shell.dropGlobal` remapped `FactHandleRegistry` after a session replacement
  — closing `S1`'s own silent-ghost hazard for this second caller too — but never accumulated or
  reported the cost, so `C-19`'s re-armed agenda was incurred silently instead of through
  `Outcome.SessionRefreshed`; now wraps exactly as `submitGlobal` already does. `T13`:
  `FactHandleRegistry.idOf` was the one method `S11` left comparing handles by `equals()` rather
  than the identity every sibling method already moved to. `T14`: two `orElseThrow` sites threw
  for a shape their own siblings (`Shell.mapFailure`, `S6`; `DiagnosticMapper.map`'s own
  "unlocated diagnostic" precedent) already degrade for — both now fall back the same way,
  reserving the throw for a genuine, unrecognized path.
* **`T12` is this round's version of `R9`'s own trade, made again for a narrower reason.**
  `installCarryingAgendaGroup`'s failure-path recovery re-inserts every fact into a fresh
  session and mints new `FactHandle`s nothing downstream ever read — unreproduced, per `R9`'s
  own note that this exact disagreement has never been triggered, but real: a rejection there
  left `FactHandleRegistry` silently pointing at a disposed session. Widening
  `BuildResult.Rejected` to carry a remap list would touch every exhaustive `switch` over that
  sealed interface in the codebase for a trigger nobody has produced — instead,
  `RuleBase.lastRejectionRecoveryRemap()` is a narrow side-channel, cleared at the top of every
  `install()` call, that `Shell` reads immediately after any rule-resource build/replace that
  could reach the recovery path and applies to `FactHandleRegistry` silently, the same "argument,
  not a reproduction" standard `R9` itself shipped under.
* **A genuine, more severe, unrelated defect was found and left open — documented, not fixed,
  in `T10`'s own closing note. M11 closed it; see below.** `/delete --all <pattern>`, and by the
  same code path `/update <pattern>`/`/facts <pattern>`, crash with a raw `NullPointerException`
  (`SegmentMemory$SegmentPrototype.getNodesInSegment()` returning `null`) whenever a *different*,
  sibling rule has a live match that has never once had Phreak's own lazy propagation forced —
  not an edge case, ordinary usage. Reproduced independently against the pre-session jar (commit
  `6f148aa`), so it is not a regression M10 introduced. Its guess that this is `C-10`-adjacent was
  right; everything else about the diagnosis was not — it is `C-23`, the throw is in the
  *removal*, and the reach is four commands. See M11.

**M11 (`docs/tasks/M11/`) is complete.** `docs/tasks/M11/post-M10-code-review.adoc` is a fourth
whole-tree scan, asking the same question a fourth time. Three findings, `U1`–`U3`, all fixed. It
closes `T10`'s own open half, and it found a fourth recurring shape — the **inverse** of the one
M5, M8, M9 and M10 each found. Those were all *a guard written for one path, and a second path
that reaches the same place*. This one is **one guard, present and correctly ordered at every
call site, that declined to run**; a scan looking only for missing call sites would never have
found it.

* **`C-23`: a query resource installed while the session holds un-propagated inserts can never
  be removed again — and `C-10`'s own gate is what put it there (`U1`).** `Shell.primeAgendaIfSafe`
  closed `C-10` with an *unbounded* `fireAllRules()`, which genuinely can fire what nobody asked
  for, so it was gated behind `safeToPrimeUnconditionally()` — a text scan that skipped priming
  whenever any live fact's type was so much as mentioned in an active rule. Its own Javadoc named
  the residual gap and priced it: `C-10` stays open in that overlap, a double count, acceptable.
  **The price was wrong.** That overlap is exactly where a query resource gets installed
  un-propagated, and removing one throws a raw `NullPointerException` out of `drools-core` past
  every guard this shell has. Four commands reach it — `/delete --all <pattern>`/`/update
  <pattern>`/`/facts <pattern>` (`T10`'s own three, one code path), `/query <patterns>` (a
  different method), `/drop query "q"` (a *permanent* user-named query, an unrelated command), and
  **`global <type> <name>`, an ordinary definition**, which reaches it only because declaring a
  global rewrites every active *query* resource under the new preamble (`D-3`) and a rewrite is a
  remove-plus-add. `Shell.submitGlobal`'s own Javadoc had argued it needed no priming, correctly,
  about `C-10` — and said nothing about the constraint nobody had measured.
* **Two things about `C-23` that the crash's own stack trace actively misleads about, both
  measured.** *The damage is done at add time, not removal time* — the identical bound-0 flush
  that prevents it entirely when run before the add repairs nothing at all when run before the
  remove, so a fix aimed at the throw site (the obvious place) cannot work. And *it is specific to
  a query* — a rule resource in the byte-for-byte identical position removes cleanly, which is why
  five milestones of installing and removing rules never met it. `QueryResourceRemovalContractTest`
  pins both controls, not just the crash.
* **The fix deleted more than it added, because a bound-zero fire needs no gate.**
  `RuleBase.flushPropagation()` — `session.fireAllRules(0)`, unconditional, at the top of
  `RuleBase.install` — is the whole of it. Measured before the change (`P-3`): a bound-0 fire fires
  nothing; **preserves** the pending activation for a later real fire, across repeated calls, so it
  is emphatically *not* the rejecting `AgendaFilter` that `IncrementalRuleBaseTest
  .RejectingAgendaFilterIsDestructive` pins as destructive and that `primeAgendaIfSafe`'s Javadoc
  rejected for that reason; closes `C-10` exactly as well as an unbounded fire does; and prevents
  `C-23`. With nothing left to guard against, `Shell.primeAgendaIfSafe`,
  `Shell.safeToPrimeUnconditionally` and the `Runnable primeIfSafe` threaded through
  `QueryRunner.run`/`matchFacts`, `PatternAddress.resolve` and four command classes are all gone —
  and `C-10`'s stated residual gap goes with them. **The primitive had been sitting here since M7:**
  `fireAllRules(0)` is the same no-op `/agenda` and `/fire --agenda-group` (`US-22`) already use to
  force propagation, built three milestones before anything connected it to the priming question it
  was already answering.
* **Four existing tests failed on the fix, and every one was pinning the gap as accepted — which
  is the strongest evidence the round produced.** `ShellTest`'s C-10 overlap case asserted `2` for
  a count that is now `1`, under a rationale beginning "the documented, accepted residual gap";
  its real invariant (nothing fires before the author asks) still holds and is still asserted, so
  both hold at once now rather than one at the other's expense. `NamedQueryContractTest`'s two
  "without priming" cases could no longer reproduce the constraint through `RuleBase` — **re-pointed
  at `SessionFixture`, the raw rig, never deleted**: an engine constraint stays characterized for
  the next Drools upgrade even once this project can no longer trigger it, `GlobalContractTest`'s
  own discipline. And `ShellTest.PendingWork.deleteAllByPatternNeverClearsTheFlag` lost an
  `/agenda` call carrying an eleven-line comment explaining that the engine crashes without it.
  **A workaround in a test is a finding nobody wrote down.**
* **The two small ones.** `U2`: neither `Outcome.AgendaGroupFired` nor `AgendaGroupFireFailed` had
  a case in `Shell.updatePendingFlag` — the fifth instance of `S10`'s shape, and the first where
  `default`'s behaviour was already right. Closed as *stated reasoning, not changed behaviour*: a
  grouped fire never drains the whole agenda, so it cannot conclude nothing is pending; reading
  `RuleBase.pendingActivations()` would answer it exactly and is deliberately not done, since that
  field's own comment rejects engine queries and reversing that is a story's call (`P-1`). `U3`:
  `JsonRenderer.renderedMessage`'s `orElseThrow` was justified by a claim that is false —
  `TextRenderer.render` has a second empty path (an `EditSubmitted` whose inner results all render
  empty) with nothing to do with `--quiet`. Unreachable today only because of a three-class chain
  nobody wrote down, and it sits on the render path, **after `Shell.execute` returns, where `R3`'s
  backstop cannot reach**; degraded to `orElse("")`, `T14`'s precedent.

**M12 (`docs/tasks/M12/`) is complete.** `docs/tasks/M12/post-M11-code-review.adoc` is a fifth
whole-tree scan, deliberately weighted toward the files M11's own scan had not read closely.
Three findings, `V1`–`V3`, all fixed. It found a fifth recurring shape: **a lookup that answers a
broader question than its callers are asking, with a caller set that has silently arranged itself
around the wrong answer.**

* **Every construct kind used to supersede every other kind that shared its name (`V1`).**
  `SnippetStore.activeByName` was kind-agnostic — "the currently active snippet by this name,
  regardless of kind" — and all five `Shell.submit*` methods used it to decide whether a
  submission is a *redefinition*. So `rule "Person"`, typed in a session with a declared type
  `Person`, **removed that type's resource**, reported `Replaced rule "Person" [was snippet 1]`,
  and left its live fact rendering as `Person()` with every field gone (`C-16`) — and *without*
  running `C-13`'s retraction sweep, which lives in `submitDeclaration`, a method that path never
  reaches. Four directions reproduce it (rule, query and function over a type; a type over a
  rule), and `/list` hides the victim, so the author cannot see what happened. Fixed by
  `SnippetKind.namespace()` plus a namespace-scoped `activeByName(SnippetKind, String)`.
* **`C-24`: of the ten kind pairs, only two genuinely collide** — `rule`/`query` (`C-15`'s own
  consequence: `KiePackage.getRules()` includes queries) and `declare`/`function` (a DRL
  function compiles to a holder class named after the function). The other eight coexist. The
  rule the fix encodes, stated once in `SnippetKind.namespace()`: **the shell supersedes a name
  exactly when the engine refuses to let two definitions of it coexist, and never otherwise.**
* **The five supersession sites were not the whole fix, and this is the part worth remembering.**
  `activeByName` had four *other* callers — `DropCommand`, `RulesCommand` (twice), `QueryCommand`
  — each resolving a name whose kind it already knew, and each correct only *because* the defect
  made cross-kind coexistence impossible. Scoping supersession alone would have introduced three
  new defects: `/drop rule "Foo"` answering with a type and reporting "no such snippet",
  `/rules "Foo"` printing a type's source as a rule's detail, and `/query big()` falling through
  to the ad-hoc path with `Unable to resolve ObjectType 'big'` — the exact defect `US-23` exists
  to prevent. **When a lookup is narrowed, every caller that was relying on it being wide has to
  move with it, including the ones the finding did not name.**
* **`C-1`'s cold-build trap reached a question with nothing to do with globals, and the first
  measurement for `C-24` was wrong because of it.** A cold `buildAll()` of `declare Foo` beside
  `function int Foo(int)` compiles clean; installed one at a time into a live container the
  engine refuses the pair. Nothing about the cold probe looked suspicious — the wrong answer was
  caught only because a shell-level test built on it failed. **A cold `buildAll()` is not a
  measurement of anything the live path does**, and `CrossKindNameContractTest.ColdBuildDisagrees`
  now pins the discrepancy in the same file as the live measurements so the cheap probe cannot be
  repeated without contradiction.
* **`/save` still wrote a file `/open` refuses, and this time a plain `/save <path>` reached it
  (`V2`).** `T6` (M10) fixed the ordering with a `SnippetId` sort, which is only a *proxy* for
  dependency order: redefining a base type after its subtype gives the active base a higher id,
  so the export wrote `declare Child extends Parent` before `Parent`. Fifth instance of "a guard
  written for one path, and a second path that reaches the same place". **The file itself is
  valid DRL** — measured: DRL is order-independent within one resource — so do not describe it as
  invalid; what refuses it is this project's own `C-7` pre-check, because `/open` submits one
  definition per resource. `DrlWriter.dependencyOrdered` now orders declared types by any
  whole-word mention (covering `extends` and forward field types with one mechanism), cycles
  degrading to id order.
* **One candidate was reproduced and deliberately left unfixed.** `/save <path> <id>` writes an
  unreadable file for a dependency chain deeper than one level — and `US-29`'s own `NOTE`
  sanctions exactly that ("one level only — not transitively"). Changing it is `P-1` behaviour
  needing a story amendment first, so it was excluded rather than folded into `V2`, which it
  superficially resembles.

**M13 (`docs/tasks/M13/`) is complete.** `docs/tasks/M13/post-M12-code-review.adoc` is a sixth
whole-tree scan. Two findings, `W1`–`W2`, both fixed — the smallest round of the series, and the
reason is worth recording as much as the findings are.

* **Its first act was to attack the state space `V1` had just opened, and that found nothing.**
  M12's fix made a declared type and a rule sharing a name reachable for the first time, so every
  command that resolves a name by kind was re-driven against a session holding both — `/drop type
  Person` (with confirmation, and `--force`, retracting the right facts), `/save` + `/open` round
  trip, `/list`, `/types`. All correct. **A fix that widens what a session can hold is exactly
  where the next scan should look first**, and reporting that the widened surface held up is part
  of the result, not an absence of one.
* **Both findings are the shell handing the author back something they did not type, and both
  are silent.** No test fails, nothing throws, nothing is corrupted — which is why six rounds
  went past them. That is a distinct class from everything the earlier scans found (a raw
  throwable; a false report; unused machinery; a gate that declined; a lookup answering too
  broadly), and it is the hardest kind to notice from the code alone: you have to *use* the
  thing.
* **`W1`: Tab completion silently offered nothing whenever a token precedes the pattern slot.**
  `ShellCompleter` routes `/insert`, `/facts`, `/delete` and `/update` to the type/field arm —
  but only `/insert`'s argument *starts* with the pattern. `/update $1 Person(na` derived a type
  name of `"$1 Person"`; `/delete --all Per` derived `"--all Per"`. Neither matches a declared
  type, so the candidate list came back empty — and **an empty candidate list is
  indistinguishable at a prompt from "nothing matches what you typed"**. Fixed with
  `ShellCompleter.patternSlotOf`, a positional strip of a leading `$N` and `--all`, deliberately
  not per-command argument parsing (`D-8` keeps that in each command's own collaborator). A `$N`
  is stripped only when a further token follows, so `/update $1` — still typing the id — is left
  alone.
* **`W2`: a failing `/eval` quoted `D-10`'s own transient-query wrapper back at the author.**
  `/eval nosuchthing` was answered with `Unable to Analyse Expression
  java.util.Collections.singletonList((Object) (nosuchthing))` and a complaint about
  `java.lang.Object.nosuchthing()` — three things the author never typed. Same class of leak
  `US-11b` closed for `/delete` in M7, with the ad-hoc `/query` path *one method away* already
  doing it right. `QueryRunner.evaluate` now builds the wrapper through `evalWrapper` and scrubs
  it from every failure message. **The boundary is the whole point: remove the text this shell
  injected, never touch the compiler's own wording, line or column** (`D-6`). Two tests pull in
  opposite directions — the wrapper is absent, the author's own expression is still present — so
  scrubbing too much fails as loudly as scrubbing too little. One residual is *stated, not
  fixed*: an early parse failure still surfaces `[ERR 101] Line 3:65 ... in query`, which reaches
  `/query` and `/facts` identically and is the compiler's own text about a resource nobody wrote.

**M14 (`docs/tasks/M14/`) is complete.** `docs/tasks/M14/post-M13-code-review.adoc` is a seventh
whole-tree scan. Five findings, `X1`–`X5`, all fixed, and one sentence explains every one of them:
**an engine call this shell makes for a mechanical reason still runs the author's own code.** Six
rounds had hammered on what happens when a snippet does not *compile*; almost nothing had been
asked about what happens when it compiles and then *throws*. The first probe — a function
dividing by zero, called from a constraint — found the round's worst defect immediately. Recorded
as `C-25`, measured against the raw engine (`RuntimeEvaluationFailureContractTest`).

* **A rejected rule was live, fired, and could be neither listed, dropped nor saved (`X1`, a
  direct `P-6` violation).** `container.updateToVersion` — phase two of every install (`D-2`) —
  propagates every live fact into whatever the candidate added, which runs the author's own
  constraint code, and **a promotion that throws still promotes**. `RuleBase.build` wrapped phase
  *one* in a `try/catch` from the beginning (`C-7`'s own thrown `NullPointerException` is why) and
  left phase two bare, because promotion reads as a mechanical step. The throw escaped `build`,
  `install` and `Shell.submitRule` alike, so `install`'s restore-and-compensate — the entire
  mechanism `D-2` documents and `P-6` depends on — never ran, while the promotion it was meant to
  undo already had. The author saw *"an internal error occurred… this is a bug, please report
  it"*, then *"Snippet rejected. Rule base and working memory unchanged"* — over a rule that
  `/rules` listed with `?` for an id, that `/fire` fired, that `/rules <name>` denied existed,
  that `/drop` refused as "no such snippet", that `/save` omitted, and that only `/reset` removed.
  Phase two is caught now, reported as an ordinary `BuildFailure` so the existing rejection path
  runs. **`compensate()` is guarded too, and that half is not padding:** it promotes as well, so
  an *already-live* throwing rule would otherwise make the cleanup throw where the attempt did.
* **A transient query survived its own `finally`, and the `finally` was defeated by the call it
  makes to do the removal (`X2`).** `QueryRunner.run`/`matchFacts` remove their synthetic resource
  in a `finally` whose comment promises *"removed always, including when reading the results
  somehow fails"* — but `ruleBase.remove(path)` reaches `RuleBase.install`, whose first act is
  `flushPropagation()`, and a bound-0 fire *propagates*, so it evaluated the same throwing
  constraint and threw again. The `$adhoc$`/`$addr$` resource then stayed in the rule base for the
  session's life, was counted by `/rules`, and re-threw on every later pattern-addressed command,
  each one leaking another. Against `US-24`'s own *"the temporary query is discarded, leaving no
  snippet behind"*. **`flushPropagation` swallows-and-logs now** — it is a call this shell makes on
  its own initiative, for two engine constraints, and it must never be why an unrelated install or
  removal fails; nothing is lost, since the next real fire propagates the same thing and *does*
  tell the author. Second cause, independent: `run`/`matchFacts` had no `catch` around their
  results read, where `runNamed` and `evaluate` in the same file always had one.
* **`/fire` called the author's own rule a bug in the shell, and threw away everything that had
  already fired (`X3`).** `AgendaInspector.fire` catches `ConsequenceException` (`C-12`) and
  `ConstraintEvaluationException` (`US-11`'s hazard-3 work) — an `eval()` that throws is a third
  shape, a plain `java.lang.RuntimeException` whose message opens with the generated invoker class
  and whose *cause* carries the real message. Neither catch matched, so the exception escaped with
  the `byRule` counts and the capture buffer, both already populated: a rule that fired and
  printed was never reported at all, and its activation was consumed, so re-firing does not
  reproduce it (`P-8`). **Third time this enumeration has been found short, which is why the fix
  is a general catch rather than a third named type** — `AgendaInspector` cannot enumerate what an
  arbitrary rule body raises, and every throw out of `fireAllRules` is by construction the engine
  running the author's code.
* **A DRL function that recurses without a base case ended the process (`X4`).** A
  `StackOverflowError` is not a `RuntimeException`, so it walked past `R3`'s backstop (M8), past
  `ScriptDriver`, past `DrlShell`, out of `main` — every definition and fact gone, exit 1. The
  fifth raw throwable this project has met escaping `Shell.execute` in a shipped release, and the
  first that was not an exception. `Shell.execute` and `AgendaInspector.fire` catch it now,
  **deliberately this one `Error` and not `Error` generally**: a stack overflow is raised at a
  known boundary and leaves the JVM usable once the stack unwinds (measured — the session below
  keeps working), which is not something to assume of an `OutOfMemoryError`.
* **`W2`'s scrub had reached one of `/eval`'s two failure exits (`X5`).** A *runtime* failure
  still quoted the whole `singletonList((Object) (…))` wrapper and `In Rule "$eval$1"` underneath.
  Two more kinds of shell-injected text ride on a runtime failure that a build failure does not
  carry: the synthetic query name (`$adhoc$3`, `$addr$7`, `$eval$1`) and the in-memory resource
  path (`shell/adhoc-3.drl`). One method (`QueryRunner.withoutScaffolding`) at every exit now, and
  `DiagnosticMapper` removes the same resource path from a real snippet's diagnostic while
  **keeping the rule name, which is the author's own** — after `X1` an evaluation failure can
  belong to a different rule than the one just submitted, and naming it is the only clue there is.
  When the wrapper is removed from a line the engine drew a caret under, the caret is *dropped,
  not shifted*: after the edit it cannot honestly claim a position.

Two things from M3 worth knowing before touching the introspection or
confirmation layers again:

* **`RuleBaseInspector`** (`engine` package, `US-28`) is the one place this project casts to
  `RuleImpl` — `kie-api`'s own `Rule` exposes neither salience nor agenda group. Measured
  identical under both engine profiles before that cast was written (`C-15`), guarded by
  `instanceof`, never an unchecked cast. `RuleBase.kiePackage()` centralises the read the same
  way `factType`/`hasRule`/`hasQuery` already do.
* **`D-21`'s pending-confirmation mechanism**: `Shell` holds `Optional<Supplier<Outcome>>`,
  resolved the same `SnippetBuffer`-pending shape a multi-line snippet already is —
  `"yes"`/`"y"` runs it, `"no"`/`"n"`/`/cancel` abandons it, anything else is refused with
  `continueBuffering`'s own wording. Built for `/drop` (`US-27`), reused unchanged by `/save`
  (`US-29`) with its own dedicated `Outcome.OverwriteConfirmationRequired` rather than a
  retrofit of `/drop`'s own `ConfirmationRequired` — the two confirmations show genuinely
  different things and were kept as two shapes.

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
  (`docs/tasks/M6/milestone-review.adoc`), not by any story's own acceptance criteria; `/open`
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

* **`DrlShell.runInteractive` is the only place any of this is wired together, and the wiring
  order is load-bearing.** `LineReaderBuilder` gets a `SessionHistory` (via `.history(...)`) and a
  `ShellCompleter` (via `.completer(...)`) in the same call; `HistoryPersistence.configure(...)`
  runs against the builder *before* `.build()`, because `LineReader.HISTORY_FILE` and its
  siblings are read only at build time. `Terminal.handle(Signal.INT, ...)` (`US-21`'s interrupt
  fragment) is registered separately, on the built `LineReader`'s own terminal, once, before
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

## Before touching the rule-base layer

Read constraints `C-1`–`C-21` in the design document first. Each was found by experiment,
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
  the same container, re-inserting every fact by the same object reference and pairing old and
  new `FactHandle`s *by list position*, never by `equals()` (two handles from different
  sessions can be equal to each other, measured). `C-19`'s re-armed-agenda hazard is the
  unavoidable cost, reported via `Outcome.SessionRefreshed`. **The pre-check that routes a
  resource into this path must scan masked text, never raw text** (M10, `T1`/`T2`) — a rule
  named `"notify when late"`, or one carrying a `//` comment mentioning `when`, defeats an
  unmasked scan for the real header keyword either direction: the attribute goes unseen (this
  crash reappears, permanently) or is wrongly seen (a needless session replacement).
  `RuleBase.hasAgendaGroupAttribute`/`checkExtendsClause` (`C-7`) both scan
  `RuleBase.maskCommentsAndLiterals`'s masked view now, a deliberately independent copy of
  `InputClassifier`'s own masking algorithm.
- **A stale fact handle cannot be retracted** (`C-13`). After a `declare` is replaced,
  `delete(handle)` against a fact of that type returns normally and does nothing. Resolved for
  real callers by `US-14`: `Shell.submitDeclaration` now collects, renders and retracts every
  live fact of *every* declared type *before* attempting the replace, never after.
- **A genuine `declare` change regenerates every declared type's class, not only the one
  changed** (`C-14`) — `RuleBase.replace`'s own full-rebuild strategy (`C-8`'s fix) has this
  as an unavoidable side effect; a byte-identical redeclare, or adding a brand-new type or
  rule, does not have it. This is why `US-14`'s retraction sweeps every declared type rather
  than only the one named in the resubmitted snippet.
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
