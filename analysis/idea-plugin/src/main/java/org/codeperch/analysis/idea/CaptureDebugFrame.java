package org.codeperch.analysis.idea;

import com.intellij.debugger.DebuggerManagerEx;
import com.intellij.debugger.engine.JavaStackFrame;
import com.intellij.debugger.engine.SuspendContextImpl;
import com.intellij.debugger.engine.events.SuspendContextCommandImpl;
import com.intellij.debugger.jdi.StackFrameProxyImpl;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.platform.debugger.impl.shared.proxy.XDebugSessionProxy;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.impl.XDebugSessionImpl;
import com.intellij.xdebugger.impl.frame.XDebuggerFramesList;
import com.sun.jdi.*;
import com.sun.jdi.event.ExceptionEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.codeperch.analysis.core.FrameSnapshot;
import org.jetbrains.annotations.NotNull;

public final class CaptureDebugFrame extends AnAction {
    public CaptureDebugFrame() {
        super(AnalysisWindow.actionText("DebugFrame"));
    }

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

    /** 帧菜单携带的 Java 帧必须与将要采集的调试上下文一致。 */
    public static final class FromFrames extends AnAction {
        public FromFrames() {
            super(AnalysisWindow.actionText("FrameMenu"));
        }

        private static StackFrameProxyImpl selected(AnActionEvent event) {
            var project = event.getProject();
            if (project == null) return null;
            var debug = DebuggerManagerEx.getInstanceEx(project).getContext().getDebugProcess();
            var runs = project.getServiceIfCreated(LocalRunSession.class);
            if (runs == null || runs.frameTarget(debug) == null) return null;
            var component = event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT);
            for (var parent = component; parent != null; parent = parent.getParent()) {
                if (parent instanceof XDebuggerFramesList list
                        && list.getSelectedFrame() instanceof JavaStackFrame frame)
                    return frame.getStackFrameProxy();
            }
            var session = event.getData(XDebugSession.DATA_KEY);
            if (session == null) {
                var nativeView = event.getData(XDebugSessionProxy.DEBUG_SESSION_PROXY_KEY);
                var current = XDebuggerManager.getInstance(project).getCurrentSession();
                if (nativeView == null
                        || !nativeView.isSuspended()
                        || !(current instanceof XDebugSessionImpl local)
                        || !nativeView.getId().equals(local.getId())) return null;
                session = local;
            }
            if (session == null
                    || !session.isSuspended()
                    || session.getDebugProcess().getProcessHandler() != debug.getProcessHandler())
                return null;
            return session.getCurrentStackFrame() instanceof JavaStackFrame frame
                    ? frame.getStackFrameProxy()
                    : null;
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }

        @Override
        public void update(@NotNull AnActionEvent event) {
            event.getPresentation()
                    .setEnabledAndVisible(event.getProject() != null && selected(event) != null);
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent event) {
            var project = event.getProject();
            if (project == null) return;
            var frame = selected(event);
            if (frame == null) info(project, "frame.stale");
            else capture(project, frame);
        }
    }

    static void capture(Project project) {
        capture(project, null);
    }

    private static void capture(Project project, StackFrameProxyImpl expected) {
        var context = DebuggerManagerEx.getInstanceEx(project).getContext();
        var process = context.getDebugProcess();
        var session = project.getService(LocalRunSession.class);
        var target = session.frameTarget(process);
        var suspend = context.getSuspendContext();
        if (target == null || suspend == null || suspend.isResumed()) {
            info(
                    project,
                    suspend != null && target == null
                            ? "frame.unverifiedConnection"
                            : "frame.unavailable");
            return;
        }
        var proxy = context.getFrameProxy();
        if (expected != null && expected != proxy) {
            info(project, "frame.stale");
            return;
        }
        if (proxy == null) {
            info(project, "frame.unavailable");
            return;
        }
        if (Messages.showOkCancelDialog(
                        project,
                        (target.connectionId() == null
                                        ? ""
                                        : AnalysisWindow.msg(
                                                        "frame.connectionScope",
                                                        target.connectionId().toString(),
                                                        target.runId().toString())
                                                + "\n\n")
                                + AnalysisWindow.msg("frame.scope"),
                        AnalysisWindow.msg("frame.capture"),
                        AnalysisWindow.msg("frame.capture"),
                        AnalysisWindow.msg("cancel"),
                        null)
                != Messages.OK) return;
        var selected = DebuggerManagerEx.getInstanceEx(project).getContext();
        if (suspend.isResumed()
                || !session.current(target)
                || selected.getSuspendContext() != suspend
                || selected.getFrameProxy() != proxy) {
            info(project, "frame.stale");
            return;
        }
        UUID pause = session.pauseId(suspend);
        process.getManagerThread()
                .schedule(
                        new SuspendContextCommandImpl(suspend) {
                            @Override
                            public void contextAction(@NotNull SuspendContextImpl current) {
                                try {
                                    if (current != suspend
                                            || current.isResumed()
                                            || !session.current(target)) {
                                        info(project, "frame.stale");
                                        return;
                                    }
                                    StackFrame frame = proxy.getStackFrame();
                                    Location location = frame.location();
                                    var owner = location.declaringType();
                                    var loader = owner.classLoader();
                                    var method = location.method();
                                    var state = methodState(method);
                                    boolean obsolete = state == FrameSnapshot.MethodState.OBSOLETE;
                                    var values = new LinkedHashMap<String, Long>();
                                    String status =
                                            obsolete ? "OBSOLETE_METHOD" : readRows(frame, values);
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
                                                var eventMethod = eventLocation.method();
                                                if (methodState(eventMethod)
                                                        == FrameSnapshot.MethodState.OBSOLETE)
                                                    break;
                                                var type = eventLocation.declaringType();
                                                var eventLoader = type.classLoader();
                                                exceptionSite =
                                                        new FrameSnapshot.ExceptionSite(
                                                                type.name(),
                                                                eventMethod.name(),
                                                                eventMethod.signature(),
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
                                                    target.runId(),
                                                    pause,
                                                    System.currentTimeMillis(),
                                                    frame.thread().uniqueID(),
                                                    proxy.getFrameIndex(),
                                                    owner.name(),
                                                    obsolete ? null : method.name(),
                                                    obsolete ? null : method.signature(),
                                                    owner.classObject().uniqueID(),
                                                    loader == null ? 0 : loader.uniqueID(),
                                                    obsolete ? -1 : location.codeIndex(),
                                                    obsolete ? null : sourceName(location),
                                                    obsolete ? -1 : location.lineNumber(),
                                                    status,
                                                    values,
                                                    exception,
                                                    definitions(owner),
                                                    suspendPolicy,
                                                    policyName(current.getSuspendPolicy()),
                                                    exceptionSite,
                                                    state,
                                                    target.connectionId());
                                    session.saveFrame(target, saved);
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

    private static FrameSnapshot.MethodState methodState(Method method) {
        try {
            return method.isObsolete()
                    ? FrameSnapshot.MethodState.OBSOLETE
                    : FrameSnapshot.MethodState.CURRENT;
        } catch (UnsupportedOperationException unavailable) {
            return FrameSnapshot.MethodState.UNKNOWN;
        }
    }

    private static String readRows(StackFrame frame, java.util.Map<String, Long> values) {
        try {
            for (String name : FrameSnapshot.ROW_COUNTS) {
                var local = frame.visibleVariableByName(name);
                if (local != null
                        && java.util.Set.of("B", "S", "I", "J").contains(local.signature())
                        && frame.getValue(local) instanceof PrimitiveValue value)
                    values.put(name, value.longValue());
            }
            return values.isEmpty() ? "NO_ALLOWED_LOCALS" : "AVAILABLE";
        } catch (AbsentInformationException missing) {
            return "NO_VARIABLE_TABLE";
        }
    }

    private static String sourceName(Location location) {
        try {
            var source = location.sourceName();
            return source.contains("/") || source.contains("\\") || source.length() > 256
                    ? null
                    : source;
        } catch (AbsentInformationException missing) {
            return null;
        }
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

    static void info(Project project, String key) {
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
