package io.github.fangzhengjie.cucumber.feature

import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fixture-free IDE-layer unit tests: the lexer classifies steps, data tables and comments, in
 * English and in the dialect of the `# language:` header, without emitting bad characters.
 */
class FeatureLexerTest {

  private fun lex(text: String): List<Pair<IElementType, String>> {
    val lexer = FeatureLexer()
    lexer.start(text, 0, text.length, lexer.startState)
    val tokens = ArrayList<Pair<IElementType, String>>()
    var guard = 0
    while (guard++ < 4096) {
      val type = lexer.tokenType ?: break
      tokens.add(type to text.substring(lexer.tokenStart, lexer.tokenEnd))
      lexer.advance()
    }
    return tokens
  }

  private fun types(text: String): List<IElementType> = lex(text).map { it.first }

  @Test
  fun stepsDataTablesAndCommentsAreTokenized() {
    val types =
        types("Feature: f\n  Scenario: s\n    Given a step\n      | a | b |\n    # comment\n")
    assertTrue(FeatureTokenTypes.STEP_KEYWORD in types, "step keyword")
    assertTrue(FeatureTokenTypes.TABLE in types, "table pipe")
    assertTrue(FeatureTokenTypes.TABLE_CELL in types, "table cell")
    assertTrue(FeatureTokenTypes.COMMENT in types, "comment")
    assertEquals(0, types.count { it == TokenType.BAD_CHARACTER }, "bad characters")
  }

  @Test
  fun dialectKeywordsAreLexedWithTheirOwnLanguage() {
    val types = types("# language: zh-CN\n功能: f\n  场景: s\n    假如 一个步骤\n")
    assertTrue(FeatureTokenTypes.STEP_KEYWORD in types, "zh step keyword")
    assertEquals(0, types.count { it == TokenType.BAD_CHARACTER }, "bad characters")
  }

  @Test
  fun descriptionLinesStartingWithALowerCaseKeywordAreText() {
    val tokens = lex("Feature: f\n  but only admins can see it\n  Scenario: s\n    Given a step\n")
    assertEquals(
        listOf("Given"),
        tokens.filter { it.first == FeatureTokenTypes.STEP_KEYWORD }.map { it.second },
        "only the real step keyword")
    assertTrue(
        tokens.any { it.first == FeatureTokenTypes.TEXT && it.second.startsWith("but only") },
        "the description line is text")
  }

  @Test
  fun joinedTagsAreSeparateTokens() {
    val tags =
        lex("@a@b @c#2 #note\nFeature: f\n")
            .filter { it.first == FeatureTokenTypes.TAG }
            .map { it.second }
    assertEquals(listOf("@a", "@b", "@c#2"), tags, "tags")
  }
}
