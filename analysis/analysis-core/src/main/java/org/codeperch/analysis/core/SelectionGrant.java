package org.codeperch.analysis.core;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/** 每个打开的项目只持有一份短期授权；关闭项目后不恢复。 */
public final class SelectionGrant {
    public record Context(String selectionId, SourceAnchor source, Instant expiresAt) {}

    private final Clock clock;
    private Context active;
    private boolean canCreate;
    private String acceptedKey;
    private boolean saving;

    public SelectionGrant(Clock clock) {
        this.clock = clock;
    }

    public synchronized Context allow(SourceAnchor source) {
        return allow(source, false);
    }

    public synchronized Context allow(SourceAnchor source, boolean allowQuestion) {
        canCreate = allowQuestion;
        acceptedKey = null;
        saving = false;
        active =
                new Context(UUID.randomUUID().toString(), source, clock.instant().plusSeconds(120));
        return active;
    }

    public synchronized Context current() {
        if (active != null && !clock.instant().isBefore(active.expiresAt())) active = null;
        return active;
    }

    /** 同一授权可重放已接收的请求。撤销阻止后续提交，已接收的写入可以完成。 */
    synchronized SourceAnchor reserveQuestion(String selectionId, String key)
            throws java.io.IOException {
        var context = current();
        if (context == null || !context.selectionId().equals(selectionId))
            throw new java.io.IOException("STALE_SELECTION");
        if (!canCreate) throw new java.io.IOException("WRITE_NOT_GRANTED");
        if (saving) throw new java.io.IOException("BUSY");
        if (acceptedKey != null && !acceptedKey.equals(key))
            throw new java.io.IOException("GRANT_CONSUMED");
        saving = acceptedKey == null;
        return context.source();
    }

    synchronized void finishQuestion(String selectionId, String key, boolean saved) {
        if (active != null && active.selectionId().equals(selectionId) && saving) {
            saving = false;
            if (saved) acceptedKey = key;
        }
    }

    public synchronized void revoke() {
        active = null;
    }
}
