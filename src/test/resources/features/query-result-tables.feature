# Acceptance criteria transcribed from docs/user-stories.adoc, US-25 (as amended by task T1,
# docs/tasks/M1/us-25.adoc): the exact wording of each Then step below is the story's own.
#
# Exact rendered text - column alignment, the ellipsis, "column: value" spacing - is
# TextRendererTest's own job (US-25 task T6), the same split US-24 task T7 already established:
# this suite's job is proving the real /query command reaches the right layout and data, not
# re-proving character-for-character formatting a second time at this level.
Feature: Read query results as a table
  As a rule author I want query output that is easy to read in a terminal, so that I can scan
  many rows without reformatting anything by hand.

  Scenario: Aligned columns
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(age = 30)"
    And I type "/insert Person(name = \"Ann\", age = 31)"
    When I type "/query Person($n : name, $a : age)"
    Then columns are aligned, headed by the bound variable names, in declaration order
    And values are rendered compactly, strings quoted and nulls shown as "null"

  Scenario: Empty result
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/query Person(age > 999)"
    Then the shell prints "0 row(s)" and the column headers, and no table body

  Scenario: Wide values
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx\", age = 30)"
    When I type "/query Person($n : name)"
    Then it is truncated with an ellipsis
    And "/query --wrap" or "/query --vertical" shows it in full

  Scenario: One row per record
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Ann\", age = 31)"
    When I pass "--vertical"
    Then each row is printed as "column: value" lines separated by a blank line

  Scenario: Deterministic ordering
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type "/insert Person(name = \"Zed\", age = 30)"
    And I type "/insert Person(name = \"Ann\", age = 30)"
    And I type "/insert Person(name = \"Mia\", age = 30)"
    When I run the same query twice against unchanged working memory
    Then the rows appear in the same order both times
