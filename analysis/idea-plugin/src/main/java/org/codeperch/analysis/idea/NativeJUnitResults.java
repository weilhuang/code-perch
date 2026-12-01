package org.codeperch.analysis.idea;

import com.intellij.execution.testframework.sm.runner.SMTRunnerEventsAdapter;
import com.intellij.execution.testframework.sm.runner.SMTestProxy;
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView;
import com.intellij.execution.testframework.sm.runner.ui.TestResultsViewer;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import org.codeperch.analysis.core.RunLedger;
import org.jetbrains.annotations.NotNull;

/** 将测试窗口的完成事件与其原生进程对象核对。只读取状态和计数。 */
public final class NativeJUnitResults extends SMTRunnerEventsAdapter {
    private final Project project;

    public NativeJUnitResults(Project project) {
        this.project = project;
    }

    @Override
    public void onTestingFinished(@NotNull SMTestProxy.SMRootTestProxy root) {
        // 运行器的项目事件先于结果面板收到完成回调。
        ApplicationManager.getApplication().invokeLater(() -> observe(root), project.getDisposed());
    }

    private void observe(SMTestProxy.SMRootTestProxy root) {
        var session = project.getServiceIfCreated(LocalRunSession.class);
        var manager = RunContentManager.getInstanceIfCreated(project);
        if (session == null || !session.observing() || manager == null) return;
        for (var descriptor : manager.getRunContentDescriptors()) {
            var handler = descriptor.getProcessHandler();
            if (handler == null
                    || !(descriptor.getExecutionConsole() instanceof SMTRunnerConsoleView console))
                continue;
            var launch = LocalJavaLaunches.launch(handler);
            var model = console.getResultsViewer();
            if (launch == null
                    || launch.entry() != RunLedger.Entry.NATIVE_JUNIT
                    || descriptor.getExecutionId() != launch.executionId()
                    || model == null
                    || model.getTestsRootNode() != root
                    || root.getHandler() != null && root.getHandler() != handler) continue;
            if (model.isRunning()) {
                model.addEventsListener(
                        new TestResultsViewer.EventsListener() {
                            @Override
                            public void onTestingFinished(@NotNull TestResultsViewer sender) {
                                if (sender == model && sender.getTestsRootNode() == root)
                                    observe(root);
                            }
                        });
                return;
            }
            var state = RunLedger.NativeTests.State.UNKNOWN;
            if (root.wasTerminated()) state = RunLedger.NativeTests.State.INTERRUPTED;
            else if (root.isTestsReporterAttached() && root.isFinal()) {
                state =
                        root.isDefect() || model.getFailedTestCount() > 0
                                ? RunLedger.NativeTests.State.FAILED
                                : RunLedger.NativeTests.State.COMPLETED;
            }
            session.observeTests(
                    launch,
                    new RunLedger.NativeTests(
                            System.currentTimeMillis(),
                            state,
                            model.getFinishedTestCount(),
                            model.getFailedTestCount(),
                            model.getIgnoredTestCount()));
            return;
        }
    }
}
