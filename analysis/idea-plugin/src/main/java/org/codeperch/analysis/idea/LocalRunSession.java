package org.codeperch.analysis.idea;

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
        observing = selected;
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

    synchronized void end(UUID id, long when, int code) {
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

    void saveFrame(org.codeperch.analysis.core.FrameSnapshot frame) {
        change(store -> store.saveFrame(frame));
    }

    void observeTests(RunLedger.Launch launch, RunLedger.NativeTests result) {
        if (observing())
            change(store -> store.observeTests(launch.runId(), launch.executionId(), result));
    }

    synchronized void frames(
            UUID runId, Consumer<List<org.codeperch.analysis.core.FrameSnapshot>> callback) {
        String base = project.getBasePath();
        if (base == null || worker.isShutdown()) return;
        worker.execute(
                () -> {
                    try {
                        var store =
                                new RunLedger(Path.of(PathManager.getConfigPath()), Path.of(base));
                        var frames = store.frames(runId);
                        ApplicationManager.getApplication()
                                .invokeLater(
                                        () -> {
                                            if (!project.isDisposed()) callback.accept(frames);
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
        refreshReceiptGrant();
        fixtureRuns.clear();
        view = null;
        problem = null;
        worker.shutdown();
    }
}
