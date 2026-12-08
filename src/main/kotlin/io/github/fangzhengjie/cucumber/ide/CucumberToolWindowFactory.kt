package io.github.fangzhengjie.cucumber.ide

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.content.ContentFactory
import io.github.fangzhengjie.cucumber.CucumberIcons
import io.github.fangzhengjie.cucumber.core.GherkinSyntax
import io.github.fangzhengjie.cucumber.core.Language
import java.awt.Color
import javax.swing.Icon
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode

/** Right-hand "Cucumber" tool window: browse, filter, navigate and run features. */
class CucumberToolWindowFactory : ToolWindowFactory, DumbAware {

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val panel = CucumberPanel(project, toolWindow.disposable)
    project.putUserData(PANEL, panel)
    Disposer.register(toolWindow.disposable) { project.putUserData(PANEL, null) }
    val content = ContentFactory.getInstance().createContent(panel.component(), "", false)
    content.preferredFocusableComponent = panel.tree
    toolWindow.contentManager.addContent(content)
    panel.scheduleRefresh()
  }

  companion object {
    // Keywords are classified by GherkinSyntax in the dialect of the # language: header.

    const val TOOL_WINDOW_ID = "Cucumber"
    private val PANEL: Key<CucumberPanel> = Key.create("cucumber.jetbrains.plugin.panel")

    /** Runs a whole feature (`line == 0`) or the scenario starting at a 1-based line. */
    @JvmStatic
    fun run(project: Project, file: VirtualFile, line: Int) {
      val toolWindow =
          ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
      toolWindow.show {
        val panel = project.getUserData(PANEL)
        panel?.runAt(file, line)
      }
    }
  }
}

internal class SimpleAction(
    text: String,
    description: String?,
    icon: Icon?,
    private val runnable: () -> Unit,
    private val enabled: () -> Boolean,
) : DumbAwareAction(text, description, icon) {

  override fun actionPerformed(e: AnActionEvent) {
    runnable()
  }

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabled = enabled()
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}

internal class Renderer : ColoredTreeCellRenderer() {
  /** Per-feature language pills only help when the project mixes step-definition languages. */
  var showLanguage = false

  private fun pill(text: String, attributes: SimpleTextAttributes) {
    append("  ", SimpleTextAttributes.REGULAR_ATTRIBUTES)
    append(" $text ", attributes)
  }

  private fun appendStepText(text: String, plain: SimpleTextAttributes) {
    val pattern = Regex("""<[^<>]+>|"[^"]*"|'[^']*'|\b\d+(?:\.\d+)?\b""")
    var last = 0
    for (match in pattern.findAll(text)) {
      val start = match.range.first
      if (start > last) {
        append(text.substring(last, start), plain)
      }
      append(match.value, PARAMETER)
      last = match.range.last + 1
    }
    if (last < text.length) {
      append(text.substring(last), plain)
    }
  }

  override fun customizeCellRenderer(
      tree: JTree,
      value: Any?,
      selected: Boolean,
      expanded: Boolean,
      leaf: Boolean,
      row: Int,
      hasFocus: Boolean,
  ) {
    val item = if (value is DefaultMutableTreeNode) value.userObject else value
    when (item) {
      is FeatureEntry -> {
        icon = CucumberIcons.CUCUMBER
        append(item.title, FEATURE)
        if (item.language != null && showLanguage) {
          pill(item.language.displayName(), badge(item.language))
        }
        val scenarios = item.scenarios.size
        append(
            "   " +
                item.file.name +
                "  ·  " +
                scenarios +
                (if (scenarios == 1) " scenario" else " scenarios"),
            META,
        )
        if (item.undefined > 0) {
          pill("${item.undefined} undefined", ERROR_PILL)
        }
      }
      is TestEntry -> {
        val undefined = item.steps.count { !it.defined }.toLong()
        icon =
            if (undefined > 0) AllIcons.RunConfigurations.TestError
            else AllIcons.RunConfigurations.TestState.Run
        append(item.name, SCENARIO_NAME)
        for (tag in item.tags) {
          pill(tag, TAG)
        }
        val steps = item.steps.size
        append("   " + steps + (if (steps == 1) " step" else " steps"), META)
        if (undefined > 0) {
          pill("$undefined undefined", ERROR_PILL)
        }
      }
      is StepEntry -> {
        icon = LetterIcon.forKeyword(GherkinSyntax.canonicalStepKeyword(item.keyword), item.defined)
        append(item.keyword + " ", keyword(item.keyword))
        if (item.defined) {
          appendStepText(item.text, SimpleTextAttributes.REGULAR_ATTRIBUTES)
        } else {
          append(item.text, UNDEFINED)
          pill("undefined", ERROR_PILL)
        }
      }
      null -> {}
      else -> append(item.toString())
    }
  }

  companion object {
    private val UNDEFINED =
        SimpleTextAttributes(SimpleTextAttributes.STYLE_WAVED, null, JBColor.RED)
    private val FEATURE = SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, null)
    private val SCENARIO_NAME = SimpleTextAttributes.REGULAR_ATTRIBUTES
    private val TAG =
        SimpleTextAttributes(
            JBColor(0xFFF4D6, 0x4A3F22),
            JBColor(0x8A6500, 0xE3C26B),
            null,
            SimpleTextAttributes.STYLE_SMALLER,
        )
    private val GIVEN = bold(LetterIcon.GIVEN)
    private val WHEN = bold(LetterIcon.WHEN)
    private val THEN = bold(LetterIcon.THEN)
    private val CONJUNCTION = bold(LetterIcon.OTHER)
    private val PARAMETER =
        SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, JBColor(0x0A5FC2, 0x6FA8F0))
    private val META = SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES
    private val ERROR_PILL =
        SimpleTextAttributes(
            JBColor(0xFDE7E7, 0x5A2B2B),
            JBColor(0xC62828, 0xFF8A80),
            null,
            SimpleTextAttributes.STYLE_SMALLER or SimpleTextAttributes.STYLE_BOLD,
        )

    private fun bold(color: JBColor): SimpleTextAttributes =
        SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, color)

    private fun badge(language: Language): SimpleTextAttributes {
      val rgb =
          when (language) {
            Language.JAVA -> intArrayOf(0xB07219, 0xE0A040)
            Language.KOTLIN -> intArrayOf(0x7F52FF, 0xA97BFF)
            Language.GROOVY -> intArrayOf(0x4298B8, 0x6FB8D6)
            Language.SCALA -> intArrayOf(0xC22D40, 0xE06070)
            Language.JAVASCRIPT -> intArrayOf(0x8C7A00, 0xF1E05A)
            Language.PYTHON -> intArrayOf(0x3572A5, 0x6FA8DC)
            Language.RUBY -> intArrayOf(0xA91401, 0xE06666)
            Language.GO -> intArrayOf(0x00838F, 0x00ADD8)
            Language.RUST -> intArrayOf(0x8D4B2A, 0xDEA584)
            Language.CSHARP -> intArrayOf(0x178600, 0x7BC67B)
            Language.CPP -> intArrayOf(0x9C2C5C, 0xF34B7D)
          }
      val light = Color(rgb[0])
      val dark = Color(rgb[1])
      val tint = JBColor(blend(light, Color.WHITE, 0.86f), blend(dark, Color(0x2B2D30), 0.75f))
      return SimpleTextAttributes(
          tint,
          JBColor(light, dark),
          null,
          SimpleTextAttributes.STYLE_SMALLER or SimpleTextAttributes.STYLE_BOLD,
      )
    }

    private fun blend(color: Color, base: Color, amount: Float): Color =
        Color(
            Math.round(color.red * (1 - amount) + base.red * amount),
            Math.round(color.green * (1 - amount) + base.green * amount),
            Math.round(color.blue * (1 - amount) + base.blue * amount),
        )

    private fun keyword(keyword: String): SimpleTextAttributes =
        when (GherkinSyntax.canonicalStepKeyword(keyword)) {
          "given" -> GIVEN
          "when" -> WHEN
          "then" -> THEN
          else -> CONJUNCTION
        }
  }
}
