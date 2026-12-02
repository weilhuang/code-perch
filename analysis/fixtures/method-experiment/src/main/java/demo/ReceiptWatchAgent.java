package demo;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import jdk.jfr.FlightRecorder;
import jdk.jfr.FlightRecorderListener;
import jdk.jfr.Recording;
import jdk.jfr.RecordingState;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;

/** 启动时可选的计数适配器。控制面只接受本夹具编译时固定的方法。 */
public final class ReceiptWatchAgent {
    private static volatile Instrumentation startup;
    static final Duration WINDOW = Duration.ofSeconds(30);
    private static final String METHOD_TIMING = "jdk.MethodTiming";

    private ReceiptWatchAgent() {}

    public static void premain(String arguments, Instrumentation instrumentation) {
        if (arguments == null || arguments.isEmpty()) startup = instrumentation;
    }

    static String unavailable() {
        return unavailable(false);
    }

    static String unavailable(boolean calls) {
        if (startup == null) return "Startup agent missing / 未预置启动 Agent";
        if (Runtime.version().feature() != 25 || !FlightRecorder.isAvailable())
            return "JDK 25 method timing unavailable / 此 JVM 不支持本夹具方法计数";
        var recorder = FlightRecorder.getFlightRecorder();
        if (recorder.getEventTypes().stream().noneMatch(e -> METHOD_TIMING.equals(e.getName())))
            return "Method timing event unavailable / 缺少方法计数事件";
        Class<?> target = calls ? ReceiptWatch.class : ReceiptPolicy.class;
        if (!uniqueFixtureDefinition(target)) return "Ambiguous fixture definition / 无法确定唯一夹具类定义";
        var methods =
                Arrays.stream(target.getDeclaredMethods())
                        .filter(m -> m.getName().equals(calls ? "review" : "shouldRecord"))
                        .toList();
        if (methods.size() != 1
                || methods.getFirst().getReturnType() != boolean.class
                || !Modifier.isStatic(methods.getFirst().getModifiers())
                || !Arrays.equals(
                        methods.getFirst().getParameterTypes(), new Class<?>[] {int.class}))
            return "Fixture signature unsupported / 夹具方法签名不受支持";
        if (recorder.getRecordings().stream()
                .anyMatch(
                        r ->
                                r.getState() == RecordingState.RUNNING
                                        || r.getState() == RecordingState.DELAYED))
            return "Another recording is active / 同一 JVM 存在其他录制";
        return null;
    }

    private static boolean uniqueFixtureDefinition(Class<?> target) {
        return target.getClassLoader() == ClassLoader.getSystemClassLoader()
                && Arrays.stream(startup.getAllLoadedClasses())
                        .noneMatch(c -> c != target && c.getName().equals(target.getName()));
    }

    static final class Unavailable extends IllegalStateException {
        Unavailable(String reason) {
            super(reason);
        }
    }

    static final class Window implements AutoCloseable, FlightRecorderListener {
        private final Recording recording = new Recording();
        private volatile boolean overlap;

        private final ReceiptCallJournal calls;

        private Window(boolean perCall, ReceiptWindowLease lease) {
            calls = perCall ? new ReceiptCallJournal(lease) : null;
        }

        boolean perCall() {
            return calls != null;
        }

        static Window start() {
            return start(false);
        }

        static Window start(boolean perCall) {
            return start(perCall, null);
        }

        static Window start(boolean perCall, ReceiptWindowLease lease) {
            return start(perCall, lease, false);
        }

        static Window startReload() {
            return start(true, null, true);
        }

        private static Window start(
                boolean perCall, ReceiptWindowLease lease, boolean observeReload) {
            String reason = unavailable(perCall);
            if (reason != null) throw new Unavailable(reason);
            if (observeReload
                    && FlightRecorder.getFlightRecorder().getEventTypes().stream()
                            .noneMatch(
                                    t ->
                                            "jdk.ClassRedefinition".equals(t.getName())
                                                    && t.getField("classModificationCount") != null
                                                    && t.getField("redefinitionId") != null
                                                    && t.getField("redefinedClass") != null))
                throw new Unavailable("Class redefinition evidence unavailable / 本机缺少类重定义证据");
            var window = new Window(perCall, lease);
            try {
                FlightRecorder.addListener(window);
                for (var other : FlightRecorder.getFlightRecorder().getRecordings())
                    window.recordingStateChanged(other);
                if (window.overlap)
                    throw new Unavailable("Another recording is active / 同一 JVM 存在其他录制");
                window.recording.setName(
                        perCall ? "CodePerch fixed order calls" : "CodePerch order method count");
                window.recording.setMaxSize(4L * 1024 * 1024);
                if (perCall) {
                    // 硬截止由每次入口和退出检查。额外五秒仅用于落下结束标志。
                    window.recording.setDuration(WINDOW.plusSeconds(5));
                    window.recording.enable(ReceiptCallJournal.Boundary.class).withoutStackTrace();
                } else {
                    window.recording.setDuration(WINDOW);
                    window.recording
                            .enable(METHOD_TIMING)
                            .with("filter", "demo.ReceiptPolicy::shouldRecord")
                            .withPeriod(Duration.ofMillis(100));
                }
                window.recording.start();
                if (perCall) {
                    if (lease != null && !lease.live())
                        throw new Unavailable("Connection grant ended / 连接许可已结束");
                    window.calls.open();
                    // 第一个 OPEN 会触发 JFR 对事件类自身的注册。此后才接受业务类的重定义证据。
                    if (observeReload)
                        window.recording.enable("jdk.ClassRedefinition").withoutStackTrace();
                    CompletableFuture.delayedExecutor(WINDOW.toMillis(), TimeUnit.MILLISECONDS)
                            .execute(window::expireCalls);
                }
                return window;
            } catch (RuntimeException failed) {
                window.close();
                throw failed;
            }
        }

        @Override
        public void recordingStateChanged(Recording changed) {
            if (changed == recording
                    || (changed.getState() != RecordingState.RUNNING
                            && changed.getState() != RecordingState.DELAYED)) return;
            // 已到期或已停止的窗口可以在稍后出现另一录制时正常保存。
            if (recording.getState() == RecordingState.STOPPED
                    && changed.getStartTime() != null
                    && !changed.getStartTime().isBefore(recording.getStopTime())) return;
            overlap = true;
        }

        boolean expired() {
            return recording.getState() == RecordingState.STOPPED
                    || calls != null && (calls.due() || calls.lostLink());
        }

        private synchronized void expireCalls() {
            if (recording.getState() == RecordingState.RUNNING && calls.due()) stop();
        }

        synchronized boolean stop() {
            if (recording.getState() == RecordingState.STOPPED) return true;
            boolean expired = calls != null && calls.seal();
            try {
                if (calls == null) {
                    // 保留窗口内的周期快照。显式封存时由 JDK 写下本数据块的最后一次读数。
                    var settings = new java.util.HashMap<>(recording.getSettings());
                    settings.put(METHOD_TIMING + "#period", "endChunk");
                    recording.setSettings(settings);
                }
                recording.stop();
                return expired;
            } catch (IllegalStateException concurrentExpiry) {
                if (!expired()) throw concurrentExpiry;
                return true;
            }
        }

        long began() {
            return recording.getStartTime().toEpochMilli();
        }

        long ended() {
            return recording.getStopTime().toEpochMilli();
        }

        boolean save(Path destination) throws IOException {
            if (overlap) return false;
            Path temp = Files.createTempFile(destination.getParent(), ".watch-", ".tmp");
            try {
                recording.dump(temp);
                if (Files.size(temp) > 4L * 1024 * 1024) return false;
                // 其他录制或同名类的事件均不能进入本窗口的文件回执。
                Long definition = null;
                Long reloadedDefinition = null;
                try (var file = new RecordingFile(temp)) {
                    while (file.hasMoreEvents()) {
                        var event = file.readEvent();
                        if (calls != null) {
                            if ("jdk.ClassRedefinition".equals(event.getEventType().getName())) {
                                if (reloadedDefinition != null
                                        || !(event.getValue("redefinedClass")
                                                instanceof RecordedClass target)
                                        || !ReceiptWatch.class.getName().equals(target.getName())
                                        || event.getStackTrace() != null) return false;
                                reloadedDefinition = target.getId();
                                continue;
                            }
                            if (event.getEventType().getId()
                                            != jdk.jfr.EventType.getEventType(
                                                            ReceiptCallJournal.Boundary.class)
                                                    .getId()
                                    || !ReceiptCallJournal.EVENT.equals(
                                            event.getEventType().getName())
                                    || !calls.id().equals(event.getString("window"))
                                    || !"review".equals(event.getString("method"))
                                    || !"(I)Z".equals(event.getString("descriptor"))
                                    || !(event.getValue("target") instanceof RecordedClass type)
                                    || !ReceiptWatch.class.getName().equals(type.getName())
                                    || event.getStackTrace() != null
                                    || definition != null && definition != type.getId())
                                return false;
                            definition = type.getId();
                            continue;
                        }
                        if (!METHOD_TIMING.equals(event.getEventType().getName())
                                || !(event.getValue("method") instanceof RecordedMethod method)
                                || !"demo.ReceiptPolicy".equals(method.getType().getName())
                                || !"shouldRecord".equals(method.getName())
                                || !"(I)Z".equals(method.getDescriptor())) return false;
                        long observed = method.getType().getId();
                        if (definition != null && definition != observed) return false;
                        definition = observed;
                    }
                }
                if (overlap
                        || !uniqueFixtureDefinition(
                                calls == null ? ReceiptPolicy.class : ReceiptWatch.class))
                    return false;
                if (calls != null
                        && (definition == null
                                || reloadedDefinition != null
                                        && !reloadedDefinition.equals(definition))) return false;
                Files.move(temp, destination);
                return true;
            } finally {
                Files.deleteIfExists(temp);
            }
        }

        @Override
        public synchronized void close() {
            if (calls != null) calls.disarm();
            FlightRecorder.removeListener(this);
            recording.close();
        }
    }
}
