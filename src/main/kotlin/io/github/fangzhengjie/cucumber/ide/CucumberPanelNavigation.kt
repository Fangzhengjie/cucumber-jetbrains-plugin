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

internal fun CucumberPanel.navigateSelection() {
  var file: VirtualFile? = null
  var line = 0
  when (val value = selectedValue()) {
    is FeatureEntry -> {
      file = value.file
      line = value.line
    }
    is TestEntry -> {
      file = value.file
      line = value.line
    }
    is StepEntry -> {
      file = value.file
      line = value.line
    }
  }
  if (file != null && file.isValid) {
    OpenFileDescriptor(project, file, line, 0).navigate(true)
  }
}

internal fun CucumberPanel.selectedFile(): VirtualFile? =
    when (val value = selectedValue()) {
      is FeatureEntry -> value.file
      is TestEntry -> value.file
      is StepEntry -> value.file
      else -> null
    }

internal fun CucumberPanel.selectedName(): String? =
    when (val value = selectedValue()) {
      is FeatureEntry -> value.title
      is TestEntry -> value.name
      is StepEntry -> value.keyword + " " + value.text
      else -> null
    }

internal fun CucumberPanel.goToDefinition() {
  val step = selectedValue() as? StepEntry ?: return
  val matches = StepNavigation.definitions(project, step.matchText, step.effectiveKeyword)
  val path = tree.selectionPath
  val bounds = if (path == null) null else tree.getPathBounds(path)
  val where =
      if (bounds == null) null
      else RelativePoint(tree, Point(bounds.x, bounds.y + bounds.height))
  if (!StepNavigation.navigate(project, matches, where)) {
    navigateSelection()
  }
}

internal fun CucumberPanel.copy(text: String?) {
  if (text != null) {
    CopyPasteManager.getInstance().setContents(StringSelection(text))
  }
}

internal fun CucumberPanel.revealInProject() {
  val file = selectedFile()
  if (file != null && file.isValid) {
    ProjectView.getInstance(project).select(null, file, true)
  }
}

internal fun CucumberPanel.expandSelection() {
  val path = tree.selectionPath
  if (path == null) {
    expandAll()
    return
  }
  val node = path.lastPathComponent as DefaultMutableTreeNode
  for (element in node.depthFirstEnumeration()) {
    val child = element as DefaultMutableTreeNode
    if (!child.isLeaf) {
      tree.expandPath(TreePath(child.path))
    }
  }
}

internal fun CucumberPanel.locateOpenedFile() {
  val editor = project.getService(FileEditorManager::class.java).selectedTextEditor ?: return
  val file = FileDocumentManager.getInstance().getFile(editor.document)
  if (file != null) {
    selectFile(file, editor.caretModel.logicalPosition.line)
  }
}

internal fun CucumberPanel.selectFile(file: VirtualFile, line: Int) {
  for (i in 0 until root.childCount) {
    val featureNode = root.getChildAt(i) as DefaultMutableTreeNode
    if ((featureNode.userObject as FeatureEntry).file != file) {
      continue
    }
    var target = featureNode
    if (line >= 0) {
      for (j in 0 until featureNode.childCount) {
        val testNode = featureNode.getChildAt(j) as DefaultMutableTreeNode
        if ((testNode.userObject as TestEntry).line <= line) {
          target = testNode
        }
      }
      if (target !== featureNode) {
        for (k in 0 until target.childCount) {
          val stepNode = target.getChildAt(k) as DefaultMutableTreeNode
          if ((stepNode.userObject as StepEntry).line == line) {
            target = stepNode
            break
          }
        }
      }
    }
    val path = TreePath(target.path)
    tree.selectionPath = path
    tree.scrollPathToVisible(path)
    return
  }
}

