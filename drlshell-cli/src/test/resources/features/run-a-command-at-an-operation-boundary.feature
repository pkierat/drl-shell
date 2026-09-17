# US-61: Run a command at an operation boundary.
#
# The real trigger - the target actually reaching the boundary while this shell waits - is
# drlshell-jdi's own AwaitBoundaryIT: a fake connector has no operation boundary to reach
# (T-9's own instruction). This suite proves the command-layer half against the fake connector,
# scripting Engine#await's own answer per scenario.

Feature: Run a command at an operation boundary
  As a rule author watching a live service, I want a single command that arms itself against a
  named moment in the engine's own operation cycle and runs exactly when that moment arrives, so
  that I can see what a fire or an insert actually produced without racing it by hand.

  Background:
    Given a service I am attached to

  Scenario: A read armed after the boundary runs once triggered
    When I run "/facts --wait 30s --after=fire"
    Then the command answers with the reading, not refused

  Scenario: A read armed before the boundary runs once triggered
    When I run "/facts --wait 30s --before=fire"
    Then the command answers with the reading, not refused

  Scenario: A wait that elapses with no trigger reports plainly
    Given the service will not trigger the next wait
    When I run "/facts --wait 30s --after=fire"
    Then it reports that nothing was triggered

  Scenario: A script with no explicit --wait is refused
    Given nobody is present to answer a confirmation
    When I run "/facts --after=fire"
    Then it is refused, naming that a script needs an explicit --wait

  Scenario: Unavailable where there is no operation to hang on
    Given I switch to the local session and declare a type
    When I run "/facts --wait 30s --after=fire"
    Then it is refused, naming that this attachment does not support it
