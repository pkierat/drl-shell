# Acceptance criteria for US-67, transcribed from its story file under docs/stories/, against a
# real service in its own JVM. The story's "Order" stands for whichever type a scenario needs: here
# Person is the type there are many of, String the type there are few of, and PersonId a type the
# service declares but never holds as a fact. "More facts than the listing budget" is 2010 against
# the budget of 2000.
Feature: List one type's facts without paying for the rest

  Scenario: A narrowed listing costs what it returns
    Given a working service holding 2010 Person facts and the String fact "the one String"
    And the shell is attached to it
    When I type "/facts String"
    Then 1 fact of type "String" is listed
    And no fact it did not list was read

  Scenario: A listing refused for facts I did not ask about
    Given a working service holding 2010 Person facts and the String fact "the one String"
    And the shell is attached to it
    When I type "/facts String"
    Then 1 fact of type "String" is listed

  Scenario: A listing refused for facts I did not ask about, on a quiet service
    Given a quiet service holding 2010 Person facts and the String fact "the one String"
    And the shell is attached to it
    And the shell waits at most "1s" for the service
    When I type "/facts String"
    Then 1 fact of type "String" is listed
    And no fact it did not list was read

  Scenario: The type I named is still too big
    Given a working service holding 2010 Person facts
    And the shell is attached to it
    When I type "/facts Person"
    Then it is refused with "listing 2010 Person facts exceeds this machinery's own per-park budget of 2000 round trips"

  Scenario: A type with nothing live
    Given a quiet service holding 2010 Person facts
    And the shell is attached to it
    And the shell waits at most "1s" for the service
    When I type "/facts PersonId"
    Then no facts are listed

  Scenario: An unnarrowed listing is unchanged
    Given a working service holding 2010 Person facts
    And the shell is attached to it
    When I type "/facts"
    Then it is refused with "listing 2010 facts exceeds this machinery's own per-park budget of 2000 round trips - refused rather than holding the service thread for it"
