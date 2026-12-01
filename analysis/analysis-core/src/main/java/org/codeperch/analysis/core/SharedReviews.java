package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

/** 项目内只保留用户看过并授权的脱敏快照。翻页期间目录改变时须重新开始。 */
public final class SharedReviews {
    public static final class Preview {
        private final String analysisId;
        private final int revision;
        private final String json;
        private final List<ReviewStore.Request> pending;

        private Preview(
                String analysisId, int revision, String json, List<ReviewStore.Request> pending) {
            this.analysisId = analysisId;
            this.revision = revision;
            this.json = json;
            this.pending = List.copyOf(pending);
        }

        public String analysisId() {
            return analysisId;
        }

        public int revision() {
            return revision;
        }

        public String json() {
            return json;
        }

        public List<ReviewStore.Request> pending() {
            return pending;
        }

        public static Preview prepare(Review local, List<String> questions, List<String> findings)
                throws IOException {
            return prepare(new ReviewStore.Snapshot(local, List.of()), questions, findings);
        }

        public static Preview prepare(
                ReviewStore.Snapshot snapshot, List<String> questions, List<String> findings)
                throws IOException {
            var local = snapshot.review();
            var safe = local.share(questions, findings);
            byte[] bytes = ReviewFile.encode(safe);
            var pending =
                    snapshot.requests().stream()
                            .filter(r -> r.available(System.currentTimeMillis()))
                            .map(
                                    r ->
                                            new ReviewStore.Request(
                                                    r.requestId(),
                                                    r.questionId(),
                                                    ReviewStore.RequestState.PENDING))
                            .toList();
            if (bytes.length + ReviewFile.JSON.writeValueAsBytes(pending).length > 32768)
                throw new IOException("LIMIT_EXCEEDED");
            return new Preview(
                    safe.analysisId(),
                    safe.revision(),
                    new String(bytes, StandardCharsets.UTF_8),
                    pending);
        }
    }

    public record Item(String analysisId, int revision, Instant expiresAt) {}

    public record Page(List<Item> items, String nextCursor) {}

    private record Entry(
            Preview preview, Instant expiresAt, String writableRequest, String grantId) {}

    private final Clock clock;
    private final TreeMap<String, Entry> shared = new TreeMap<>();
    private String generation = UUID.randomUUID().toString();

    public SharedReviews(Clock clock) {
        this.clock = clock;
    }

    public synchronized void allow(Preview preview) throws IOException {
        allow(preview, null);
    }

    public synchronized void allow(Preview preview, String writableRequest) throws IOException {
        expire();
        if (writableRequest != null
                && preview.pending.stream().noneMatch(r -> r.requestId().equals(writableRequest)))
            throw new IOException("INVALID_REFERENCE");
        if (shared.size() >= 20 && !shared.containsKey(preview.analysisId()))
            throw new IOException("LIMIT_EXCEEDED");
        shared.put(
                preview.analysisId(),
                new Entry(
                        preview,
                        clock.instant().plusSeconds(120),
                        writableRequest,
                        UUID.randomUUID().toString()));
        changed();
    }

    record Permit(String grantId, int revision) {}

    synchronized Permit permit(String analysisId, String requestId) throws IOException {
        expire();
        var entry = shared.get(analysisId);
        if (entry == null || !requestId.equals(entry.writableRequest))
            throw new IOException("WRITE_NOT_GRANTED");
        return new Permit(entry.grantId, entry.preview.revision);
    }

    public synchronized Page list(String cursor) throws IOException {
        expire();
        java.util.NavigableMap<String, Entry> candidates = shared;
        if (!cursor.isEmpty()) {
            String prefix = generation + ".";
            if (cursor.length() > 140 || !cursor.startsWith(prefix))
                throw new IOException("STALE_CURSOR");
            String last = cursor.substring(prefix.length());
            if (!shared.containsKey(last)) throw new IOException("STALE_CURSOR");
            candidates = shared.tailMap(last, false);
        }
        var page =
                candidates.values().stream()
                        .limit(5)
                        .map(
                                e ->
                                        new Item(
                                                e.preview.analysisId(),
                                                e.preview.revision(),
                                                e.expiresAt))
                        .toList();
        String next =
                candidates.size() > page.size()
                        ? generation + "." + page.getLast().analysisId()
                        : null;
        return new Page(page, next);
    }

    public record Available(String analysisId, int revision, String requestId, String questionId) {}

    public record Requests(List<Available> items, String nextCursor) {}

    private record Catalog(String generation, List<Preview> previews) {}

    private synchronized Catalog catalog(String analysisId) {
        expire();
        var approved =
                shared.values().stream()
                        .map(Entry::preview)
                        .filter(p -> analysisId.isEmpty() || p.analysisId.equals(analysisId))
                        .toList();
        return new Catalog(generation, approved);
    }

    public Requests requests(ReviewStore store, String analysisId, String cursor)
            throws IOException {
        if (analysisId.length() > 96 || cursor.length() > 160)
            throw new IOException("INVALID_REQUEST");
        var catalog = catalog(analysisId);
        var items = new java.util.ArrayList<Available>();
        for (var preview : catalog.previews) {
            if (preview.pending.isEmpty()) continue;
            var saved = store.snapshot(preview.analysisId);
            if (preview.revision != saved.review().revision()) continue;
            var live =
                    saved.requests().stream()
                            .filter(r -> r.available(clock.millis()))
                            .map(ReviewStore.Request::requestId)
                            .collect(java.util.stream.Collectors.toSet());
            for (var approved : preview.pending) {
                if (live.contains(approved.requestId()))
                    items.add(
                            new Available(
                                    preview.analysisId,
                                    preview.revision,
                                    approved.requestId(),
                                    approved.questionId()));
            }
        }
        String prefix =
                SourceAnchor.digest(catalog.generation + "/" + analysisId + "/" + items) + ".";
        int offset = 0;
        if (!cursor.isEmpty()) {
            if (!cursor.startsWith(prefix)
                    || !cursor.substring(prefix.length()).matches("[1-9][0-9]{0,3}"))
                throw new IOException("STALE_CURSOR");
            offset = Integer.parseInt(cursor.substring(prefix.length()));
            if (offset >= items.size() || offset % 20 != 0) throw new IOException("STALE_CURSOR");
        }
        int end = Math.min(offset + 20, items.size());
        synchronized (this) {
            expire();
            if (!catalog.generation.equals(generation)) throw new IOException("STALE_CURSOR");
            return new Requests(
                    List.copyOf(items.subList(offset, end)),
                    end == items.size() ? null : prefix + end);
        }
    }

    public synchronized Preview read(String id) throws IOException {
        expire();
        var entry = shared.get(id);
        if (entry == null) throw new IOException("REVIEW_NOT_SHARED");
        return entry.preview;
    }

    public synchronized boolean hasGrants() {
        expire();
        return !shared.isEmpty();
    }

    public synchronized void revoke() {
        shared.clear();
        changed();
    }

    private void expire() {
        var now = clock.instant();
        if (shared.values().removeIf(e -> !now.isBefore(e.expiresAt))) changed();
    }

    private void changed() {
        generation = UUID.randomUUID().toString();
    }
}
