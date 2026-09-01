# Acceptance criteria transcribed from docs/user-stories.adoc, US-20 (as amended by task T1).
#
# "Filter by pattern" - deferred at T1 to US-24, which builds the QueryRunner a full constraint
# needs - is transcribed below at last, built as US-11b/D5 (docs/tasks/M7/us-11b.adoc): the
# handoff US-20's own T1 amendment named, six milestones later.
#
# The story's own "List all facts" scenario mixes two distinct preconditions under one "When"
# - facts present, and an empty working memory - the same way insert-facts.feature's own
# header already explains for a comparable case ("Reject an unknown type or field"). Split
# into two scenarios here, each keeping the story's own "Then" wording for the case it covers.
#
# "Filter by an unknown type"'s own "Then an error names the type" is reworded below to "the
# shell reports an error naming the unknown type": that exact phrase is already bound, in
# InsertFactsSteps, to an assertion on Outcome.Rejected. /facts reports an unknown type as a
# NoOp instead (US-20 task T1's own decision) - a different Outcome shape - so reusing the
# identical wording would invoke the wrong step definition rather than colliding at all.
#
# "A rendered fact can be fed straight back in"'s own "/update $1 <value> is a no-op" cannot
# be driven yet - /update does not exist until US-17. Verified instead, per US-20 task T6's
# own note, by pasting the same text into a second /insert and confirming it constructs an
# equivalent fact; the /update half is left as a forward reference, not transcribed here.
Feature: List working memory
  As a rule author I want to see exactly what is in working memory, so that I can tell
  whether a rule failed to match or the fact was never there.

  Scenario: List all facts
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Person(name = \"Bob\", age = 12)"
    When I type "/facts"
    Then every live fact is listed with its handle id, type and field values
    And the total count is printed

  Scenario: An empty working memory is reported as "no facts"
    When I type "/facts"
    Then the shell prints "no facts"

  Scenario: Filter by type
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
          buyer : String
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Order(buyer = \"Ann\")"
    When I type "/facts Person"
    Then only Person facts are listed

  Scenario: Filter by an unknown type
    When I type "/facts Ghost"
    Then the shell reports an error naming the unknown type

  Scenario: Filter by pattern
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 12)"
    And I type "/insert Person(name = \"Bob\", age = 30)"
    When I type "/facts Person(age < 18)"
    Then only the matching fact is listed

  Scenario: Inspect one fact in full
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/facts $1"
    Then every field of that fact is shown, one per line, with declared types

  Scenario: A rendered fact can be fed straight back in
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    When I type "/facts $1"
    Then the fact is also shown in the notation /insert and /update accept
    And that text fed back into /insert adds an equivalent fact

  Scenario: Inspect a fact id that does not exist
    When I type "/facts $99"
    Then the shell reports that no such fact exists

  Scenario: A fact inserted by a rule's own consequence is listed too
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a type "Adult" has already been declared:
      """
      declare Adult
      end
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
          insertLogical(new Adult());
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/fire"
    When I type "/facts"
    Then the logically-inserted fact is listed, with a handle id of its own
