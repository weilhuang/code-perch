package org.codeperch.analysis.core;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/** 导入前先核对预算、协议和引用，再交给本机存储。 */
public final class ReviewFile {
    private static final Set<Integer> SCHEMAS = Set.of(1, 2, 3, 4);
    public static final int MAX_SIZE = 1024 * 1024;
    static final ObjectMapper JSON =
            JsonMapper.builder(
                            JsonFactory.builder()
                                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                                    .streamReadConstraints(
                                            StreamReadConstraints.builder()
                                                    .maxNestingDepth(12)
                                                    .maxStringLength(8192)
                                                    .build())
                                    .build())
                    .enable(
                            DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                    .build();

    private ReviewFile() {}

    public static Review read(Path file) throws IOException {
        return read(file, null);
    }

    // 本机修订按写入时的原始字节寻址。导入文件沿用协议校验，不要求文件名为摘要。
    static Review read(Path file, String expectedHash) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            byte[] data = input.readNBytes(MAX_SIZE + 1);
            if (data.length > MAX_SIZE) throw new IOException("LIMIT_EXCEEDED");
            if (expectedHash != null && !SourceAnchor.digestBytes(data).equals(expectedHash))
                throw new IOException("CORRUPT_SNAPSHOT");
            var node = JSON.readTree(data);
            if (node == null
                    || !node.path("schemaVersion").isInt()
                    || !SCHEMAS.contains(node.path("schemaVersion").intValue())
                    || !"codeperch.analysis".equals(node.path("kind").textValue()))
                throw new IOException("UNSUPPORTED_SCHEMA");
            try {
                var review = JSON.treeToValue(node, Review.class);
                validate(review);
                return review;
            } catch (IllegalArgumentException
                    | NullPointerException
                    | java.time.DateTimeException invalid) {
                throw new IOException("INVALID_RECORD");
            }
        }
    }

    public static byte[] encode(Review review) throws IOException {
        validate(review);
        byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(review);
        if (bytes.length > MAX_SIZE) throw new IOException("LIMIT_EXCEEDED");
        return bytes;
    }

    public static void validate(Review r) {
        require(
                "codeperch.analysis".equals(r.kind())
                        && SCHEMAS.contains(r.schemaVersion())
                        && r.revision() >= 1
                        && id(r.analysisId())
                        && !r.questions().isEmpty()
                        && r.questions().size() <= 200
                        && !r.anchors().isEmpty()
                        && r.anchors().size() <= 200
                        && r.evidence().size() <= 400
                        && r.findings().size() <= 200);
        require(r.schemaVersion() >= 2 || r.anchors().size() == 1);
        var sources = new java.util.HashMap<String, Review.Anchor>();
        for (var a : r.anchors()) {
            a.source();
            require(id(a.id()) && id(a.root()) && sources.put(a.id(), a) == null);
            if ("NATIVE_DIFF".equals(a.type())) {
                require(
                        a.library() == null
                                && a.diff() != null
                                && a.path().equals(a.diff().selected().path())
                                && a.sha256().equals(a.diff().selected().sha256())
                                && "DOCUMENT_UTF8".equals(a.contentBasis()));
                for (var side : new DiffOrigin.Version[] {a.diff().left(), a.diff().right()}) {
                    if (side != null && (side.basis() != null || side.vcsRoot() != null))
                        require(r.schemaVersion() >= 4 && side.basis() != null);
                }
            } else if ("LIBRARY".equals(a.type())) {
                require(
                        r.schemaVersion() >= 2
                                && a.diff() == null
                                && a.library() != null
                                && "DOCUMENT_UTF8".equals(a.contentBasis()));
            } else if ("DOCUMENT_SNAPSHOT".equals(a.type())) {
                require(
                        r.schemaVersion() >= 2
                                && a.diff() == null
                                && a.library() == null
                                && "DOCUMENT_UTF8".equals(a.contentBasis()));
            } else require("WORKTREE".equals(a.type()) && a.diff() == null && a.library() == null);
            require(Set.of("DOCUMENT_UTF8", "DISK_BYTES").contains(a.contentBasis()));
        }
        var facts = new java.util.HashMap<String, Review.Evidence>();
        var covered = new HashSet<String>();
        for (var e : r.evidence()) {
            var a = sources.get(e.anchorId());
            require(
                    id(e.id())
                            && a != null
                            && facts.put(e.id(), e) == null
                            && text(e.summary())
                            && text(e.scope()));
            if ("SOURCE".equals(e.kind())) {
                require(
                        covered.add(a.id())
                                && a.type().equals(e.origin())
                                && "COMPLETE".equals(e.completeness())
                                && e.comparison() == null);
            } else
                require(
                        r.schemaVersion() >= 3
                                && "RUNTIME".equals(e.kind())
                                && "OTLP_JSON".equals(e.origin())
                                && "PARTIAL".equals(e.completeness())
                                && "selected traces".equals(e.scope())
                                && e.comparison() != null);
            Instant.parse(e.observedAt());
        }
        require(covered.size() == sources.size());
        require(r.schemaVersion() != 3 || r.evidence().size() > sources.size());
        var questions = new java.util.HashMap<String, Review.Question>();
        for (var q : r.questions()) {
            require(
                    id(q.id())
                            && text(q.text())
                            && sources.containsKey(q.anchorId())
                            && questions.put(q.id(), q) == null);
        }
        for (var q : questions.values()) {
            var path = new HashSet<String>();
            while (q.parentId() != null) {
                require(path.add(q.id()) && !q.id().equals(r.rootQuestionId()));
                q = questions.get(q.parentId());
                require(q != null);
            }
            require(q.id().equals(r.rootQuestionId()));
        }
        var seen = new java.util.HashMap<String, Review.Finding>();
        for (var f : r.findings()) {
            require(
                    id(f.id())
                            && !seen.containsKey(f.id())
                            && questions.containsKey(f.questionId())
                            && text(f.text())
                            && Set.of("SOURCE_VERIFIED", "INFERRED", "OBSERVED")
                                    .contains(f.status())
                            && f.evidenceIds().size() == 1);
            var cited = facts.get(f.evidenceIds().getFirst());
            require(
                    cited != null
                            && cited.anchorId().equals(questions.get(f.questionId()).anchorId()));
            require("OBSERVED".equals(f.status()) == "RUNTIME".equals(cited.kind()));
            require(
                    f.reviewState() == null
                            || (Review.validAssessment(f.reviewState()) && f.supersedes() != null));
            require(
                    f.reviewReason() == null
                            || (f.reviewState() != null && text(f.reviewReason())));
            if (f.supersedes() != null) {
                var prior = seen.get(f.supersedes());
                require(
                        prior != null
                                && prior.questionId().equals(f.questionId())
                                && prior.status().equals(f.status())
                                && prior.evidenceIds().equals(f.evidenceIds()));
            }
            seen.put(f.id(), f);
        }
    }

    private static boolean id(String s) {
        return s != null && s.matches("[A-Za-z0-9_-]{1,96}");
    }

    private static boolean text(String s) {
        return s != null && !s.isBlank() && s.length() <= 4096;
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("INVALID_REFERENCE");
    }
}
