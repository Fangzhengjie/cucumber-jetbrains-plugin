package io.github.fangzhengjie.cucumber.ide

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import javax.swing.JPanel

internal fun CucumberPanel.setUpLayout() {
  // update() runs in the background (BGT): enabled states only read the volatile fields.
  val hasSelection = { selection != null }
  // Until the first scan is done the run actions stay enabled; a click then reports what's
  // missing.
  val canRun = { features.isNotEmpty() || !scanned }

  val runSelected =
      SimpleAction(
          "Run Selected",
          "Run the selected feature or scenario, else the one at the caret (with the tag filter, if any)",
          AllIcons.Actions.Execute,
          { runSelection() },
          canRun,
      )
  val runAll =
      SimpleAction(
          "Run All Features",
          "Run every feature in the project (with the tag filter, if any)",
          AllIcons.Actions.RunAll,
          { runAll() },
          canRun,
      )
  val refreshAction =
      SimpleAction(
          "Refresh", "Rescan .feature files", AllIcons.Actions.Refresh, { refresh() }, { true })
  val expand =
      SimpleAction("Expand All", null, AllIcons.Actions.Expandall, { expandAll() }, { true })
  val collapse =
      SimpleAction("Collapse All", null, AllIcons.Actions.Collapseall, { collapseAll() }, { true })
  val locate =
      SimpleAction(
          "Select Opened File",
          "Select the feature/scenario at the caret",
          AllIcons.General.Locate,
          { locateOpenedFile() },
          { editorFeature },
      )
  val copyAction =
      SimpleAction(
          "Copy Run Command",
          "Copy the command that would run the selection",
          AllIcons.Actions.Copy,
          { copyCommand() },
          canRun,
      )
  val navigate =
      SimpleAction(
          "Jump to Source",
          null,
          AllIcons.Actions.EditSource,
          { navigateSelection() },
          hasSelection)
  val settings =
      SimpleAction(
          "Settings",
          "Cucumber settings",
          AllIcons.General.Settings,
          {
            ShowSettingsUtil.getInstance()
                .showSettingsDialog(project, CucumberConfigurable::class.java)
          },
          { true },
      )

  // Toolbar: run controls, tree controls, then rarely used actions behind a "More" menu.
  val more = DefaultActionGroup("More", true)
  more.templatePresentation.icon = AllIcons.Actions.More
  more.add(copyAction)
  ActionManager.getInstance().getAction("Cucumber.FindUnusedStepDefinitions")?.let { more.add(it) }
  ActionManager.getInstance().getAction("Cucumber.FindUnusedHooks")?.let { more.add(it) }
  more.addSeparator()
  more.add(settings)

  val toolbarGroup = DefaultActionGroup()
  toolbarGroup.add(runSelected)
  toolbarGroup.add(runAll)
  toolbarGroup.addSeparator()
  toolbarGroup.add(refreshAction)
  toolbarGroup.add(expand)
  toolbarGroup.add(collapse)
  toolbarGroup.add(locate)
  toolbarGroup.addSeparator()
  toolbarGroup.add(more)
  val toolbar =
      ActionManager.getInstance().createActionToolbar("CucumberToolWindow", toolbarGroup, true)
  toolbar.setTargetComponent(tree)
  this.toolbar = toolbar

  val goToDefinitionAction =
      SimpleAction(
          "Go to Step Definition",
          "Open the step definition matching this step",
          AllIcons.Gutter.ImplementedMethod,
          { goToDefinition() },
          { (selection as? StepEntry)?.defined == true },
      )
  val copyName =
      SimpleAction("Copy Name", null, AllIcons.Actions.Copy, { copy(selectedName()) }, hasSelection)
  val copyPath =
      SimpleAction(
          "Copy Path",
          null,
          AllIcons.FileTypes.Text,
          {
            val file = selectedFile()
            copy(file?.path)
          },
          hasSelection,
      )
  val reveal =
      SimpleAction(
          "Reveal in Project View",
          null,
          AllIcons.Nodes.Folder,
          { revealInProject() },
          hasSelection,
      )
  val expandSelected =
      SimpleAction("Expand", null, AllIcons.Actions.Expandall, { expandSelection() }, hasSelection)

  // Context menu: only actions about the clicked item.
  val copyGroup = DefaultActionGroup("Copy", true)
  copyGroup.templatePresentation.icon = AllIcons.Actions.Copy
  copyGroup.add(copyName)
  copyGroup.add(copyPath)
  copyGroup.add(copyAction)

  val popup = DefaultActionGroup()
  popup.add(runSelected)
  popup.addSeparator()
  popup.add(navigate)
  popup.add(goToDefinitionAction)
  popup.add(reveal)
  popup.addSeparator()
  popup.add(copyGroup)
  popup.addSeparator()
  popup.add(expandSelected)
  popup.add(collapse)
  PopupHandler.installPopupMenu(tree, popup, "CucumberToolWindowPopup")

  search.addDocumentListener(
      object : DocumentAdapter() {
        override fun textChanged(e: javax.swing.event.DocumentEvent) {
          rebuildTree()
        }
      })
  search.textEditor.emptyText.setText("Filter by name, step, @tag or tag expression")
  summary.foreground = UIUtil.getContextHelpForeground()
  summary.font = JBUI.Fonts.smallFont()
  summary.border = JBUI.Borders.empty(4, 2, 0, 0)

  // The summary gets its own line so the filter keeps its full width in a narrow window.
  val header = JPanel(BorderLayout())
  header.add(search, BorderLayout.NORTH)
  header.add(summary, BorderLayout.SOUTH)
  header.border =
      JBUI.Borders.compound(
          JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(4, 6, 6, 6))

  val top = JPanel(BorderLayout())
  top.add(header, BorderLayout.NORTH)
  top.add(ScrollPaneFactory.createScrollPane(tree, true), BorderLayout.CENTER)

  // Runs go to the standard Run tool window (test tree, rerun, stop).
  panel.setToolbar(toolbar.component)
  panel.setContent(top)
}
