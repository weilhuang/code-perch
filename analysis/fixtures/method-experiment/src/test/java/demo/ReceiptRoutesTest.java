package demo;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptRoutesTest {
    @TempDir Path root;

    @Test
    void recordsThreeRealOverloadsAndSeparatesAnOrderFromADirectCalculation() throws Exception {
        var console = root.resolve("console.txt");
        var java = Path.of(System.getProperty("java.home"), "bin", "java");
        var child =
                new ProcessBuilder(
                                java.toString(),
                                "-cp",
                                System.getProperty("codeperch.experiment.classpath"),
                                "demo.ReceiptRoutes")
                        .directory(root.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(console.toFile())
                        .start();
        try {
            try (var input = child.getOutputStream()) {
                input.write(
                        """
                        bean 9
                        static 0
                        run 1
                        run 1
                        bean 1
                        run 2
                        long 2
                        run 3
                        order 2
                        run 4
                        direct 2
                        run 5
                        bean 2
                        private 6
                        long 1
                        cancel 7
                        finish
                        """
                                .getBytes(StandardCharsets.US_ASCII));
            }
            assertTrue(child.waitFor(40, TimeUnit.SECONDS));
            String shown = Files.readString(console);
            assertEquals(0, child.exitValue(), shown);
            assertTrue(
                    shown.contains("Order entries / 订单入口 1 · proxy observations / 代理观测 3"), shown);
            Path file;
            try (var files = Files.list(root.resolve("build/codeperch-fixture"))) {
                file = files.findFirst().orElseThrow();
            }
            var events =
                    RecordingFile.readAllEvents(file).stream()
                            .filter(
                                    e ->
                                            e.getEventType()
                                                    .getName()
                                                    .equals("codeperch.fixture.ReceiptExperiment"))
                            .sorted(Comparator.comparing(RecordedEvent::getStartTime))
                            .toList();
            assertEquals(19, events.size());
            assertTrue(
                    events.stream()
                            .allMatch(
                                    e ->
                                            e.getLong("pid") == child.pid()
                                                    && e.getInt("protocol") == 3));
            var results =
                    events.stream().filter(e -> e.getString("phase").equals("RETURNED")).toList();
            assertEquals(
                    List.of(
                            "STATIC_INT",
                            "BEAN_BOXED",
                            "INSTANCE_LONG",
                            "ORDER_ENTRY",
                            "INSTANCE_BOXED"),
                    results.stream().map(e -> e.getString("route")).toList());
            assertEquals(
                    List.of(false, true, false, true, false),
                    results.stream().map(e -> e.getBoolean("returned")).toList());
            assertEquals(
                    List.of(
                            "(I)Z",
                            "(Ljava/lang/Integer;)Z",
                            "(J)Z",
                            "(Ljava/lang/Integer;)Z",
                            "(Ljava/lang/Integer;)Z"),
                    results.stream()
                            .map(
                                    e ->
                                            e.getString("target")
                                                    .substring(
                                                            "demo.ReceiptVariants.shouldRecord"
                                                                    .length()))
                            .toList());
            assertEquals(
                    List.of("PREVIEW", "STARTED"),
                    events.stream()
                            .filter(e -> e.getInt("attempt") == 6)
                            .map(e -> e.getString("phase"))
                            .toList());
            assertEquals(
                    List.of("PREVIEW", "CANCELLED"),
                    events.stream()
                            .filter(e -> e.getInt("attempt") == 7)
                            .map(e -> e.getString("phase"))
                            .toList());
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }
}
