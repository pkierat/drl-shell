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
#
# "Reject a handle whose fact a rule's consequence retracted" is the story's own "Reject an
# unknown handle" scenario applied to the case its wording covers and its only instance did not:
# an id "that is not live" because a rule deleted the fact, rather than one never assigned. That
# path threw a raw NullPointerException out of FactCodec and terminated the shell. Found driving
# the shaded jar while building D-22; fixed as its own change.
#
# The two "Deleting everything ..." scenarios below sharpen the story's own "Delete everything"
# scenario — "working memory is emptied and the number of retracted facts is reported" — against
# the two states in which /delete --all got both halves wrong, because it treated
# FactHandleRegistry rather than the session as the authority on what is in working memory: a
# registry entry whose fact a consequence retracted was counted as retracted, and a fact a
# consequence inserted was neither counted nor deleted. Same change as the two rejection
# scenarios above, same root cause.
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

  Scenario: Reject a handle whose fact a rule's consequence retracted
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Person(name = \"Bob\", age = 12)"
    And a rule "reap" already exists:
      """
      rule "reap"
      when
          $p : Person(age > 18)
      then
          delete($p);
      end
      """
    And I type "/fire"
    When I type "/delete $1"
    Then an error is reported and no other fact is affected

  Scenario: Deleting everything counts only the facts still live
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Person(name = \"Bob\", age = 12)"
    And a rule "reap" already exists:
      """
      rule "reap"
      when
          $p : Person(age > 18)
      then
          delete($p);
      end
      """
    And I type "/fire"
    When I type "/delete --all"
    Then 1 fact is reported retracted and working memory is empty

  Scenario: Deleting everything includes a fact a rule inserted
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And a rule "spawn" already exists:
      """
      rule "spawn"
      when
          Person(name == "Ann")
      then
          insert(new Person("Kid", 3));
      end
      """
    And I type "/fire"
    When I type "/delete --all"
    Then 2 facts are reported retracted and working memory is empty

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
