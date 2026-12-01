package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

/** 本机提交点。旧版只存修订摘要；队列永远不进入分享文件。 */
record LocalHead(int version, String reviewHash, List<ReviewStore.Request> requests) {
    LocalHead {
        if ((version != 1 && version != 2)
                || reviewHash == null
                || !reviewHash.matches("[a-f0-9]{64}")
                || requests == null
                || requests.size() > 200) throw new IllegalArgumentException("CORRUPT_SNAPSHOT");
        requests = List.copyOf(requests);
        var questions = new HashSet<String>();
        var ids = new HashSet<String>();
        for (var r : requests) {
            if ((version == 1 && r.lease() != null)
                    || !questions.add(r.questionId())
                    || !ids.add(r.requestId()))
                throw new IllegalArgumentException("CORRUPT_SNAPSHOT");
        }
    }

    static LocalHead read(Path directory) throws IOException {
        byte[] bytes;
        try (var file = Files.newInputStream(directory.resolve("current"))) {
            bytes = file.readNBytes(262145);
        }
        if (bytes.length > 262144) throw new IOException("CORRUPT_SNAPSHOT");
        String legacy = new String(bytes, StandardCharsets.US_ASCII);
        if (legacy.matches("[a-f0-9]{64}")) return new LocalHead(1, legacy, List.of());
        try {
            var state = ReviewFile.JSON.readValue(bytes, LocalHead.class);
            if (state == null) throw new IOException("CORRUPT_SNAPSHOT");
            return state;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IOException("CORRUPT_SNAPSHOT", invalid);
        }
    }

    byte[] encode() throws IOException {
        return requests.isEmpty()
                ? reviewHash.getBytes(StandardCharsets.US_ASCII)
                : ReviewFile.JSON.writeValueAsBytes(this);
    }
}
