# Acceptance criteria for US-63, adapted from its story file under docs/stories/ - "Given I have
# typed X, When I press Tab" is folded into one "When I complete X" step, the same kind of
# deliberate substitution tab-completion.feature's own header already documents.

Feature: Complete a command's options with Tab

  Scenario: Complete an option
    When I complete "/fire --"
    Then "--force" is among the candidates
    And "--agenda-group" is among the candidates

  Scenario: Complete a partially typed option
    When I complete "/delete --f"
    Then "--force" is among the candidates

  Scenario: A command with no options of its own offers none
    # /types declares no option of its own - --session is still offered, since that belongs to
    # the router rather than to any command (its own scenario, above), and is the one candidate
    # legitimately present here.
    When I complete "/types --"
    Then "--force" is not among the candidates
    And "--wait" is not among the candidates

  Scenario: An option already on the line is not offered again
    When I complete "/delete --force --"
    Then "--all" is among the candidates
    And "--force" is not among the candidates

  Scenario: The session address is offered only where it is accepted
    When I complete "/facts --"
    Then "--session" is among the candidates

  Scenario: The session address is refused on a shell-scoped command
    When I complete "/history --"
    Then "--session" is not among the candidates

  Scenario: An option the addressed session cannot honour is not offered
    When I complete "/facts --"
    Then "--wait" is not among the candidates

  Scenario: The same option is offered once the addressed session can honour it
    Given a service holding a fact "Ann"
    When I attach to the service
    And I switch to session "2"
    And I complete "/facts --"
    Then "--wait" is among the candidates

  Scenario: Completing an argument is unaffected
    Given the session holds:
      """
      declare Person
          name : String
      end
      """
    When I complete "/insert Pers"
    Then "Person" is among the candidates
