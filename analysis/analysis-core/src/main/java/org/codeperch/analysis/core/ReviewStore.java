package org.codeperch.analysis.core;

import static java.nio.file.StandardOpenOption.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;

/** 每条记录的 current 指针是提交点。崩溃遗留的未引用修订不会成为当前结果。 */
public final class ReviewStore {
    @FunctionalInterface
    interface PointerMove {
        void replace(Path temporary, Path target) throws IOException;
    }

    private static final int MAX_SELECTION = 16384;
    private final PointerMove pointerMove;
    private final java.time.Clock clock;
    private final Path analyses, privateConfig, projectRoot;

    public ReviewStore(Path privateConfig, Path projectRoot) throws IOException {
        this(privateConfig, projectRoot, ReviewStore::atomicMove);
    }

    ReviewStore(Path privateConfig, Path projectRoot, PointerMove pointerMove) throws IOException {
        this(privateConfig, projectRoot, pointerMove, java.time.Clock.systemUTC());
    }

    ReviewStore(
            Path privateConfig, Path projectRoot, PointerMove pointerMove, java.time.Clock clock)
            throws IOException {
        this.clock = clock;
        this.pointerMove = pointerMove;
        this.privateConfig = privateConfig;
        this.projectRoot = projectRoot.toRealPath();
        String key = SourceAnchor.digest(this.projectRoot.toString());
        analyses =
                privateConfig
                        .resolve("codeperch-analysis/projects")
                        .resolve(key)
                        .resolve("analyses");
    }

    public List<String> ids() throws IOException {
        if (!Files.exists(analyses)) return List.of();
        try (var dirs = Files.list(analyses)) {
            return dirs.filter(p -> Files.isRegularFile(p.resolve("current")))
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private Path directory(String id) throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,96}")) throw new IOException("INVALID_ID");
        return analyses.resolve(id);
    }

    public Review read(String id) throws IOException {
        return snapshot(id).review();
    }

    public enum RequestState {
        PENDING,
        CANCELLED,
        CLAIMED,
        APPLIED
    }

    public record Lease(
            String clientDigest,
            String tokenDigest,
            String grantId,
            long expiresAt,
            int baseRevision) {
        public Lease {
            if (!digest(clientDigest)
                    || !digest(tokenDigest)
                    || !identifier(grantId)
                    || expiresAt < 1
                    || baseRevision < 1) throw new IllegalArgumentException("INVALID_REQUEST");
        }
    }

    public record Applied(
            String proposalId,
            String payloadDigest,
            String receiptId,
            String resultId,
            int revision) {
        public Applied {
            if (!identifier(proposalId)
                    || !digest(payloadDigest)
                    || !identifier(receiptId)
                    || !identifier(resultId)
                    || revision < 2) throw new IllegalArgumentException("INVALID_REQUEST");
        }
    }

    @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record Request(
            String requestId, String questionId, RequestState state, Lease lease, Applied applied) {
        public Request(String requestId, String questionId, RequestState state) {
            this(requestId, questionId, state, null, null);
        }

        public Request {
            if (requestId == null
                    || !requestId.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
                    || !identifier(questionId)
                    || state == null
                    || (state == RequestState.CLAIMED || state == RequestState.APPLIED)
                            != (lease != null)
                    || (state == RequestState.APPLIED) != (applied != null))
                throw new IllegalArgumentException("INVALID_REQUEST");
        }

        public boolean available(long now) {
            return state == RequestState.PENDING
                    || (state == RequestState.CLAIMED && now >= lease.expiresAt());
        }
    }

    private static boolean digest(String text) {
        return text != null && text.matches("[a-f0-9]{64}");
    }

    private static boolean identifier(String text) {
        return text != null && text.matches("[a-zA-Z0-9_-]{1,96}");
    }

    public record Snapshot(Review review, List<Request> requests) {}

    public Snapshot snapshot(String id) throws IOException {
        Path dir = directory(id);
        return snapshot(dir, LocalHead.read(dir));
    }

    private static Review revision(Path dir, String hash) throws IOException {
        if (!digest(hash)) throw new IOException("CORRUPT_SNAPSHOT");
        var review = ReviewFile.read(dir.resolve(hash + ".json"), hash);
        if (!dir.getFileName().toString().equals(review.analysisId()))
            throw new IOException("CORRUPT_SNAPSHOT");
        return review;
    }

    private static Snapshot snapshot(Path dir, LocalHead head) throws IOException {
        var review = revision(dir, head.reviewHash());
        var questions =
                review.questions().stream()
                        .map(Review.Question::id)
                        .collect(java.util.stream.Collectors.toSet());
        if (head.requests().stream().anyMatch(r -> !questions.contains(r.questionId())))
            throw new IOException("CORRUPT_SNAPSHOT");
        return new Snapshot(review, head.requests());
    }

    public String excerpt(String id) throws IOException {
        Path file = directory(id).resolve("selected.txt");
        if (Files.notExists(file)) return "";
        try (var input = Files.newInputStream(file)) {
            // 每个 UTF-16 代码单元至多占三个 UTF-8 字节，仍按采集时的字符上限复核。
            var bytes = input.readNBytes(MAX_SELECTION * 3 + 1);
            if (bytes.length > MAX_SELECTION * 3) throw new IOException("LIMIT_EXCEEDED");
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
            if (text.length() > MAX_SELECTION) throw new IOException("LIMIT_EXCEEDED");
            return text.toString();
        }
    }

    public record Created(String analysisId, int revision) {}

    public Created create(SelectionGrant grant, String selectionId, String question, String key)
            throws IOException {
        if (selectionId == null
                || !selectionId.matches("[a-f0-9-]{36}")
                || key == null
                || !key.matches("[A-Za-z0-9_.-]{1,96}")
                || question == null
                || question.isBlank()
                || question.length() > 4096
                || !StandardCharsets.UTF_8.newEncoder().canEncode(question))
            throw new IOException("INVALID_REQUEST");
        String id = "mcp-" + SourceAnchor.digest(analyses.getParent().getFileName() + ":" + key);
        String fingerprint = SourceAnchor.digest(selectionId + ":" + question);
        Path dir = directory(id);
        if (committedReceipt(dir, fingerprint)) {
            return new Created(id, 1);
        }
        var source = grant.reserveQuestion(selectionId, key);
        boolean saved = false;
        try {
            save(Review.create(source, question, id), 0, "", fingerprint, true);
            saved = true;
        } catch (IOException failure) {
            // 替换已生效、确认却丢失时，以提交点判定。读取也失败则保留该授权的请求键。
            try {
                saved = committedReceipt(dir, fingerprint);
            } catch (IOException unreadable) {
                saved = true;
                failure.addSuppressed(unreadable);
                throw failure;
            }
            if (!saved) throw failure;
        } finally {
            grant.finishQuestion(selectionId, key, saved);
        }
        return new Created(id, 1);
    }

    private static boolean committedReceipt(Path dir, String fingerprint) throws IOException {
        try {
            Files.readAttributes(
                    dir.resolve("current"), java.nio.file.attribute.BasicFileAttributes.class);
        } catch (NoSuchFileException missing) {
            return false;
        }
        return matchesReceipt(dir, fingerprint);
    }

    private static boolean matchesReceipt(Path dir, String fingerprint) throws IOException {
        try (var input = Files.newInputStream(dir.resolve("create.sha256"))) {
            return java.util.Arrays.equals(
                    input.readNBytes(65), fingerprint.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    public Review pinComparison(Review base, String question, ComparisonReference pair, String text)
            throws IOException {
        var fact = verify(pair);
        String evidenceId = "e-" + java.util.UUID.randomUUID();
        var next = base.observe(question, evidenceId, fact, text);
        return save(next, base.revision(), "", null, false, pair);
    }

    public ObservedComparison verify(ComparisonReference pair) throws IOException {
        return pair.verify(
                new RecordingImports(privateConfig, projectRoot),
                new RunLedger(privateConfig, projectRoot));
    }

    /** 只在点击时重新核对刚才显示的单次运行、整份录制和所选 span。 */
    public SourceAnchor recordedSite(
            RuntimeRecording shown, RecordingSource witness, RuntimeRecording.Span selected)
            throws IOException {
        if (!shown.hasCheckedTrace() || !shown.importId().equals(witness.importId()))
            throw new IOException("UNVERIFIED_RUNTIME_SOURCE");
        var reloaded = new RecordingImports(privateConfig, projectRoot).load(shown.importId());
        if (!shown.projectionSha256().equals(reloaded.projectionSha256())
                || selected.fixtureSite() == null
                || !reloaded.spans().contains(selected))
            throw new IOException("OBSERVATION_MISMATCH");
        var sources = new RunLedger(privateConfig, projectRoot).sources(shown.importId());
        if (!sources.equals(List.of(witness))) throw new IOException("UNVERIFIED_RUNTIME_SOURCE");
        return selected.fixtureSite().anchor();
    }

    public SourceAnchor fixtureSite(ComparisonReference.Side side) throws IOException {
        return ComparisonReference.fixtureSite(
                side,
                new RecordingImports(privateConfig, projectRoot),
                new RunLedger(privateConfig, projectRoot));
    }

    public ComparisonReference comparison(String analysisId, String evidenceId) throws IOException {
        if (evidenceId == null || !evidenceId.matches("e-[a-f0-9-]{36}"))
            throw new IOException("INVALID_REFERENCE");
        var file = directory(analysisId).resolve("comparisons").resolve(evidenceId + ".json");
        if (!Files.isRegularFile(file)) throw new IOException("MISSING_RUNTIME_SOURCE");
        try (var in = Files.newInputStream(file)) {
            var bytes = in.readNBytes(2049);
            if (bytes.length > 2048) throw new IOException("INVALID_REFERENCE");
            return ReviewFile.JSON.readValue(bytes, ComparisonReference.class);
        }
    }

    public Review save(Review next, int baseRevision, String selectedText) throws IOException {
        return save(next, baseRevision, selectedText, null, false);
    }

    public Review saveQuestion(Review next, int baseRevision, String selectedText)
            throws IOException {
        return save(next, baseRevision, selectedText, null, true);
    }

    private Review save(
            Review next,
            int baseRevision,
            String selectedText,
            String createFingerprint,
            boolean enqueue)
            throws IOException {
        return save(next, baseRevision, selectedText, createFingerprint, enqueue, null);
    }

    private Review save(
            Review next,
            int baseRevision,
            String selectedText,
            String createFingerprint,
            boolean enqueue,
            ComparisonReference privateBasis)
            throws IOException {
        byte[] data = ReviewFile.encode(next);
        Path dir = directory(next.analysisId());
        Files.createDirectories(dir);
        return locked(
                dir,
                () -> {
                    LocalHead previous = null;
                    try {
                        previous = LocalHead.read(dir);
                    } catch (NoSuchFileException missing) {
                        if (baseRevision != 0) throw new IOException("REVISION_CONFLICT");
                    }
                    Review current = null;
                    if (previous != null) {
                        current = snapshot(dir, previous).review();
                        if (createFingerprint != null) {
                            if (matchesReceipt(dir, createFingerprint)) return current;
                            throw new IOException("REQUEST_CONFLICT");
                        }
                        if (current.equals(next)) return current;
                        if (baseRevision != current.revision()
                                || next.revision() != baseRevision + 1)
                            throw new IOException("REVISION_CONFLICT");
                    }
                    if (privateBasis != null) {
                        // 先核对修订，再保存不可变依据；最后一次 current 替换对读者发布二者。
                        var folder = dir.resolve("comparisons");
                        Files.createDirectories(folder);
                        writeAtomic(
                                folder.resolve(next.evidence().getLast().id() + ".json"),
                                ReviewFile.JSON.writeValueAsBytes(privateBasis));
                    }
                    String hash = SourceAnchor.digestBytes(data);
                    writeAtomic(dir.resolve(hash + ".json"), data);
                    if (baseRevision == 0) {
                        if (selectedText.length() > MAX_SELECTION)
                            throw new IOException("LIMIT_EXCEEDED");
                        // 首次提交的回执和快照共用 current 提交点。导入会清理中断遗留的回执。
                        if (createFingerprint == null)
                            Files.deleteIfExists(dir.resolve("create.sha256"));
                        else
                            writeAtomic(
                                    dir.resolve("create.sha256"),
                                    createFingerprint.getBytes(StandardCharsets.US_ASCII));
                        writeAtomic(
                                dir.resolve("selected.txt"),
                                selectedText.getBytes(StandardCharsets.UTF_8));
                    }
                    var requests = new java.util.ArrayList<Request>();
                    if (previous != null) {
                        requests.addAll(previous.requests());
                        writeAtomic(
                                dir.resolve(hash + ".parent"),
                                previous.reviewHash().getBytes(StandardCharsets.US_ASCII));
                    }
                    if (enqueue) {
                        var before =
                                current == null ? List.<Review.Question>of() : current.questions();
                        if (next.questions().size() != before.size() + 1
                                || !next.questions().subList(0, before.size()).equals(before))
                            throw new IOException("INVALID_REQUEST");
                        requests.add(pending(next.questions().getLast().id()));
                    }
                    var questions =
                            next.questions().stream()
                                    .map(Review.Question::id)
                                    .collect(java.util.stream.Collectors.toSet());
                    if (requests.stream().anyMatch(r -> !questions.contains(r.questionId())))
                        throw new IOException("INVALID_REFERENCE");
                    commit(
                            dir,
                            new LocalHead(
                                    previous == null ? 1 : previous.version(), hash, requests));
                    return next;
                });
    }

    private static Request pending(String question) {
        return new Request(java.util.UUID.randomUUID().toString(), question, RequestState.PENDING);
    }

    /** 用户指令绑定其看过的请求 ID；迟到的取消不能影响重新排队的请求。 */
    public Snapshot changeRequest(
            String id, int revision, String question, String expectedRequest, boolean enqueue)
            throws IOException {
        Path dir = directory(id);
        return locked(
                dir,
                () -> {
                    var head = LocalHead.read(dir);
                    var old = snapshot(dir, head);
                    if (old.review().revision() != revision)
                        throw new IOException("REVISION_CONFLICT");
                    if (old.review().questions().stream().noneMatch(q -> q.id().equals(question)))
                        throw new IOException("INVALID_REFERENCE");
                    var requests = new java.util.ArrayList<>(head.requests());
                    var current =
                            requests.stream()
                                    .filter(r -> r.questionId().equals(question))
                                    .findFirst()
                                    .orElse(null);
                    if (!java.util.Objects.equals(
                            expectedRequest, current == null ? null : current.requestId()))
                        throw new IOException("REQUEST_CONFLICT");
                    if (current != null && current.state() == RequestState.APPLIED)
                        throw new IOException("REQUEST_ALREADY_APPLIED");
                    if (enqueue && current != null && current.state() == RequestState.CLAIMED)
                        throw new IOException("REQUEST_CONFLICT");
                    if (enqueue && current != null && current.state() == RequestState.PENDING)
                        return old;
                    if (!enqueue && current == null) throw new IOException("INVALID_REFERENCE");
                    if (!enqueue && current.state() == RequestState.CANCELLED) return old;
                    requests.remove(current);
                    requests.add(
                            enqueue
                                    ? pending(question)
                                    : new Request(
                                            current.requestId(), question, RequestState.CANCELLED));
                    var updated = new LocalHead(head.version(), head.reviewHash(), requests);
                    commit(dir, updated);
                    return new Snapshot(old.review(), updated.requests());
                });
    }

    public record Claimed(String leaseToken, int baseRevision, long expiresAt) {}

    public record Receipt(String receiptId, String resultId, int revision) {}

    private static Request request(LocalHead head, String requestId) throws IOException {
        return head.requests().stream()
                .filter(r -> r.requestId().equals(requestId))
                .findFirst()
                .orElseThrow(() -> new IOException("INVALID_REFERENCE"));
    }

    private static LocalHead replace(LocalHead head, String hash, Request previous, Request next) {
        var items = new java.util.ArrayList<>(head.requests());
        items.set(items.indexOf(previous), next);
        return new LocalHead(2, hash, items);
    }

    public Claimed claim(SharedReviews grants, String analysisId, String requestId, String clientId)
            throws IOException {
        if (!identifier(clientId) || !identifier(requestId))
            throw new IOException("INVALID_REQUEST");
        var approved = grants.permit(analysisId, requestId);
        Path dir = directory(analysisId);
        return locked(
                dir,
                () -> {
                    var head = LocalHead.read(dir);
                    int base = snapshot(dir, head).review().revision();
                    if (base != approved.revision()
                            || !approved.equals(grants.permit(analysisId, requestId)))
                        throw new IOException("REVISION_CONFLICT");
                    var old = request(head, requestId);
                    long now = clock.millis();
                    if (!old.available(now))
                        throw new IOException(
                                old.state() == RequestState.CLAIMED
                                        ? "BUSY"
                                        : "REQUEST_NOT_PENDING");
                    String token = java.util.UUID.randomUUID().toString();
                    var lease =
                            new Lease(
                                    SourceAnchor.digest(clientId),
                                    SourceAnchor.digest(token),
                                    approved.grantId(),
                                    now + 120000,
                                    base);
                    var next =
                            new Request(
                                    requestId, old.questionId(), RequestState.CLAIMED, lease, null);
                    commit(dir, replace(head, head.reviewHash(), old, next));
                    return new Claimed(token, base, lease.expiresAt());
                });
    }

    public Receipt apply(
            SharedReviews grants,
            String analysisId,
            String requestId,
            String token,
            int base,
            String proposal,
            String kind,
            String evidence,
            String text)
            throws IOException {
        if (!identifier(requestId)
                || !identifier(token)
                || !identifier(proposal)
                || !identifier(evidence)
                || base < 1
                || !("finding".equals(kind) || "followUp".equals(kind))
                || text == null
                || text.isBlank()
                || text.length() > 4096
                || !StandardCharsets.UTF_8.newEncoder().canEncode(text))
            throw new IOException("INVALID_REQUEST");
        Path dir = directory(analysisId);
        String payload = SourceAnchor.digest(base + "\n" + kind + "\n" + evidence + "\n" + text);
        String tokenDigest = SourceAnchor.digest(token);
        // 旧租约可凭原凭证取回已提交的回执。未授权的失败对外不区分记录是否存在。
        try {
            grants.permit(analysisId, requestId);
        } catch (IOException ungranted) {
            LocalHead head;
            try {
                head = LocalHead.read(dir);
            } catch (IOException unavailable) {
                throw ungranted;
            }
            for (var row : head.requests()) {
                if (row.requestId().equals(requestId)
                        && row.lease() != null
                        && row.lease().tokenDigest().equals(tokenDigest)) {
                    if (row.applied() != null) return replay(row.applied(), proposal, payload);
                    if (clock.millis() >= row.lease().expiresAt())
                        throw new IOException("LEASE_EXPIRED");
                }
            }
            throw ungranted;
        }
        return locked(
                dir,
                () -> {
                    var head = LocalHead.read(dir);
                    var old = request(head, requestId);
                    if (old.lease() == null || !old.lease().tokenDigest().equals(tokenDigest))
                        throw new IOException("LEASE_EXPIRED");
                    if (old.applied() != null) return replay(old.applied(), proposal, payload);
                    if (clock.millis() >= old.lease().expiresAt())
                        throw new IOException("LEASE_EXPIRED");
                    var review = snapshot(dir, head).review();
                    var permit = grants.permit(analysisId, requestId);
                    if (!permit.grantId().equals(old.lease().grantId()))
                        throw new IOException("LEASE_EXPIRED");
                    if (base != old.lease().baseRevision()
                            || base != review.revision()
                            || base != permit.revision())
                        throw new IOException("REVISION_CONFLICT");
                    var cited = review.sourceFor(old.questionId());
                    var target =
                            review.questions().stream()
                                    .filter(q -> q.id().equals(old.questionId()))
                                    .findFirst()
                                    .orElseThrow();
                    if (!cited.id().equals(evidence) || !cited.anchorId().equals(target.anchorId()))
                        throw new IOException("INVALID_REFERENCE");
                    boolean finding = kind.equals("finding");
                    if ((finding ? review.findings().size() : review.questions().size()) >= 200)
                        throw new IOException("LIMIT_EXCEEDED");
                    var next =
                            finding
                                    ? review.pin(target.id(), text)
                                    : review.follow(target.id(), text);
                    String result =
                            finding
                                    ? next.findings().getLast().id()
                                    : next.questions().getLast().id();
                    var applied =
                            new Applied(
                                    proposal,
                                    payload,
                                    java.util.UUID.randomUUID().toString(),
                                    result,
                                    next.revision());
                    var consumed =
                            new Request(
                                    requestId,
                                    target.id(),
                                    RequestState.APPLIED,
                                    old.lease(),
                                    applied);
                    byte[] data = ReviewFile.encode(next);
                    String hash = SourceAnchor.digestBytes(data);
                    writeAtomic(dir.resolve(hash + ".json"), data);
                    writeAtomic(
                            dir.resolve(hash + ".parent"),
                            head.reviewHash().getBytes(StandardCharsets.US_ASCII));
                    if (clock.millis() >= old.lease().expiresAt())
                        throw new IOException("LEASE_EXPIRED");
                    if (!permit.equals(grants.permit(analysisId, requestId)))
                        throw new IOException("WRITE_NOT_GRANTED");
                    commit(dir, replace(head, hash, old, consumed));
                    return new Receipt(applied.receiptId(), result, applied.revision());
                });
    }

    private static Receipt replay(Applied accepted, String proposal, String payload)
            throws IOException {
        if (!accepted.proposalId().equals(proposal) || !accepted.payloadDigest().equals(payload))
            throw new IOException("REQUEST_CONFLICT");
        return new Receipt(accepted.receiptId(), accepted.resultId(), accepted.revision());
    }

    private void commit(Path dir, LocalHead head) throws IOException {
        writeAtomic(dir.resolve("current"), head.encode(), pointerMove);
    }

    @FunctionalInterface
    private interface Change<T> {
        T run() throws IOException;
    }

    private static <T> T locked(Path dir, Change<T> change) throws IOException {
        try (var channel = FileChannel.open(dir.resolve("lock"), CREATE, WRITE);
                var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("BUSY");
            return change.run();
        } catch (OverlappingFileLockException busy) {
            throw new IOException("BUSY");
        }
    }

    /** 从已提交指针向上读取，排除失败写入遗留的孤立文件。 */
    public List<Review> history(String id) throws IOException {
        Path dir = directory(id);
        String hash = LocalHead.read(dir).reviewHash();
        var reviews = new java.util.ArrayList<Review>();
        while (reviews.size() < 20) {
            var version = revision(dir, hash);
            if (!reviews.isEmpty() && version.revision() != reviews.getLast().revision() - 1)
                throw new IOException("CORRUPT_SNAPSHOT");
            reviews.add(version);
            if (reviews.size() == 20) break;
            // 导入的第一份记录可能不是修订 1。只有存在父指针时才要求连续。
            var parent = dir.resolve(hash + ".parent");
            if (Files.notExists(parent, LinkOption.NOFOLLOW_LINKS)) break;
            if (!Files.isRegularFile(parent, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("CORRUPT_SNAPSHOT");
            try (var input = Files.newInputStream(parent, LinkOption.NOFOLLOW_LINKS)) {
                hash = new String(input.readNBytes(65), StandardCharsets.US_ASCII);
            }
        }
        return List.copyOf(reviews);
    }

    public void keepVersion(String digest, String content) throws IOException {
        if (!SourceAnchor.digest(content).equals(digest)) throw new IOException("SOURCE_DRIFT");
        Path versions = analyses.getParent().resolve("versions");
        Files.createDirectories(versions);
        writeAtomic(versions.resolve(digest), content.getBytes(StandardCharsets.UTF_8));
    }

    public String version(String digest) throws IOException {
        if (!digest.matches("[0-9a-f]{64}")) throw new IOException("INVALID_REFERENCE");
        Path path = analyses.getParent().resolve("versions").resolve(digest);
        if (!Files.isRegularFile(path)) throw new IOException("MISSING_DIFF_VERSION");
        byte[] data;
        try (var input = Files.newInputStream(path)) {
            data = input.readNBytes(SourceAnchor.MAX_BYTES + 1);
        }
        if (data.length > SourceAnchor.MAX_BYTES) throw new IOException("LIMIT_EXCEEDED");
        String text = new String(data, StandardCharsets.UTF_8);
        if (!SourceAnchor.digest(text).equals(digest)) throw new IOException("SOURCE_DRIFT");
        return text;
    }

    private static void atomicMove(Path temporary, Path target) throws IOException {
        Files.move(
                temporary,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    private static void writeAtomic(Path target, byte[] bytes) throws IOException {
        writeAtomic(target, bytes, ReviewStore::atomicMove);
    }

    private static void writeAtomic(Path target, byte[] bytes, PointerMove move)
            throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), ".pending-", ".tmp");
        try {
            try (var file = FileChannel.open(tmp, WRITE)) {
                var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) file.write(buffer);
                file.force(true);
            }
            move.replace(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
