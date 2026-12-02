package demo;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptWatchTest {
    @TempDir Path root;

    @Test
    void missingAgentAndUnsupportedRuntimeLeaveBusinessOrdersUsable() throws Exception {
        Path jdk = Path.of(System.getProperty("java.home"));
        for (int attached = 0; attached < 2; attached++) {
            Path log = root.resolve("console-" + attached);
            var child = start(jdk, attached, "demo.ReceiptWatch", log);
            try (var input = child.outputWriter()) {
                send(input, "start", "orders", "finish");
                assertTrue(child.waitFor(25, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
                var output = Files.readString(log);
                assertTrue(
                        output.contains(
                                attached == 0
                                        ? "Startup agent missing"
                                        : "JDK 25 method timing unavailable"));
                assertTrue(output.contains("已接受 1/3"));
                assertFalse(output.contains("CODEPERCH_FILE_V1"));
            } finally {
                if (child.isAlive()) child.destroyForcibly();
            }
        }
    }

    @Test
    void countsOnlyTheOpenWindowsAndExpiresWithoutAnotherStart() throws Exception {
        var jdk = target25();
        var log = root.resolve("console");
        var child = start(jdk, 2, "demo.ReceiptWatch", log);
        try (var input = child.outputWriter()) {
            send(input, "orders", "start", "start", "orders", "orders");
            seen(log, "Already observing", 1);
            seen(log, "已接受 1/3", 3);
            Thread.sleep(500);
            send(input, "stop", "orders", "start", "orders");
            seen(log, "Counting window open", 2);
            seen(log, "已接受 1/3", 5);
            // 输入空闲时由 JVM 自己停止计数。随后一批真实订单应在窗口之外。
            Thread.sleep(32500);
            send(input, "orders", "finish");
            assertTrue(child.waitFor(35, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
            List<String> lines = Files.readAllLines(log);
            assertEquals(6, lines.stream().filter(s -> s.startsWith("Order batch")).count());
            assertEquals(1, lines.stream().filter(s -> s.startsWith("Window stopped")).count());
            assertEquals(1, lines.stream().filter(s -> s.startsWith("Window expired")).count());
            var receipts = lines.stream().filter(s -> s.startsWith("CODEPERCH_FILE_V1")).toList();
            assertEquals(2, receipts.size());
            try (var files = Files.list(root.resolve("build/codeperch-fixture"))) {
                var recordings = files.sorted().toList();
                assertEquals(2, recordings.size());
                for (int i = 0; i < 2; i++) {
                    var file = recordings.get(i);
                    var receipt = receipts.get(i).split(" ");
                    assertEquals(child.pid(), Long.parseLong(receipt[1]));
                    String sha =
                            HexFormat.of()
                                    .formatHex(
                                            MessageDigest.getInstance("SHA-256")
                                                    .digest(Files.readAllBytes(file)));
                    assertEquals(sha, receipt[7]);
                    if (i == 1) {
                        long elapsed = Long.parseLong(receipt[4]) - Long.parseLong(receipt[3]);
                        assertTrue(
                                elapsed >= 29000 && elapsed < 32500,
                                "actual JFR window " + elapsed);
                    }
                    var events =
                            RecordingFile.readAllEvents(file).stream()
                                    .sorted(Comparator.comparing(RecordedEvent::getStartTime))
                                    .toList();
                    assertFalse(events.isEmpty());
                    for (var event : events) {
                        assertEquals("jdk.MethodTiming", event.getEventType().getName());
                        RecordedMethod method = event.getValue("method");
                        assertEquals("demo.ReceiptPolicy", method.getType().getName());
                        assertEquals("shouldRecord", method.getName());
                        assertEquals("(I)Z", method.getDescriptor());
                    }
                    assertEquals(i == 0 ? 6 : 3, events.getLast().getLong("invocations"));
                }
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void overlappingRecordingIsDeclinedAndWithdrawnWithoutWritingForeignData() throws Exception {
        var log = root.resolve("peer");
        var child = start(target25(), 1, "demo.ReceiptWatchPeer", log);
        try {
            assertTrue(child.waitFor(35, TimeUnit.SECONDS));
            assertEquals(
                    0,
                    child.exitValue(),
                    () -> {
                        try {
                            return Files.readString(log);
                        } catch (IOException e) {
                            return "peer";
                        }
                    });
            assertFalse(Files.exists(root.resolve("overlap.jfr")));
            assertFalse(Files.exists(root.resolve("ambiguous.jfr")));
            assertTrue(Files.exists(root.resolve("independent.jfr")));
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void saturatedDetailCountsConcurrentOwnersAndSealsOnce() throws Exception {
        var log = root.resolve("saturation");
        var child = start(target25(), 1, "demo.ReceiptWatchSaturation", log);
        try {
            assertTrue(child.waitFor(45, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue(), Files.readString(log));
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void registeringTheJfrBoundaryDoesNotIdentifyABusinessReload() throws Exception {
        var log = root.resolve("reload-window");
        var child = start(target25(), 1, "demo.ReceiptWatch", log);
        try (var input = child.outputWriter()) {
            send(input, "trace-reload", "call-batch", "stop", "finish");
            assertTrue(child.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue(), Files.readString(log));
            try (var files = Files.list(root.resolve("build/codeperch-fixture"))) {
                var events = RecordingFile.readAllEvents(files.findFirst().orElseThrow());
                assertEquals(10, events.size());
                assertTrue(
                        events.stream()
                                .allMatch(
                                        e ->
                                                ReceiptCallJournal.EVENT.equals(
                                                        e.getEventType().getName())));
                assertEquals(
                        4,
                        events.stream()
                                .filter(
                                        e ->
                                                "ENTER".equals(e.getString("phase"))
                                                        && e.getInt("probeEpoch") == 0)
                                .count());
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void cooperativeCallsAreBoundedAndOldExitsStayInTheirOwnWindow() throws Exception {
        Path log = root.resolve("per-call-console");
        var child = start(target25(), 2, "demo.ReceiptWatch", log);
        try (var input = child.outputWriter()) {
            send(input, "call-batch", "trace", "trace", "hold");
            seen(log, "Held order entered", 1);
            send(
                    input,
                    "call-batch",
                    "stop",
                    "trace",
                    "call-batch",
                    "release",
                    "stop",
                    "receipt",
                    "receipt",
                    "trace");
            seen(log, "Per-call window open", 3);
            for (int i = 0; i < 6; i++) send(input, "call-batch");
            seen(log, "Order outcomes", 9);
            Thread.sleep(32000);
            send(input, "call-batch", "trace");
            for (int i = 0; i < 9; i++) send(input, "call-batch");
            send(input, "stop", "trace", "finish");
            assertTrue(child.waitFor(35, TimeUnit.SECONDS));
            var output = Files.readAllLines(log);
            assertEquals(0, child.exitValue(), () -> String.join("\n", output));
            assertEquals(19, output.stream().filter(s -> s.startsWith("Order outcomes")).count());
            assertTrue(output.stream().anyMatch(s -> s.startsWith("Four windows used")));
            assertTrue(output.stream().anyMatch(s -> s.startsWith("Held order finished")));
            var receipts = output.stream().filter(s -> s.startsWith("CODEPERCH_FILE_V1")).toList();
            assertEquals(6, receipts.size());
            assertEquals(4, receipts.stream().distinct().count());
            var ids = new java.util.HashSet<String>();
            var dir = root.resolve("build/codeperch-fixture");
            try (var files = Files.list(dir)) {
                var saved = files.sorted().toList();
                assertEquals(4, saved.size());
                for (int i = 0; i < 4; i++) {
                    var events =
                            RecordingFile.readAllEvents(saved.get(i)).stream()
                                    .sorted(Comparator.comparingInt(e -> e.getInt("sequence")))
                                    .toList();
                    assertTrue(ids.add(events.getFirst().getString("window")));
                    for (int n = 0; n < events.size(); n++) {
                        var e = events.get(n);
                        assertEquals("codeperch.OrderMethodBoundary", e.getEventType().getName());
                        assertEquals(n, e.getInt("sequence"));
                        assertEquals(events.getFirst().getString("window"), e.getString("window"));
                        assertEquals("demo.ReceiptWatch", e.getClass("target").getName());
                        assertNotNull(e.getClass("target").getClassLoader());
                        assertNull(e.getStackTrace());
                        assertFalse(
                                e.hasField("arguments")
                                        || e.hasField("result")
                                        || e.hasField("exception"));
                    }
                    var phases = events.stream().map(e -> e.getString("phase")).toList();
                    if (i == 0) {
                        assertEquals(
                                List.of(
                                        "OPEN", "ENTER", "ENTER", "ENTER", "RETURN", "RETURN",
                                        "ENTER", "RETURN", "ENTER", "THROW", "STOP"),
                                phases);
                        assertNotEquals(
                                events.get(1).getThread().getJavaThreadId(),
                                events.get(2).getThread().getJavaThreadId());
                        assertEquals(2, events.get(3).getInt("parent"));
                    } else if (i == 1) {
                        assertEquals(
                                List.of(
                                        "OPEN", "ENTER", "ENTER", "RETURN", "RETURN", "ENTER",
                                        "RETURN", "ENTER", "THROW", "STOP"),
                                phases);
                        assertEquals(1, events.get(1).getInt("invocation"));
                    } else if (i == 2) {
                        assertEquals("EXPIRE", phases.getLast());
                        assertEquals(42, events.size());
                        assertEquals(4, events.getLast().getLong("omittedEntries"));
                    } else {
                        assertEquals(20, phases.stream().filter("ENTER"::equals).count());
                        assertEquals(42, events.size());
                        assertEquals(16, events.getLast().getLong("omittedEntries"));
                    }
                }
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    void releasingOneFilePermitSealsItsWindowBeforeFurtherConsoleInput() throws Exception {
        var log = root.resolve("linked");
        var child = start(target25(), 1, "demo.ReceiptWatch", log);
        try (var input = child.outputWriter()) {
            send(input, "prepare-link");
            seen(log, "Connected window directory ready", 1);
            var out = root.resolve("build/codeperch-fixture");
            var dir =
                    out.resolve(
                            "link-"
                                    + child.pid()
                                    + "-"
                                    + child.info().startInstant().orElseThrow().toEpochMilli());
            assertTrue(Files.isRegularFile(dir.resolve("identity")));
            var window = java.util.UUID.randomUUID();
            var connection = java.util.UUID.randomUUID();
            withPermit(
                    child,
                    window,
                    connection,
                    () -> {
                        send(input, "linked " + window, "hold");
                        seen(log, "Held order entered", 1);
                        send(input, "call-batch");
                        seen(log, "Order outcomes", 1);
                    });
            seen(log, "Connection grant ended", 1);
            send(input, "linked " + window, "release", "trace", "call-batch", "stop", "finish");
            assertTrue(child.waitFor(25, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
            assertTrue(Files.readString(log).contains("Connection grant unavailable or used"));
            try (var files = Files.list(out)) {
                var raw = files.filter(path -> path.toString().endsWith(".jfr")).sorted().toList();
                assertEquals(2, raw.size());
                var one = RecordingFile.readAllEvents(raw.getFirst());
                var seal =
                        one.stream()
                                .max(Comparator.comparingInt(e -> e.getInt("sequence")))
                                .orElseThrow();
                assertEquals("LINK_ENDED", seal.getString("phase"));
                assertTrue(
                        one.stream()
                                .allMatch(
                                        e ->
                                                connection
                                                        .toString()
                                                        .equals(e.getString("connection"))));
                var two = RecordingFile.readAllEvents(raw.getLast());
                assertTrue(two.stream().allMatch(e -> e.getString("connection") == null));
                assertEquals(
                        4, two.stream().filter(e -> "ENTER".equals(e.getString("phase"))).count());
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    void saturatedLinkedWindowChecksPermissionBeforeTheNextOmission() throws Exception {
        var log = root.resolve("linked-cap");
        var child = start(target25(), 1, "demo.ReceiptWatchSaturation$Connected", log);
        try (var input = child.outputWriter()) {
            seen(log, "Ready for fixture grant", 1);
            var window = java.util.UUID.randomUUID();
            withPermit(
                    child,
                    window,
                    java.util.UUID.randomUUID(),
                    () -> {
                        send(input, window.toString());
                        seen(log, "24 orders completed", 1);
                    });
            send(input, "resume");
            assertTrue(child.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue(), Files.readString(log));
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @FunctionalInterface
    private interface GrantedWork {
        void run() throws Exception;
    }

    private static void withPermit(
            Process child, java.util.UUID window, java.util.UUID connection, GrantedWork action)
            throws Exception {
        var data =
                "CPW1 %s %s %d %d %s"
                        .formatted(
                                java.util.UUID.randomUUID(),
                                connection,
                                child.pid(),
                                child.info().startInstant().orElseThrow().toEpochMilli(),
                                window);
        var dir =
                Files.createDirectory(
                        Path.of("/tmp", "codeperch-order-" + window),
                        java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                java.nio.file.attribute.PosixFilePermissions.fromString(
                                        "rwx------")));
        var file = dir.resolve("permit");
        try {
            Files.writeString(file, data, java.nio.file.StandardOpenOption.CREATE_NEW);
            try (var owner =
                            java.nio.channels.FileChannel.open(
                                    file, java.nio.file.StandardOpenOption.WRITE);
                    var lock = owner.lock(0, 1, false)) {
                action.run();
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static Path target25() {
        String configured = System.getenv("CODEPERCH_JFR25_HOME");
        Assumptions.assumeTrue(
                configured != null, "Set CODEPERCH_JFR25_HOME to test actual JDK 25 counters");
        return Path.of(configured);
    }

    private Process start(Path jdk, int agents, String main, Path log) throws Exception {
        List<String> args = new ArrayList<>();
        args.add(jdk.resolve("bin/java").toString());
        args.add("-Xmx128m");
        for (int i = 0; i < agents; i++)
            args.add("-javaagent:" + System.getProperty("codeperch.watch.agent"));
        args.add("-cp");
        args.add(
                System.getProperty("codeperch.experiment.classpath")
                        + File.pathSeparator
                        + Path.of(
                                ReceiptWatchTest.class
                                        .getProtectionDomain()
                                        .getCodeSource()
                                        .getLocation()
                                        .toURI()));
        args.add(main);
        return new ProcessBuilder(args)
                .directory(root.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
    }

    private static void send(BufferedWriter input, String... commands) throws IOException {
        for (String command : commands) {
            input.write(command);
            input.newLine();
        }
        input.flush();
    }

    private static void seen(Path file, String marker, int count) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < until) {
            if (Files.isRegularFile(file)
                    && Files.readAllLines(file).stream().filter(s -> s.contains(marker)).count()
                            >= count) return;
            Thread.sleep(30);
        }
        fail("Missing fixture observation " + marker);
    }
}
