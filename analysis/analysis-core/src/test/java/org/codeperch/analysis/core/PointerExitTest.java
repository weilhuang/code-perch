package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.time.Clock;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class PointerExitTest {
    @TempDir Path project;
    private static final SourceAnchor SOURCE =
            new SourceAnchor("Policy.java", SourceAnchor.digest("x"), 1, 1);

    @ParameterizedTest(name = "{displayName} committed={0}")
    @ValueSource(booleans = {false, true})
    void onlyCommittedCreationCanBeReplayedAfterProcessExit(boolean committed) throws Exception {
        interrupted("create", committed);

        var store = new ReviewStore(project, project);
        var empty = new SelectionGrant(Clock.systemUTC());
        String oldSelection = Files.readString(project.resolve("fixture-selection"));
        if (committed) {
            var original = store.create(empty, oldSelection, "fixture?", "create-1");
            assertEquals(1, original.revision());
            assertEquals(original, store.create(empty, oldSelection, "fixture?", "create-1"));
            assertEquals(1, store.history(original.analysisId()).size());
            assertEquals(
                    ReviewStore.RequestState.PENDING,
                    store.snapshot(original.analysisId()).requests().getFirst().state());
        } else {
            assertTrue(store.ids().isEmpty());
            assertEquals(
                    "STALE_SELECTION",
                    assertThrows(
                                    IOException.class,
                                    () -> store.create(empty, oldSelection, "fixture?", "create-1"))
                            .getMessage());
            var fresh = empty.allow(SOURCE, true);
            assertEquals(
                    1, store.create(empty, fresh.selectionId(), "fixture?", "create-1").revision());
        }
        assertEquals(1, store.ids().size());
    }

    @ParameterizedTest(name = "{displayName} committed={0}")
    @ValueSource(booleans = {false, true})
    void cancelledRequestAndReviewRecoverFromOnePointer(boolean committed) throws Exception {
        var store = new ReviewStore(project, project);
        var review = store.saveQuestion(Review.create(SOURCE, "private?"), 0, "source");
        String pendingId = store.snapshot(review.analysisId()).requests().getFirst().requestId();
        interrupted("cancel", committed);
        var recovered = new ReviewStore(project, project).snapshot(review.analysisId());
        assertEquals(review, recovered.review());
        assertEquals(pendingId, recovered.requests().getFirst().requestId());
        assertEquals(
                committed ? ReviewStore.RequestState.CANCELLED : ReviewStore.RequestState.PENDING,
                recovered.requests().getFirst().state());
    }

    @ParameterizedTest(name = "{displayName} committed={0}")
    @ValueSource(booleans = {false, true})
    void applicationConsumesTheRequestAtTheSameCommitAsItsFinding(boolean committed)
            throws Exception {
        interrupted("apply", committed);
        Path retained = project.resolve("client-retry.tmp");
        String token = Files.readString(retained);
        Files.delete(retained);
        var store = new ReviewStore(project, project);
        String id = store.ids().getFirst();
        var snapshot = store.snapshot(id);
        var row = snapshot.requests().getFirst();
        assertEquals(committed ? 2 : 1, snapshot.review().revision());
        assertEquals(committed ? 1 : 0, snapshot.review().findings().size());
        assertEquals(
                committed ? ReviewStore.RequestState.APPLIED : ReviewStore.RequestState.CLAIMED,
                row.state());
        var empty = new SharedReviews(Clock.systemUTC());
        if (committed) {
            var receipt =
                    store.apply(
                            empty,
                            id,
                            row.requestId(),
                            token,
                            1,
                            "p",
                            "finding",
                            "e1",
                            "Source interpretation");
            assertEquals(row.applied().receiptId(), receipt.receiptId());
            assertEquals(snapshot.review().findings().getFirst().id(), receipt.resultId());
        } else {
            assertEquals(
                    "WRITE_NOT_GRANTED",
                    assertThrows(
                                    IOException.class,
                                    () ->
                                            store.apply(
                                                    empty,
                                                    id,
                                                    row.requestId(),
                                                    token,
                                                    1,
                                                    "p",
                                                    "finding",
                                                    "e1",
                                                    "Source interpretation"))
                            .getMessage());
        }
        assertEquals(snapshot.review().revision(), store.history(id).size());
    }

    private void interrupted(String operation, boolean committed) throws Exception {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        String java =
                bin.resolve(Files.isRegularFile(bin.resolve("java.exe")) ? "java.exe" : "java")
                        .toString();
        Process child =
                new ProcessBuilder(
                                java,
                                "-cp",
                                System.getProperty("codeperch.test.classpath"),
                                PointerExitTest.class.getName(),
                                project.toString(),
                                Boolean.toString(committed),
                                operation)
                        .redirectErrorStream(true)
                        .redirectOutput(project.resolve("child.log").toFile())
                        .start();
        try {
            assertTrue(child.waitFor(25, TimeUnit.SECONDS));
            assertEquals(
                    73,
                    child.exitValue(),
                    () -> "Child failed; see " + project.resolve("child.log"));
        } finally {
            child.destroyForcibly();
        }
    }

    // 仅由测试创建的子 JVM 进入。在临时指针已写入、最终重命名前后直接结束进程。
    public static void main(String[] args) throws IOException {
        Path root = Path.of(args[0]);
        boolean commit = Boolean.parseBoolean(args[1]);
        var store =
                new ReviewStore(
                        root,
                        root,
                        (temporary, target) -> {
                            if (commit)
                                Files.move(
                                        temporary,
                                        target,
                                        StandardCopyOption.ATOMIC_MOVE,
                                        StandardCopyOption.REPLACE_EXISTING);
                            Runtime.getRuntime().halt(73);
                        });
        if (args[2].equals("apply")) {
            var normal = new ReviewStore(root, root);
            var review = normal.saveQuestion(Review.create(SOURCE, "fixture?"), 0, "");
            var snap = normal.snapshot(review.analysisId());
            String request = snap.requests().getFirst().requestId();
            var grants = new SharedReviews(Clock.systemUTC());
            grants.allow(
                    SharedReviews.Preview.prepare(
                            snap, java.util.List.of("public?"), java.util.List.of()),
                    request);
            var lease = normal.claim(grants, review.analysisId(), request, "fixture");
            // 模拟客户端在 IDE 外保留回执重试所需的凭证。仅使用 JUnit 临时目录。
            Files.writeString(root.resolve("client-retry.tmp"), lease.leaseToken());
            store.apply(
                    grants,
                    review.analysisId(),
                    request,
                    lease.leaseToken(),
                    1,
                    "p",
                    "finding",
                    "e1",
                    "Source interpretation");
            throw new AssertionError("Expected process exit during apply");
        }
        if (args[2].equals("cancel")) {
            String id = store.ids().getFirst();
            var pending = store.snapshot(id).requests().getFirst();
            store.changeRequest(id, 1, pending.questionId(), pending.requestId(), false);
            throw new AssertionError("Expected process exit during cancellation");
        }
        var grant = new SelectionGrant(Clock.systemUTC());
        var selection = grant.allow(SOURCE, true).selectionId();
        Files.writeString(root.resolve("fixture-selection"), selection);
        store.create(grant, selection, "fixture?", "create-1");
        throw new AssertionError("Pointer replacement did not terminate fixture JVM");
    }
}
