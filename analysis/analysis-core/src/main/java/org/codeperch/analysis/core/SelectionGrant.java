package org.codeperch.analysis.core;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/** 每个打开的项目只持有一份短期授权；关闭项目后不恢复。 */
public final class SelectionGrant {
    public record Context(String selectionId, SourceAnchor source, Instant expiresAt) {}
    private final Clock clock;
    private Context active;

    public SelectionGrant(Clock clock) { this.clock = clock; }

    public synchronized Context allow(SourceAnchor source) {
        active = new Context(UUID.randomUUID().toString(), source, clock.instant().plusSeconds(120));
        return active;
    }

    public synchronized Context current() {
        if (active != null && !clock.instant().isBefore(active.expiresAt())) active = null;
        return active;
    }

    public synchronized void revoke() { active = null; }
}
