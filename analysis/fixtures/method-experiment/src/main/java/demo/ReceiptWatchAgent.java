package demo;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import jdk.jfr.FlightRecorder;
import jdk.jfr.FlightRecorderListener;
import jdk.jfr.Recording;
import jdk.jfr.RecordingState;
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
        if (startup == null) return "Startup agent missing / 未预置启动 Agent";
        if (Runtime.version().feature() != 25 || !FlightRecorder.isAvailable())
            return "JDK 25 method timing unavailable / 此 JVM 不支持本夹具方法计数";
        var recorder = FlightRecorder.getFlightRecorder();
        if (recorder.getEventTypes().stream().noneMatch(e -> METHOD_TIMING.equals(e.getName())))
            return "Method timing event unavailable / 缺少方法计数事件";
        Class<?> target = ReceiptPolicy.class;
        if (!uniqueFixtureDefinition()) return "Ambiguous fixture definition / 无法确定唯一夹具类定义";
        var methods =
                Arrays.stream(target.getDeclaredMethods())
                        .filter(m -> m.getName().equals("shouldRecord"))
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

    private static boolean uniqueFixtureDefinition() {
        Class<?> target = ReceiptPolicy.class;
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

        private Window() {}

        static Window start() {
            String reason = unavailable();
            if (reason != null) throw new Unavailable(reason);
            var window = new Window();
            try {
                FlightRecorder.addListener(window);
                for (var other : FlightRecorder.getFlightRecorder().getRecordings())
                    window.recordingStateChanged(other);
                if (window.overlap)
                    throw new Unavailable("Another recording is active / 同一 JVM 存在其他录制");
                window.recording.setName("CodePerch order method count");
                window.recording.setMaxSize(4L * 1024 * 1024);
                window.recording.setDuration(WINDOW);
                window.recording
                        .enable(METHOD_TIMING)
                        .with("filter", "demo.ReceiptPolicy::shouldRecord")
                        .withPeriod(Duration.ofMillis(100));
                window.recording.start();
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
            if (expired()
                    && changed.getStartTime() != null
                    && !changed.getStartTime().isBefore(recording.getStopTime())) return;
            overlap = true;
        }

        boolean expired() {
            return recording.getState() == RecordingState.STOPPED;
        }

        boolean stop() {
            if (expired()) return true;
            try {
                recording.stop();
                return false;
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
                try (var file = new RecordingFile(temp)) {
                    while (file.hasMoreEvents()) {
                        var event = file.readEvent();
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
                if (overlap || !uniqueFixtureDefinition()) return false;
                Files.move(temp, destination);
                return true;
            } finally {
                Files.deleteIfExists(temp);
            }
        }

        @Override
        public void close() {
            FlightRecorder.removeListener(this);
            recording.close();
        }
    }
}
