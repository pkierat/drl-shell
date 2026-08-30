# Acceptance criteria transcribed from docs/user-stories.adoc, US-14 (as amended — see that
# story's own NOTEs, and docs/tasks/M4/open-question-12.adoc for the retirement that replaced
# "A broken redefinition still costs the facts of that type" with "A broken redefinition costs
# nothing").
#
# Only US-14's *type* half is transcribed here, plus "Redefine an import", which US-06 made
# implementable. "Redefine a rule" already shipped with US-08 (define-rules.feature); "History
# is retained" is SnippetStore's own existing bookkeeping, unrelated to working memory.
#
# "The two builds disagree" is deliberately not transcribed here. It is still in
# user-stories.adoc, on purpose — solution-design.adoc's D-5 keeps the narrowed deviation coded
# and reachable in principle, not deleted on the strength of an assumption. But
# docs/tasks/M4/open-question-12.adoc's own spike could not reproduce a disagreement between
# the candidate probe and the live build for a plain `declare` with no globals involved (the one
# confirmed phase-1-vs-phase-2 gap, C-5's own, needs two resources added to a live container at
# different times — a single content-overlay redefinition never does that). The story's own
# stated honesty requirement — "a test must prove the two builds agree" — is met instead by
# RuleBaseTest's RedefinitionProbe suite.
Feature: Redefine a fact type
  As a rule author I want to retype a declared type to correct it, so that I can iterate on
  a definition while keeping the facts I have already set up — and know exactly what happens
  to those facts when I cannot keep them.

  Scenario: Redefine a fact type
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Person(name = \"Bob\", age = 12)"
    When I declare "Person" again:
      """
      declare Person
          name  : String
          age   : int
          email : String
      end
      """
    Then every fact of that type is retracted and listed for re-insertion
    And the shell states that a type change invalidates facts of that type
    And the session stays consistent with the new definition

  Scenario: A genuine redefinition costs every declared type's facts, not only the one named
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a type "Order" has already been declared:
      """
      declare Order
          total : double
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Order(total = 9.99)"
    When I declare "Person" again:
      """
      declare Person
          name  : String
          age   : int
          email : String
      end
      """
    Then facts of both types are retracted and listed
    And the shell states that a type change invalidates them, the same wording either type uses

  Scenario: The shell never invents a fact value
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I declare "Person" again:
      """
      declare Person
          name  : String
          age   : int
          email : String
      end
      """
    Then the retracted value shows only the fields I originally gave it, none defaulted

  Scenario: A broken redefinition costs nothing
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a type "Order" has already been declared:
      """
      declare Order
          total : double
      end
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Order(total = 9.99)"
    When I declare "Person" again:
      """
      declare Person extends NoSuchSupertype
          name : String
          age  : int
      end
      """
    Then the redefinition is rejected and the previous Person definition remains in force
    And every fact of every declared type is still in working memory
    And each is still readable through its handle and still matched by the rules
    And the error is the ordinary compilation diagnostic, with nothing said about lost facts

  # US-06's own C-20: a simple name, once bound by an import, is bound for the life of the
  # session — the binding outlives the resource that created it, and the engine reports the
  # clash late, against whatever rule first uses the name. See US-14's amendment note.
  Scenario: Re-import the same type
    Given "com.acme.pricing.Order" is on the session classpath
    And I type "import com.acme.pricing.Order"
    When I import a type that is already imported
    Then the import is recorded again, superseding the earlier snippet
    And nothing about what that simple name means changes

  Scenario: Rebind a simple name to a different type
    Given "com.acme.pricing.Order" and "com.acme.billing.Order" are both on the session classpath
    And I type "import com.acme.pricing.Order"
    When I import a different type under the same simple name
    Then the shell refuses, naming both types and the earlier snippet
    And what the simple name means is unchanged
    And the shell states that a simple name can be bound only once in a session, and that a fresh session is what rebinds it
