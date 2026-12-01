package demo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;

/** 用 JDK 25 在本夹具进程内录制固定的订单方法，并用另一个自建方法检查投影范围。 */
public final class ReceiptMethodRecording {
    private static final String FILTER =
            "demo.ReceiptPolicy::shouldRecord;demo.ReceiptMethodRecording::unselectedFixtureMethod";

    private static int unselectedFixtureMethod(int n) {
        return n + 1;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !(args[1].equals("timing") || args[1].equals("both")))
            throw new IllegalArgumentException("Expected a recording path and timing or both");
        if (FlightRecorder.getFlightRecorder().getEventTypes().stream()
                .noneMatch(t -> t.getName().equals("jdk.MethodTiming")))
            throw new IllegalStateException("This fixture requires JDK 25 MethodTiming");
        var output = Files.createFile(Path.of(args[0]));
        if (!ReceiptPolicy.shouldRecord(1)) throw new AssertionError();
        int accepted = 0, control = 0;
        try (var recording = new Recording()) {
            recording
                    .enable("jdk.MethodTiming")
                    .with("filter", FILTER)
                    .withPeriod(Duration.ofMillis(100));
            if (args[1].equals("both"))
                recording
                        .enable("jdk.MethodTrace")
                        .with("filter", FILTER)
                        .withoutStackTrace()
                        .withoutThreshold();
            recording.start();
            for (int affected : new int[] {0, 1, 2}) {
                if (ReceiptPolicy.shouldRecord(affected)) accepted++;
                control += unselectedFixtureMethod(affected);
            }
            Thread.sleep(600);
            recording.stop();
            recording.dump(output);
        }
        if (accepted != 1 || control != 6 || !ReceiptPolicy.shouldRecord(1))
            throw new AssertionError();
        System.out.println(
                "target=" + Runtime.version() + " inWindow=3 accepted=1 before=1 after=1");
    }
}
