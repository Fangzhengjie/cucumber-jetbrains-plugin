package io.github.fangzhengjie.cucumber.feature

import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.fangzhengjie.cucumber.core.GherkinKeywordType

/**
 * Fixture-level IDE-layer tests: the parser builds [FeatureStep] nodes that carry the keyword, the
 * step text, data-table attachments and the dialect of the file, in English and in a localized
 * dialect.
 */
class FeatureParsingTest : BasePlatformTestCase() {

  private fun parse(text: String): List<FeatureStep> =
      PsiTreeUtil.findChildrenOfType(
          myFixture.configureByText("t.feature", text), FeatureStep::class.java)

  fun testStepsCarryKeywordTextAndTableAttachment() {
    val steps =
        parse(
            "Feature: f\n" +
                "  Scenario: s\n" +
                "    Given a step\n" +
                "      | a | b |\n" +
                "    And another\n" +
                "    When I run\n")
    assertEquals(3, steps.size)
    assertEquals("Given", steps[0].keyword())
    assertEquals("a step", steps[0].stepText())
    assertTrue(steps[0].hasAttachment(FeatureTokenTypes.TABLE))
    assertFalse(steps[1].hasAttachment(FeatureTokenTypes.TABLE))
    assertEquals("given", steps[1].effectiveKeyword())
    assertEquals("when", steps[2].effectiveKeyword())
  }

  fun testLocalizedKeywordsResolveThroughTheDialect() {
    val steps = parse("# language: zh-CN\n功能: f\n  场景: s\n    假如 一个步骤\n    而且 另一个\n")
    assertEquals(2, steps.size)
    assertEquals("假如", steps[0].keyword())
    assertEquals(GherkinKeywordType.GIVEN, steps[0].keywordType())
    assertEquals("given", steps[1].effectiveKeyword())
  }
}
