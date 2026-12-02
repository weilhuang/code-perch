package demo;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptExperimentTest {
    @TempDir Path root;

    @Test
    void confirmsFixedInputsOnceAndSharesOnlyTheRequestedResults() throws Exception {
        var console = root.resolve("console.txt");
        var child = start(console, null);
        try {
            try (var commands = child.getOutputStream()) {
                commands.write(
                        "0\nrun 1\nrun 1\n1\nrun 2\n2\nprivate 3\n2\ncancel 4\nrun 4\nfinish\n"
                                .getBytes(StandardCharsets.US_ASCII));
            }
            assertTrue(child.waitFor(45, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
            assertEquals(
                    3,
                    Files.readAllLines(console).stream()
                            .filter(s -> s.startsWith("Returned /"))
                            .count());
            Path file;
            try (var entries = Files.list(root.resolve("build/codeperch-fixture"))) {
                var saved = entries.toList();
                assertEquals(1, saved.size());
                file = saved.getFirst();
            }
            var events =
                    RecordingFile.readAllEvents(file).stream()
                            .filter(
                                    e ->
                                            e.getEventType()
                                                    .getName()
                                                    .equals("codeperch.fixture.ReceiptExperiment"))
                            .sorted(
                                    java.util.Comparator.comparing(
                                            jdk.jfr.consumer.RecordedEvent::getStartTime))
                            .toList();
            assertEquals(10, events.size());
            assertTrue(
                    events.stream()
                            .allMatch(
                                    e ->
                                            e.getLong("pid") == child.pid()
                                                    && e.getInt("protocol") == 2));
            assertEquals(
                    List.of(1, 2, 3),
                    events.stream()
                            .filter(e -> "STARTED".equals(e.getString("phase")))
                            .map(e -> e.getInt("attempt"))
                            .toList());
            assertEquals(
                    List.of(false, true),
                    events.stream()
                            .filter(e -> "RETURNED".equals(e.getString("phase")))
                            .map(e -> e.getBoolean("returned"))
                            .toList());
            assertEquals("CANCELLED", events.getLast().getString("phase"));
            String sha =
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(Files.readAllBytes(file)));
            assertTrue(Files.readString(console).stripTrailing().endsWith(sha));
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void savedRecordingCanResendItsReceiptWithoutStartingAnotherInvocation() throws Exception {
        var console = root.resolve("console.txt");
        var child = start(console, null);
        try {
            try (var input = child.getOutputStream()) {
                input.write(
                        "1\nrun 1\nsave\nrun 1\n0\nrun 2\nsave\nreceipt\nreceipt\nfinish\n"
                                .getBytes(StandardCharsets.US_ASCII));
            }
            assertTrue(child.waitFor(45, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
            var lines = Files.readAllLines(console);
            var receipts =
                    lines.stream().filter(line -> line.startsWith("CODEPERCH_FILE_V1 ")).toList();
            assertEquals(3, receipts.size());
            assertEquals(1, receipts.stream().distinct().count());
            assertEquals(1, lines.stream().filter(line -> line.startsWith("Returned /")).count());
            try (var files = Files.list(root.resolve("build/codeperch-fixture"))) {
                var recordings = files.toList();
                assertEquals(1, recordings.size());
                var file = recordings.getFirst();
                var digest =
                        HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(Files.readAllBytes(file)));
                assertTrue(receipts.getFirst().endsWith(" " + digest));
                var events =
                        RecordingFile.readAllEvents(file).stream()
                                .filter(
                                        e ->
                                                e.getEventType()
                                                        .getName()
                                                        .equals(
                                                                "codeperch.fixture.ReceiptExperiment"))
                                .sorted(
                                        java.util.Comparator.comparing(
                                                jdk.jfr.consumer.RecordedEvent::getStartTime))
                                .toList();
                assertEquals(
                        List.of("PREVIEW", "STARTED", "RETURNED"),
                        events.stream().map(e -> e.getString("phase")).toList());
                assertTrue(
                        events.stream()
                                .allMatch(
                                        e ->
                                                e.getLong("pid") == child.pid()
                                                        && e.getInt("attempt") == 1
                                                        && e.getInt("inputCase") == 1));
                assertTrue(events.getLast().getBoolean("returned"));
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void delayedInvocationContinuesAfterTimeoutAndDoesNotRunTwice() throws Exception {
        var policy = root.resolve("ReceiptPolicy.java");
        Files.writeString(
                policy,
                """
                package demo;
                import java.nio.file.*;
                public class ReceiptPolicy {
                    public static boolean shouldRecord(int rows) {
                        try {
                            Files.writeString(Path.of("calls"), rows + System.lineSeparator(),
                                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                            if (rows == 0) {
                                while (!Files.exists(Path.of("release"))) Thread.sleep(20);
                                Files.createFile(Path.of("returning"));
                            }
                        } catch (Exception failed) { throw new IllegalStateException(); }
                        if (rows == 2) throw new IllegalStateException("PRIVATE_METHOD_FAILURE_SENTINEL");
                        return rows == 1;
                    }
                }
                """);
        var classes = Files.createDirectory(root.resolve("test-policy"));
        var compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        assertEquals(
                0,
                compiler.run(
                        null,
                        null,
                        null,
                        "--release",
                        "21",
                        "-d",
                        classes.toString(),
                        policy.toString()));
        var console = root.resolve("console.txt");
        var child = start(console, classes);
        try (var commands = child.getOutputStream()) {
            commands.write("0\nrun 1\nrun 1\n1\nrun 2\n".getBytes(StandardCharsets.US_ASCII));
            commands.flush();
            awaitText(console, "Previous invocation is still running");
            assertEquals(List.of("0"), Files.readAllLines(root.resolve("calls")));
            assertTrue(Files.readString(console).contains("Observation timed out"));
            Files.createFile(root.resolve("release"));
            awaitText(root.resolve("returning"), "");
            long readyDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.readString(console).contains("Ready for another preview")
                    && System.nanoTime() < readyDeadline) {
                commands.write("status\n".getBytes(StandardCharsets.US_ASCII));
                commands.flush();
                Thread.sleep(50);
            }
            assertTrue(Files.readString(console).contains("Ready for another preview"));
            commands.write("2\nrun 3\nrun 3\nfinish\n".getBytes(StandardCharsets.US_ASCII));
            commands.flush();
            assertTrue(child.waitFor(35, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
            assertEquals(List.of("0", "2"), Files.readAllLines(root.resolve("calls")));
            try (var files = Files.list(root.resolve("build/codeperch-fixture"))) {
                var events =
                        RecordingFile.readAllEvents(files.findFirst().orElseThrow()).stream()
                                .filter(
                                        e ->
                                                e.getEventType()
                                                        .getName()
                                                        .equals(
                                                                "codeperch.fixture.ReceiptExperiment"))
                                .toList();
                assertEquals(
                        List.of("DEADLINE", "BUSY", "THREW_STATE"),
                        events.stream()
                                .filter(
                                        e ->
                                                List.of(
                                                                "DEADLINE",
                                                                "BUSY",
                                                                "THREW_STATE",
                                                                "RETURNED")
                                                        .contains(e.getString("phase")))
                                .sorted(java.util.Comparator.comparingInt(e -> e.getInt("attempt")))
                                .map(e -> e.getString("phase"))
                                .toList());
            }
            assertFalse(Files.readString(console).contains("PRIVATE_METHOD_FAILURE_SENTINEL"));
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private static void awaitText(Path file, String marker) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (System.nanoTime() < until) {
            if (Files.exists(file) && Files.readString(file).contains(marker)) return;
            Thread.sleep(40);
        }
        fail("Missing fixture observation " + file.getFileName());
    }

    private Process start(Path console, Path alternatePolicy) throws Exception {
        var javaBinary = Path.of(System.getProperty("java.home"), "bin", "java");
        String classes =
                Path.of(
                                ReceiptExperiment.class
                                        .getProtectionDomain()
                                        .getCodeSource()
                                        .getLocation()
                                        .toURI())
                        + File.pathSeparator
                        + Path.of(
                                ReceiptPolicy.class
                                        .getProtectionDomain()
                                        .getCodeSource()
                                        .getLocation()
                                        .toURI());
        if (alternatePolicy != null) classes = alternatePolicy + File.pathSeparator + classes;
        return new ProcessBuilder(javaBinary.toString(), "-cp", classes, "demo.ReceiptExperiment")
                .directory(root.toFile())
                .redirectErrorStream(true)
                .redirectOutput(console.toFile())
                .start();
    }
}
