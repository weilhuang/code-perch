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
        private Preview(String analysisId, int revision, String json) {
            this.analysisId = analysisId;
            this.revision = revision;
            this.json = json;
        }
        public String analysisId() { return analysisId; }
        public int revision() { return revision; }
        public String json() { return json; }

        public static Preview prepare(Review local, List<String> questions, List<String> findings) throws IOException {
            var safe = local.share(questions, findings);
            byte[] bytes = ReviewFile.encode(safe);
            if (bytes.length > 32768) throw new IOException("LIMIT_EXCEEDED");
            return new Preview(safe.analysisId(), safe.revision(), new String(bytes, StandardCharsets.UTF_8));
        }
    }
    public record Item(String analysisId, int revision, Instant expiresAt) {}
    public record Page(List<Item> items, String nextCursor) {}
    private record Entry(Preview preview, Instant expiresAt) {}

    private final Clock clock;
    private final TreeMap<String, Entry> shared = new TreeMap<>();
    private String generation = UUID.randomUUID().toString();

    public SharedReviews(Clock clock) { this.clock = clock; }

    public synchronized void allow(Preview preview) throws IOException {
        expire();
        if (shared.size() >= 20 && !shared.containsKey(preview.analysisId())) throw new IOException("LIMIT_EXCEEDED");
        shared.put(preview.analysisId(), new Entry(preview, clock.instant().plusSeconds(120)));
        changed();
    }

    public synchronized Page list(String cursor) throws IOException {
        expire();
        java.util.NavigableMap<String, Entry> candidates = shared;
        if (!cursor.isEmpty()) {
            String prefix = generation + ".";
            if (cursor.length() > 140 || !cursor.startsWith(prefix)) throw new IOException("STALE_CURSOR");
            String last = cursor.substring(prefix.length());
            if (!shared.containsKey(last)) throw new IOException("STALE_CURSOR");
            candidates = shared.tailMap(last, false);
        }
        var page = candidates.values().stream().limit(5)
                .map(e -> new Item(e.preview.analysisId(), e.preview.revision(), e.expiresAt)).toList();
        String next = candidates.size() > page.size() ? generation + "." + page.getLast().analysisId() : null;
        return new Page(page, next);
    }

    public synchronized Preview read(String id) throws IOException {
        expire();
        var entry = shared.get(id);
        if (entry == null) throw new IOException("REVIEW_NOT_SHARED");
        return entry.preview;
    }

    public synchronized boolean hasGrants() { expire(); return !shared.isEmpty(); }

    public synchronized void revoke() { shared.clear(); changed(); }

    private void expire() {
        var now = clock.instant();
        if (shared.values().removeIf(e -> !now.isBefore(e.expiresAt))) changed();
    }

    private void changed() { generation = UUID.randomUUID().toString(); }
}
