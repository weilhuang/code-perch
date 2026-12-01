package org.codeperch.analysis.idea;

import com.intellij.debugger.DebuggerManagerEx;
import com.intellij.debugger.engine.SuspendContextImpl;
import com.intellij.debugger.engine.events.SuspendContextCommandImpl;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.sun.jdi.*;
import com.sun.jdi.event.ExceptionEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.codeperch.analysis.core.FrameSnapshot;
import org.jetbrains.annotations.NotNull;

public final class CaptureDebugFrame extends AnAction {
    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabled(e.getProject() != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        if (e.getProject() != null) capture(e.getProject());
    }

    static void capture(Project project) {
        var context = DebuggerManagerEx.getInstanceEx(project).getContext();
        var process = context.getDebugProcess();
        var run = process == null ? null : LocalJavaLaunches.runId(process.getProcessHandler());
        var suspend = context.getSuspendContext();
        if (run == null || suspend == null || suspend.isResumed()) {
            info(project, "frame.unavailable");
            return;
        }
        var proxy = context.getFrameProxy();
        if (proxy == null) {
            info(project, "frame.unavailable");
            return;
        }
        if (Messages.showOkCancelDialog(
                        project,
                        AnalysisWindow.msg("frame.scope"),
                        AnalysisWindow.msg("frame.capture"),
                        AnalysisWindow.msg("frame.capture"),
                        AnalysisWindow.msg("cancel"),
                        null)
                != Messages.OK) return;
        var selected = DebuggerManagerEx.getInstanceEx(project).getContext();
        if (suspend.isResumed()
                || selected.getSuspendContext() != suspend
                || selected.getFrameProxy() != proxy) {
            info(project, "frame.stale");
            return;
        }
        var session = project.getService(LocalRunSession.class);
        UUID pause = session.pauseId(suspend);
        process.getManagerThread()
                .schedule(
                        new SuspendContextCommandImpl(suspend) {
                            @Override
                            public void contextAction(@NotNull SuspendContextImpl current) {
                                try {
                                    if (current != suspend || current.isResumed()) {
                                        info(project, "frame.stale");
                                        return;
                                    }
                                    StackFrame frame = proxy.getStackFrame();
                                    Location location = frame.location();
                                    var owner = location.declaringType();
                                    var loader = owner.classLoader();
                                    String source = null;
                                    try {
                                        source = location.sourceName();
                                    } catch (AbsentInformationException missing) {
                                        /* 保留方法位置。 */
                                    }
                                    if (source != null
                                            && (source.contains("/")
                                                    || source.contains("\\")
                                                    || source.length() > 256)) source = null;
                                    var values = new LinkedHashMap<String, Long>();
                                    String status;
                                    try {
                                        for (String name : FrameSnapshot.ROW_COUNTS) {
                                            var local = frame.visibleVariableByName(name);
                                            if (local == null
                                                    || !java.util.Set.of("B", "S", "I", "J")
                                                            .contains(local.signature())) continue;
                                            if (frame.getValue(local) instanceof PrimitiveValue v)
                                                values.put(local.name(), v.longValue());
                                        }
                                        status =
                                                values.isEmpty()
                                                        ? "NO_ALLOWED_LOCALS"
                                                        : "AVAILABLE";
                                    } catch (AbsentInformationException missing) {
                                        status = "NO_VARIABLE_TABLE";
                                    }
                                    String exception = null;
                                    FrameSnapshot.ExceptionSite exceptionSite = null;
                                    String suspendPolicy = null;
                                    var events = current.getEventSet();
                                    if (events != null) {
                                        suspendPolicy = policyName(events.suspendPolicy());
                                        for (var event : events)
                                            if (event instanceof ExceptionEvent ex
                                                    && ex.thread().equals(frame.thread())) {
                                                exception = ex.exception().referenceType().name();
                                                var eventLocation = ex.location();
                                                var type = eventLocation.declaringType();
                                                var eventLoader = type.classLoader();
                                                exceptionSite =
                                                        new FrameSnapshot.ExceptionSite(
                                                                type.name(),
                                                                eventLocation.method().name(),
                                                                eventLocation.method().signature(),
                                                                type.classObject().uniqueID(),
                                                                eventLoader == null
                                                                        ? 0
                                                                        : eventLoader.uniqueID(),
                                                                eventLocation.codeIndex(),
                                                                eventLocation.lineNumber());
                                                break;
                                            }
                                    }
                                    var saved =
                                            new FrameSnapshot(
                                                    UUID.randomUUID(),
                                                    run,
                                                    pause,
                                                    System.currentTimeMillis(),
                                                    frame.thread().uniqueID(),
                                                    proxy.getFrameIndex(),
                                                    owner.name(),
                                                    location.method().name(),
                                                    location.method().signature(),
                                                    owner.classObject().uniqueID(),
                                                    loader == null ? 0 : loader.uniqueID(),
                                                    location.codeIndex(),
                                                    source,
                                                    location.lineNumber(),
                                                    status,
                                                    values,
                                                    exception,
                                                    definitions(owner),
                                                    suspendPolicy,
                                                    policyName(current.getSuspendPolicy()),
                                                    exceptionSite);
                                    session.saveFrame(saved);
                                } catch (com.intellij.debugger.engine.evaluation.EvaluateException
                                        | InvalidStackFrameException
                                        | ObjectCollectedException
                                        | VMDisconnectedException stale) {
                                    info(project, "frame.stale");
                                }
                            }

                            @Override
                            protected void commandCancelled() {
                                info(project, "frame.stale");
                            }
                        });
    }

    private static String policyName(int policy) {
        return switch (policy) {
            case com.sun.jdi.request.EventRequest.SUSPEND_ALL -> "ALL";
            case com.sun.jdi.request.EventRequest.SUSPEND_EVENT_THREAD -> "EVENT_THREAD";
            case com.sun.jdi.request.EventRequest.SUSPEND_NONE -> "NONE";
            default -> null;
        };
    }

    private static FrameSnapshot.Definitions definitions(ReferenceType owner) {
        try {
            var types = owner.virtualMachine().classesByName(owner.name());
            var items = new ArrayList<FrameSnapshot.Definition>();
            for (var type : types) {
                if (items.size() == 20) break;
                var loader = type.classLoader();
                items.add(
                        new FrameSnapshot.Definition(
                                type.classObject().uniqueID(),
                                loader == null ? 0 : loader.uniqueID(),
                                type.isPrepared()));
            }
            return new FrameSnapshot.Definitions(types.size(), items);
        } catch (ObjectCollectedException | UnsupportedOperationException unavailable) {
            return null;
        }
    }

    private static void info(Project project, String key) {
        ApplicationManager.getApplication()
                .invokeLater(
                        () -> {
                            if (!project.isDisposed())
                                Messages.showInfoMessage(
                                        project,
                                        AnalysisWindow.msg(key),
                                        AnalysisWindow.msg("frame.capture"));
                        });
    }
}
