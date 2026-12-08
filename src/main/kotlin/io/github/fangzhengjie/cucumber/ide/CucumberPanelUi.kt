package io.github.fangzhengjie.cucumber.ide

import com.intellij.execution.ExecutionException
import com.intellij.icons.AllIcons
import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeUIHelper
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.fangzhengjie.cucumber.CucumberIcons
import io.github.fangzhengjie.cucumber.core.FeatureOutline
import io.github.fangzhengjie.cucumber.core.GherkinKeywordType
import io.github.fangzhengjie.cucumber.core.GherkinSyntax
import io.github.fangzhengjie.cucumber.core.Language
import io.github.fangzhengjie.cucumber.core.Outlines
import io.github.fangzhengjie.cucumber.core.TagExpressions
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.EnumMap
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.Timer
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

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
      SimpleAction(
          "Collapse All", null, AllIcons.Actions.Collapseall, { collapseAll() }, { true })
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
  ActionManager.getInstance().getAction("Cucumber.FindUnusedStepDefinitions")?.let {
    more.add(it)
  }
  ActionManager.getInstance().getAction("Cucumber.FindUnusedHooks")?.let {
    more.add(it)
  }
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
      SimpleAction(
          "Copy Name", null, AllIcons.Actions.Copy, { copy(selectedName()) }, hasSelection)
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
      SimpleAction(
          "Expand", null, AllIcons.Actions.Expandall, { expandSelection() }, hasSelection)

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

