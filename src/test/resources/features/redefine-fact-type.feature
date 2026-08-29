# Acceptance criteria transcribed from docs/user-stories.adoc, US-14 (as amended — see that
# story's own NOTEs, and the milestone plan's <<p6-tension>> for the design decision behind
# the scenario below that deliberately does not fully honor P-6).
#
# Only US-14's *type* half is transcribed here. "Redefine a rule" already shipped with US-08
# (define-rules.feature); "Redefine an import" needs US-06, which does not exist yet; "History
# is retained" is SnippetStore's own existing bookkeeping, unrelated to working memory.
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

  Scenario: A broken redefinition still costs the facts of that type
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
      declare Person extends NoSuchSupertype
          name : String
      end
      """
    Then the redefinition is rejected and the previous Person definition remains in force
    And the facts of that type are retracted anyway, and listed for re-insertion
    And the shell states plainly that this command could not fully honor its usual guarantee that a rejected snippet leaves working memory untouched
