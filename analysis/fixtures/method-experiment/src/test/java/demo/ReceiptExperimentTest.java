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
        var java = Path.of(System.getProperty("java.home"), "bin", "java");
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
        var console = root.resolve("console.txt");
        var child =
                new ProcessBuilder(java.toString(), "-cp", classes, "demo.ReceiptExperiment")
                        .directory(root.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(console.toFile())
                        .start();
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
                            .toList();
            assertEquals(10, events.size());
            assertTrue(
                    events.stream()
                            .allMatch(
                                    e ->
                                            e.getLong("pid") == child.pid()
                                                    && e.getInt("protocol") == 1));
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
}
