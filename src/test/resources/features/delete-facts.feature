# Acceptance criteria transcribed from docs/user-stories.adoc, US-18 (as amended by task T1,
# docs/tasks/M2/us-18.adoc).
#
# The story's own "Delete by fact handle id" scenario asks that "the id is not reused" — proven
# below not by inspecting FactHandleRegistry directly (this suite drives Shell.execute only,
# D-7) but by inserting again after the delete and confirming the new fact gets a fresh id
# rather than the one just freed.
#
# Two scenarios below are not in the story's own Gherkin: "one bad id among several rejects the
# whole batch" and "--all preserves every definition". Both are task T5's own regression
# coverage (docs/tasks/M2/us-18.adoc), the direct US-18 analogue of insert-facts.feature's own
# "one bad value in a multi-insert rejects all of them".
Feature: Delete a fact
  As a rule author I want to retract a fact, so that I can check that rules stop matching once
  the fact is gone.

  Scenario: Delete by fact handle id
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/delete $1"
    Then the fact is retracted and the deletion is confirmed with the fact's summary
    And the id is not reused

  Scenario: Delete several handles
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Person(name = \"Bob\", age = 12)"
    And I type "/insert Person(name = \"Cid\", age = 40)"
    When I type "/delete $1 $3"
    Then both facts are retracted and each is confirmed
    And the fact named by neither id is still live

  Scenario: Delete everything
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Person(name = \"Bob\", age = 12)"
    When I type "/delete --all"
    Then working memory is emptied and the number of retracted facts is reported
    And all definitions remain in force

  Scenario: Reject an unknown handle
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/delete $99"
    Then an error is reported and no other fact is affected

  Scenario: One bad id among several rejects the whole batch
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/delete $1 $99"
    Then an error is reported and no other fact is affected
    And the fact named by the good id is still live

  Scenario: Delete-all preserves every definition
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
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
    When I type "/delete --all"
    And I type "/insert Person(name = \"Cid\", age = 40)"
    And I type "/fire"
    Then the rule "adult" still fires against the newly inserted fact
