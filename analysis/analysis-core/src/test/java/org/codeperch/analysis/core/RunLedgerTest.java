package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunLedgerTest {
    @TempDir Path temp;

    @Test
    void bindsAWindowOnlyToItsOriginalLiveWatchConnection() throws Exception {
        Path project = Files.createDirectory(temp.resolve("orders"));
        var ledger = new RunLedger(temp, project);
        var run =
                new RunLedger.Launch(
                        UUID.randomUUID(),
                        SourceAnchor.digest("fixture"),
                        "orders",
                        "Run",
                        1,
                        200,
                        120,
                        RunLedger.Entry.RECEIPT_WATCH,
                        100L);
        ledger.start(run);
        var link =
                new RunLedger.DebugLink(UUID.randomUUID(), run.runId(), 200, 100, 130, null, null);
        ledger.recordLink(link);
        var window = UUID.randomUUID();
        ledger.recordWindow(link, window);
        assertEquals(link, ledger.windowConnection(run.runId(), window, link.id()));
        assertNull(ledger.windowConnection(run.runId(), window, UUID.randomUUID()));
        assertNull(ledger.windowConnection(UUID.randomUUID(), window, link.id()));
        var closed = link.close(190, RunLedger.ConnectionEnd.DETACHED);
        ledger.recordLink(closed);
        assertEquals(closed, ledger.windowConnection(run.runId(), window, link.id()));
        assertThrows(java.io.IOException.class, () -> ledger.recordWindow(link, UUID.randomUUID()));
    }

    @Test
    void declinesAFileSystemWithoutLocalPermitSemantics() throws Exception {
        var uri = java.net.URI.create("jar:" + temp.resolve("fixture.zip").toUri());
        try (var fs = FileSystems.newFileSystem(uri, java.util.Map.of("create", "true"))) {
            var project = Files.createDirectory(fs.getPath("/orders"));
            var link =
                    new RunLedger.DebugLink(
                            UUID.randomUUID(), UUID.randomUUID(), 200, 100, 130, null, null);
            var denied =
                    assertThrows(
                            java.io.IOException.class,
                            () ->
                                    FixtureWindowPermit.issue(
                                            project,
                                            link,
                                            UUID.randomUUID(),
                                            SourceAnchor.digest("local class")));
            assertEquals("LOCAL_LOCK_UNSUPPORTED", denied.getMessage());
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    void reclaimsOnlyTheVerifiedLocalFixturePermit() throws Exception {
        var supported = java.util.Set.of("overlay", "ext4", "xfs", "btrfs", "tmpfs");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                supported.contains(Files.getFileStore(temp).type())
                        && supported.contains(Files.getFileStore(Path.of("/tmp")).type()),
                "Requires a supported local Linux file store");
        Path project = Files.createDirectory(temp.resolve("orders"));
        var link =
                new RunLedger.DebugLink(
                        UUID.randomUUID(), UUID.randomUUID(), 200, 100, 130, null, null);
        var window = UUID.randomUUID();
        var fingerprint = SourceAnchor.digest("local class");
        Path directory =
                Files.createDirectories(project.resolve("build/codeperch-fixture/link-200-100"));
        Files.setPosixFilePermissions(
                directory, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        Files.writeString(directory.resolve("identity"), fingerprint);
        assertThrows(
                java.io.IOException.class,
                () ->
                        FixtureWindowPermit.issue(
                                project, link, window, SourceAnchor.digest("wrong")));
        var issuedDirectory = Path.of("/tmp", "codeperch-order-" + window);
        try (var permit = FixtureWindowPermit.issue(project, link, window, fingerprint)) {
            assertTrue(
                    Files.isRegularFile(
                            issuedDirectory.resolve("permit"), LinkOption.NOFOLLOW_LINKS));
        }
        assertFalse(Files.exists(issuedDirectory, LinkOption.NOFOLLOW_LINKS));
        var movedId = UUID.randomUUID();
        var original = Path.of("/tmp", "codeperch-order-" + movedId);
        var moved = original.resolveSibling(original.getFileName() + "-moved");
        try (var permit = FixtureWindowPermit.issue(project, link, movedId, fingerprint)) {
            Files.move(original, moved);
            Files.createSymbolicLink(original, temp);
            Files.writeString(temp.resolve("permit"), "keep");
        }
        assertEquals("keep", Files.readString(temp.resolve("permit")));
        assertTrue(Files.isSymbolicLink(original));
        Files.delete(original);
        Files.delete(moved);
        var closed = link.close(190, RunLedger.ConnectionEnd.DETACHED);
        assertThrows(
                java.io.IOException.class,
                () -> FixtureWindowPermit.issue(project, closed, UUID.randomUUID(), fingerprint));
        Files.delete(directory.resolve("identity"));
        Files.createSymbolicLink(
                directory.resolve("identity"),
                Files.writeString(temp.resolve("other-build"), fingerprint));
        assertThrows(
                java.io.IOException.class,
                () -> FixtureWindowPermit.issue(project, link, UUID.randomUUID(), fingerprint));
    }

    @Test
    void keepsOnlyTestSummariesFromTheMatchingExecutionAcrossProcessExit() throws Exception {
        var ledger = new RunLedger(temp, Files.createDirectory(temp.resolve("project")));
        var key = SourceAnchor.digest("native");
        var app = new RunLedger.Launch(UUID.randomUUID(), key, "fixture", "Run", 10, 5000, 100);
        var test =
                new RunLedger.Launch(
                        UUID.randomUUID(),
                        key,
                        "fixture",
                        "Run",
                        11,
                        5001,
                        110,
                        RunLedger.Entry.NATIVE_JUNIT);
        ledger.start(app);
        ledger.start(test);
        var seen = new RunLedger.NativeTests(120, RunLedger.NativeTests.State.COMPLETED, 3, 0, 0);
        assertThrows(java.io.IOException.class, () -> ledger.observeTests(app.runId(), 10, seen));
        assertThrows(java.io.IOException.class, () -> ledger.observeTests(test.runId(), 10, seen));
        var first = ledger.observeTests(test.runId(), 11, seen);
        assertEquals(
                first,
                ledger.observeTests(
                        test.runId(), 11, new RunLedger.NativeTests(121, seen.state(), 3, 0, 0)));
        assertEquals(seen, ledger.end(test.runId(), 122, 0).tests());
        var ambiguous =
                ledger.observeTests(
                        test.runId(),
                        11,
                        new RunLedger.NativeTests(
                                123, RunLedger.NativeTests.State.FAILED, 3, 1, 0));
        assertEquals(RunLedger.NativeTests.State.CONFLICT, ambiguous.tests().state());
        assertEquals(ambiguous, ledger.observeTests(test.runId(), 11, seen));
        assertEquals(0, ambiguous.exitCode());
        var old = ReviewFile.JSON.readTree(ReviewFile.JSON.writeValueAsBytes(ledger.start(app)));
        ((com.fasterxml.jackson.databind.node.ObjectNode) old.get("launch")).remove("entry");
        ((com.fasterxml.jackson.databind.node.ObjectNode) old).remove("tests");
        var restored = ReviewFile.JSON.treeToValue(old, RunLedger.Receipt.class);
        assertEquals(RunLedger.Entry.APPLICATION, restored.launch().entry());
        assertNull(restored.tests());
    }

    @Test
    void separatesLaunchesWithReusedPidAndRestoresTerminatedHistory() throws Exception {
        var root = Files.createDirectory(temp.resolve("project"));
        var ledger = new RunLedger(temp, root);
        var key = SourceAnchor.digest("fixture");
        var first = new RunLedger.Launch(UUID.randomUUID(), key, "app", "Run", 10, 1700, 100);
        var second = new RunLedger.Launch(UUID.randomUUID(), key, "app", "Debug", 11, 1700, 110);
        assertEquals(1, ledger.start(first).generation());
        assertEquals(2, ledger.start(second).generation());
        assertEquals(1, ledger.start(first).generation());
        var ended = ledger.end(first.runId(), 120, 0);
        assertEquals(ended, ledger.end(first.runId(), 125, 0));
        assertEquals(
                java.util.List.of(ledger.start(second), ended),
                new RunLedger(temp, root).history());
        assertTrue(
                new RunLedger(temp, Files.createDirectory(temp.resolve("other")))
                        .history()
                        .isEmpty());
    }
}
