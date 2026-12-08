package io.github.fangzhengjie.cucumber.ide

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.usageView.UsageInfo
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.UsageTarget
import com.intellij.usages.UsageViewManager
import com.intellij.usages.UsageViewPresentation

/**
 * The hooks whose tag expression selects no scenario in the project: dead test setup, listed in
 * the Find tool window like [UnusedStepDefinitions] does for steps.
 */
object UnusedHooks {

  /** Finds the unused hooks under a cancellable progress and shows them in the Find tool window. */
  fun show(project: Project) {
    val found =
        stepReadAction(project, "Finding unused Cucumber hooks...") {
          val usages = StepUsageIndex.get(project)
          usageInfos(usages.unusedHooks()) to usages.index.hooks.size
        }
            ?: return
    val (infos, total) = found
    if (infos.isEmpty()) {
      notify(project, "No unused hooks ($total checked)", NotificationType.INFORMATION)
      return
    }
    val presentation = UsageViewPresentation()
    presentation.setTabText("Unused Hooks")
    presentation.setToolwindowTitle("Unused Hooks")
    presentation.setTargetsNodeText("Unused hooks")
    presentation.setCodeUsagesString("${infos.size} unused of $total hooks")
    presentation.setOpenInNewTab(false)
    presentation.setUsageTypeFilteringAvailable(false)
    UsageViewManager.getInstance(project)
        .showUsages(
            UsageTarget.EMPTY_ARRAY,
            infos.map { UsageInfo2UsageAdapter(it) }.toTypedArray(),
            presentation)
  }

  /** Usages (in the Find tool window sense) at the tag expression of each hook. */
  fun usageInfos(hooks: List<StepIndex.Hook>): List<UsageInfo> {
    val infos = ArrayList<UsageInfo>()
    for (hook in hooks) {
      ProgressManager.checkCanceled()
      val file = hook.file.viewProvider.virtualFile
      if (!file.isValid) {
        continue
      }
      val text = file.viewProvider.contents.toString()
      val start = hook.info.offset
      val end = if (hook.info.end > start) hook.info.end else start + 1
      if (start in 0 until text.length) {
        infos.add(UsageInfo(file, start, minOf(end, text.length)))
      }
    }
    return infos
  }

  private fun notify(project: Project, content: String, type: NotificationType) {
    NotificationGroupManager.getInstance()
        .getNotificationGroup("Cucumber Step Definitions")
        .createNotification(content, type)
        .notify(project)
  }
}

/** Lists the project's unused hooks in the Find tool window. */
class FindUnusedHooksAction : AnAction(), DumbAware {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(event: AnActionEvent) {
    event.presentation.isEnabledAndVisible = event.project != null
  }

  override fun actionPerformed(event: AnActionEvent) {
    UnusedHooks.show(event.project ?: return)
  }
}