package org.codeperch.analysis.idea;

import com.intellij.debugger.engine.DebugProcessImpl;
import com.intellij.debugger.impl.DebuggerSession;
import com.intellij.debugger.impl.attach.PidRemoteConnection;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import org.codeperch.analysis.core.RunLedger;

@Service(Service.Level.PROJECT)
public final class LocalRunSession implements Disposable {
    private final Project project;
    private final ExecutorService worker =
            AppExecutorUtil.createBoundedApplicationPoolExecutor("CodePerch local launches", 1);
    private final java.util.WeakHashMap<Object, UUID> pauses = new java.util.WeakHashMap<>();
    private final Map<UUID, FixtureSourceListener> fixtureRuns = new HashMap<>();
    private final Map<Long, Original> originals = new HashMap<>();
    private final Map<DebuggerSession, Original> candidates = new java.util.IdentityHashMap<>();
    private final Map<DebuggerSession, RunLedger.DebugLink> connections =
            new java.util.IdentityHashMap<>();
    private Object frameGrant;
    private volatile boolean observing;
    private boolean fixtureSources;
    private volatile Object receiptGrant;
    private volatile Consumer<List<RunLedger.Receipt>> view;
    private volatile Consumer<String> problem;

    public LocalRunSession(Project project) {
        this.project = project;
    }

    void attach(Consumer<List<RunLedger.Receipt>> view, Consumer<String> problem) {
        this.view = view;
        this.problem = problem;
        refresh();
    }

    boolean observing() {
        return observing;
    }

    synchronized void setObserving(boolean selected) {
        if (selected == observing) return;
        observing = selected;
        frameGrant = selected ? new Object() : null;
        if (!selected) closeAllConnections(RunLedger.ConnectionEnd.OBSERVATION_ENDED);
        refreshReceiptGrant();
    }

    boolean observingFixtures() {
        return receiptGrant != null;
    }

    Object receiptGrant() {
        return receiptGrant;
    }

    synchronized void setFixtureSources(boolean selected) {
        fixtureSources = selected;
        refreshReceiptGrant();
    }

    private void refreshReceiptGrant() {
        boolean enabled = observing && fixtureSources;
        if (enabled == (receiptGrant != null)) return;
        receiptGrant = enabled ? new Object() : null;
        for (var fixture : fixtureRuns.values()) fixture.listen(receiptGrant, false);
    }

    synchronized void registerFixture(UUID id, FixtureSourceListener fixture, Object atStart) {
        if (!observing || worker.isShutdown()) return;
        fixtureRuns.put(id, fixture);
        fixture.listen(receiptGrant, atStart != null && receiptGrant == atStart);
    }

    void fixtureSource(
            Object grant,
            RunLedger.Launch launch,
            long start,
            long observed,
            Path file,
            Path root,
            String line) {
        change(
                store -> {
                    if (grant != receiptGrant) return;
                    var witness =
                            org.codeperch.analysis.core.RecordingSource.match(
                                    line,
                                    launch,
                                    start,
                                    FixtureSourceListener.classDigest(file, root),
                                    observed);
                    if (witness != null && grant == receiptGrant) store.saveSource(witness);
                });
    }

    void start(RunLedger.Launch launch) {
        change(store -> store.start(launch));
    }

    private record Original(RunLedger.Launch launch, Process process) {
        boolean live() {
            return process.isAlive()
                    && process.pid() == launch.pid()
                    && process.info()
                            .startInstant()
                            .map(i -> i.toEpochMilli() == launch.processStartedAt())
                            .orElse(false);
        }
    }

    synchronized void trackProcess(RunLedger.Launch launch, Process process) {
        var source = new Original(launch, process);
        if (observing && source.live()) originals.put(launch.pid(), source);
    }

    synchronized void debuggerCreated(DebuggerSession debugger) {
        var nativeConnection = debugger.getDebugEnvironment().getRemoteConnection();
        if (!observing
                || !(nativeConnection instanceof PidRemoteConnection pid)
                || pid.getClass() != PidRemoteConnection.class
                || pid.isFixedAddress()) return;
        try {
            var source = originals.get(Long.parseLong(pid.getPid()));
            if (source == null || !source.live()) return;
            candidates.put(debugger, source);
            // 快速的本地连接可能早于 sessionCreated 完成。
            if (debugger.getProcess().isAttached()) debuggerAttached(debugger);
        } catch (NumberFormatException unavailable) {
            /* 无法核对原进程。 */
        }
    }

    synchronized void debuggerAttached(DebuggerSession debugger) {
        var source = candidates.get(debugger);
        if (!observing || source == null || !source.live() || connections.containsKey(debugger))
            return;
        // 同一 JVM 再次连接时，旧会话的延迟断开事件不能延长原授权。
        for (var previous : List.copyOf(connections.keySet())) {
            if (candidates.get(previous) == source)
                closeDebugger(previous, RunLedger.ConnectionEnd.OBSERVATION_ENDED);
        }
        var run = source.launch();
        var link =
                new RunLedger.DebugLink(
                        UUID.randomUUID(),
                        run.runId(),
                        run.pid(),
                        run.processStartedAt(),
                        System.currentTimeMillis(),
                        null,
                        null);
        connections.put(debugger, link);
        change(store -> store.recordLink(link));
    }

    synchronized void closeDebugger(DebuggerSession debugger, RunLedger.ConnectionEnd reason) {
        candidates.remove(debugger);
        var link = connections.remove(debugger);
        if (link != null) {
            var closed = link.close(System.currentTimeMillis(), reason);
            change(store -> store.recordLink(closed));
        }
    }

    private void closeAllConnections(RunLedger.ConnectionEnd reason) {
        for (var debugger : List.copyOf(candidates.keySet())) closeDebugger(debugger, reason);
    }

    record FrameTarget(UUID runId, UUID connectionId, DebuggerSession debugger, Object grant) {}

    synchronized FrameTarget frameTarget(DebugProcessImpl process) {
        if (process == null || frameGrant == null || !process.isAttached() || process.isDetaching())
            return null;
        var direct = LocalJavaLaunches.launch(process.getProcessHandler());
        if (direct != null && "Debug".equals(direct.executor()))
            return new FrameTarget(direct.runId(), null, process.getSession(), frameGrant);
        var debugger = process.getSession();
        var link = connections.get(debugger);
        var source = candidates.get(debugger);
        if (link == null || source == null || !source.live()) return null;
        return new FrameTarget(link.runId(), link.id(), debugger, frameGrant);
    }

    synchronized boolean current(FrameTarget target) {
        return target != null && target.equals(frameTarget(target.debugger().getProcess()));
    }

    synchronized void end(UUID id, long when, int code) {
        originals.values().removeIf(source -> source.launch.runId().equals(id));
        for (var debugger : List.copyOf(candidates.keySet())) {
            if (candidates.get(debugger).launch.runId().equals(id))
                closeDebugger(debugger, RunLedger.ConnectionEnd.PROCESS_EXITED);
        }
        var fixture = fixtureRuns.remove(id);
        if (fixture != null) fixture.listen(null, false);
        change(store -> store.end(id, when, code));
    }

    void refresh() {
        change(store -> {});
    }

    synchronized UUID pauseId(Object context) {
        return pauses.computeIfAbsent(context, ignored -> UUID.randomUUID());
    }

    void saveFrame(FrameTarget target, org.codeperch.analysis.core.FrameSnapshot frame) {
        change(
                store -> {
                    if (current(target)) store.saveFrame(frame);
                    else CaptureDebugFrame.info(project, "frame.stale");
                });
    }

    void observeTests(RunLedger.Launch launch, RunLedger.NativeTests result) {
        if (observing())
            change(store -> store.observeTests(launch.runId(), launch.executionId(), result));
    }

    record Evidence(
            List<org.codeperch.analysis.core.FrameSnapshot> frames,
            List<RunLedger.DebugLink> connections) {}

    synchronized void evidence(UUID runId, Consumer<Evidence> callback) {
        String base = project.getBasePath();
        if (base == null || worker.isShutdown()) return;
        worker.execute(
                () -> {
                    try {
                        var store =
                                new RunLedger(Path.of(PathManager.getConfigPath()), Path.of(base));
                        var facts = new Evidence(store.frames(runId), store.connections(runId));
                        ApplicationManager.getApplication()
                                .invokeLater(
                                        () -> {
                                            if (!project.isDisposed()) callback.accept(facts);
                                        });
                    } catch (IOException failed) {
                        ApplicationManager.getApplication()
                                .invokeLater(
                                        () -> {
                                            if (!project.isDisposed() && problem != null)
                                                problem.accept(
                                                        AnalysisWindow.msg(
                                                                "error",
                                                                "LOCAL_FRAME_UNAVAILABLE"));
                                        });
                    }
                });
    }

    private interface Update {
        void run(RunLedger store) throws IOException;
    }

    private synchronized void change(Update update) {
        String base = project.getBasePath();
        if (base == null || worker.isShutdown()) return;
        worker.execute(
                () -> {
                    try {
                        var store =
                                new RunLedger(Path.of(PathManager.getConfigPath()), Path.of(base));
                        update.run(store);
                        var latest = store.history();
                        ApplicationManager.getApplication()
                                .invokeLater(
                                        () -> {
                                            if (!project.isDisposed() && view != null)
                                                view.accept(latest);
                                        });
                    } catch (IOException | IllegalArgumentException failed) {
                        ApplicationManager.getApplication()
                                .invokeLater(
                                        () -> {
                                            if (!project.isDisposed() && problem != null)
                                                problem.accept(
                                                        AnalysisWindow.msg(
                                                                "error",
                                                                "LOCAL_RUN_HISTORY_UNAVAILABLE"));
                                        });
                    }
                });
    }

    @Override
    public synchronized void dispose() {
        observing = false;
        frameGrant = null;
        closeAllConnections(RunLedger.ConnectionEnd.OBSERVATION_ENDED);
        originals.clear();
        refreshReceiptGrant();
        fixtureRuns.clear();
        view = null;
        problem = null;
        worker.shutdown();
    }
}
