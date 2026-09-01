# Acceptance criteria transcribed from docs/user-stories.adoc, US-21 (as amended by task T1,
# docs/tasks/M1/us-21.adoc).
#
# "Runaway rules can be interrupted" is built, but not transcribed here: it is entirely
# behaviour above Shell.execute (D-7) - a real Terminal, a real signal handler, a real second
# thread calling KieSession.halt() while /fire blocks the first - none of which ShellFixture
# can reach any more than it can reach a keypress or a subprocess (US-13's/US-31's own "why no
# Cucumber feature" reasoning). InteractiveDriverTest's own
# ctrlCDuringARunawayFireHaltsTheEngineAndReportsThePartialCount is this scenario's acceptance
# proof instead: a real InteractiveDriver, a real dumb Terminal, a real genuinely-looping rule,
# interrupted from another thread, reporting the interruption and the true partial count, with
# the session still usable afterward.
#
# "Pending work is visible" is not transcribed here either: its detection half needs nothing
# this story doesn't already build, but its display half means changing the prompt string or
# InteractiveDriver's empty-line handling, which no story before this one has touched. Deferred
# to whichever story next touches the prompt.
#
# "with a stack trace on request" (A consequence throws) is deferred in its own scenario below:
# this version's command surface has no flag or follow-up command to make that request with,
# so only the rule name and the exception's message are asserted.
#
# "Nothing to fire"'s own "Then the shell reports ..." is reworded below to "the shell prints
# ...": that exact phrase is already bound, in InsertFactsSteps, to an exact-text assertion on
# the rendered Outcome - the same reuse-driven rewording list-working-memory.feature's own
# header already explains for a comparable case.
#
# The last scenario is not one of the story's own five: it re-proves, through the real /fire
# command rather than the raw-session workaround, the C-10 regression US-21 task T2 resolved in
# Shell.submitRule - the story's whole reason to name C-10 explicitly in the first place.
#
# "An invalid bound is rejected..." is likewise not one of the story's own five: milestone review
# finding F5 found /fire's argument parsing had no test at any level, at this layer or any other
# - added here, alongside ShellTest.Fire, to close that gap.
Feature: Fire the rules
  As a rule author I want rules to run only when I say so, so that I control exactly which
  state the engine sees and can set up a scenario in several steps.

  Scenario: Fire all rules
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
          System.out.println($p.getName() + " is an adult");
      end
      """
    And I type "/insert Person(name = \"Anna\", age = 30)"
    When I type "/fire"
    Then fireAllRules is called on the session
    And the number of activations fired is reported, with a per-rule breakdown
    And any output produced by consequences appears in the terminal

  Scenario: Nothing to fire
    When I type "/fire" with no eligible activations
    Then the shell prints "0 rule(s) fired"

  Scenario: An invalid bound is rejected, never silently treated as unbounded
    When I type "/fire abc"
    Then the shell prints "Warning: 'abc' is not a valid activation bound - expected a non-negative integer"

  Scenario: Bound the number of activations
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
          // observed through the fired count alone; no consequence output needed here
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Person(name = \"Bob\", age = 40)"
    When I type "/fire 1"
    Then at most 1 activations fire
    And the shell states whether the limit was reached and activations remain
    When I type "/fire"
    Then the remaining activation fires, proving nothing was silently lost

  Scenario: A consequence throws
    Given a type "Counter" has already been declared:
      """
      declare Counter
          value : int
      end
      """
    And a rule "increment" already exists:
      """
      rule "increment"
          salience 20
      when
          $c : Counter(value == 0)
      then
          modify($c) { setValue(1) }
      end
      """
    And a rule "boom" already exists:
      """
      rule "boom"
          salience 10
      when
          Counter(value == 1)
      then
          throw new IllegalStateException("kaboom");
      end
      """
    And I type "/insert Counter(value = 0)"
    When I type "/fire"
    Then the rule name and the exception message are reported
    And the facts already modified by earlier activations keep their state
    And the session remains usable

  Scenario: A fact inserted before its rule still fires exactly once (C-10, task T2)
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
          System.out.println($p.getName() + " is an adult");
      end
      """
    When I type "/fire"
    Then "adult" fires exactly 1 time
