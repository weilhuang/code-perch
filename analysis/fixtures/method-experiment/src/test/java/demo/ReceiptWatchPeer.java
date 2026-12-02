package demo;

import java.nio.file.Path;
import jdk.jfr.Event;
import jdk.jfr.Recording;

public final class ReceiptWatchPeer {
    static final class Foreign extends Event {
        String note;
    }

    public static void main(String[] args) throws Exception {
        if (ReceiptWatchAgent.unavailable() != null) throw new AssertionError("agent unavailable");
        try (var peer = new Recording()) {
            peer.start();
            if (!ReceiptWatchAgent.unavailable().startsWith("Another recording is active"))
                throw new AssertionError("missing peer");
        }
        try (var window = ReceiptWatchAgent.Window.start();
                var peer = new Recording()) {
            peer.enable(Foreign.class);
            peer.start();
            var foreign = new Foreign();
            foreign.note = "PRIVATE_SIBLING_RECORDING";
            foreign.commit();
            peer.stop();
            window.stop();
            if (window.save(Path.of("overlap.jfr").toAbsolutePath()))
                throw new AssertionError("overlap exported");
        }
        try (var window = ReceiptWatchAgent.Window.start()) {
            if (!ReceiptPolicy.shouldRecord(1)) throw new AssertionError("fixture result");
            Thread.sleep(500);
            for (int i = 0; i < 7; i++)
                if (!ReceiptPolicy.shouldRecord(1)) throw new AssertionError("fixture result");
            window.stop();
            try (var later = new Recording()) {
                later.start();
                if (!window.save(Path.of("independent.jfr").toAbsolutePath()))
                    throw new AssertionError("no recovery");
                var samples =
                        jdk.jfr.consumer.RecordingFile.readAllEvents(Path.of("independent.jfr"))
                                .stream()
                                .sorted(
                                        java.util.Comparator.comparing(
                                                jdk.jfr.consumer.RecordedEvent::getStartTime))
                                .toList();
                if (samples.stream().noneMatch(e -> e.getLong("invocations") == 1)
                        || samples.getLast().getLong("invocations") != 8)
                    throw new AssertionError("Missing periodic or terminal JDK count");
            }
        }
        try (var window = ReceiptWatchAgent.Window.start();
                var bytes = ReceiptPolicy.class.getResourceAsStream("ReceiptPolicy.class")) {
            class SecondFixtureLoader extends ClassLoader {
                Class<?> samePolicy(byte[] data) {
                    return defineClass("demo.ReceiptPolicy", data, 0, data.length);
                }
            }
            Class<?> other = new SecondFixtureLoader().samePolicy(bytes.readAllBytes());
            if (other == ReceiptPolicy.class
                    || ReceiptWatchAgent.unavailable() == null
                    || !ReceiptWatchAgent.unavailable().startsWith("Ambiguous fixture definition"))
                throw new AssertionError("same name in another loader");
            window.stop();
            if (window.save(Path.of("ambiguous.jfr").toAbsolutePath()))
                throw new AssertionError("ambiguous window exported");
            java.lang.ref.Reference.reachabilityFence(other);
        }
    }
}
