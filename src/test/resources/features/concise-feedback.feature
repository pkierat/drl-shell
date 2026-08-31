# Acceptance criteria transcribed from docs/user-stories.adoc, US-36 (as amended by
# docs/tasks/M7/us-36.adoc — the "Distinguish channels" NOTE defining what a channel is).
#
# Four of these five scenarios already passed by accretion across six milestones, proven by
# other stories' own suites rather than this story's own — this feature is what makes each pass
# *because US-36 says so*, not by inference. "Distinguish channels" is the one this task's own
# implementation makes newly true.
Feature: Get concise feedback for every command
  As a rule author I want each command to tell me plainly what it did, so that I always know
  the session's state without having to interrogate it.

  Scenario: Confirm every mutation
    When I enter a complete "declare" block:
      """
      declare Person
          name : String
          age  : int
      end
      """
    Then a single line states what changed, naming Person

  Scenario: Distinguish channels
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a rule "greet" already exists:
      """
      rule "greet"
      when
          $p : Person(age >= 18)
      then
          System.out.println("hello, " + $p.getName());
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    Then a shell message carries none of the Warning:, Error: or > markers
    When I type "/delete Person(age > 999)"
    Then a warning carries the Warning: marker
    When I type "rule \"bad\" when Ghost() then end"
    Then an error carries the Error: marker
    When I type "/fire"
    Then consequence output carries the > marker, before the fired-count summary
    And every marker survives with colour disabled

  Scenario: Report a no-op as such
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/delete Person(age > 999)"
    Then that is reported as a no-op, not as a success and not as an error

  Scenario: Never claim more than happened
    Given a file "rules.drl" containing:
      """
      declare Person
          age : int
      end

      declare Broken
          age : notAType
      end
      """
    When I open "rules.drl"
    Then the report states exactly one succeeded and one failed, naming the failure

  Scenario: Quiet mode
    When I enter a complete "declare" block:
      """
      declare Person
          name : String
          age  : int
      end
      """
    Then the confirmation is suppressed under --quiet
    When I type "rule \"bad\" when Ghost() then end"
    Then the error is not suppressed under --quiet
