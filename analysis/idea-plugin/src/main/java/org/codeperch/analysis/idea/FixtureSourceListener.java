package org.codeperch.analysis.idea;

import com.intellij.execution.process.*;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.util.Key;
import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import org.codeperch.analysis.core.RecordingSource;
import org.codeperch.analysis.core.RunLedger;
import org.jetbrains.annotations.NotNull;

/** 只读自建订单夹具的七字段输出行。其他控制台文本不缓存、不持久化。 */
final class FixtureSourceListener extends ProcessAdapter {
    private final RunLedger.Launch launch;
    private final LocalRunSession session;
    private final long processStart;
    private final Path outputClass, projectRoot;
    private final StringBuilder line = new StringBuilder(256);
    private boolean skipping;
    private int accepted;

    private FixtureSourceListener(
            RunLedger.Launch launch, LocalRunSession session, long start, Path file, Path root) {
        this.launch = launch;
        this.session = session;
        processStart = start;
        outputClass = file;
        projectRoot = root;
    }

    static void register(
            BaseOSProcessHandler handler,
            Module module,
            RunLedger.Launch launch,
            LocalRunSession session) {
        var instant = handler.getProcess().info().startInstant();
        String base = module.getProject().getBasePath();
        if (base == null || instant.isEmpty()) return;
        var output =
                ReadAction.compute(
                        () -> {
                            var extension = CompilerModuleExtension.getInstance(module);
                            var dir = extension == null ? null : extension.getCompilerOutputPath();
                            return dir == null || !dir.isInLocalFileSystem()
                                    ? null
                                    : dir.toNioPath();
                        });
        if (output != null)
            handler.addProcessListener(
                    new FixtureSourceListener(
                            launch,
                            session,
                            instant.get().toEpochMilli(),
                            output.resolve("demo/OrderTelemetry.class"),
                            Path.of(base)));
    }

    @Override
    public synchronized void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
        if (!ProcessOutputTypes.STDOUT.equals(outputType)
                || accepted >= 4
                || !session.observingFixtures()) return;
        String text = event.getText();
        for (int i = 0; i < text.length() && accepted < 4; i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                if (!skipping && line.length() > RecordingSource.PREFIX.length()) {
                    String candidate = line.toString();
                    long observedAt = System.currentTimeMillis();
                    if (candidate.matches(
                            "CODEPERCH_FILE_V1 [0-9]{1,19} [0-9]{1,19} [0-9]{1,19} [0-9]{1,19} (JFR|OTLP_JSON) [0-9a-f]{64} [0-9a-f]{64}")) {
                        accepted++;
                        session.fixtureSource(
                                launch,
                                processStart,
                                observedAt,
                                outputClass,
                                projectRoot,
                                candidate);
                    }
                }
                skipping = false;
                line.setLength(0);
            } else if (!skipping && c != '\r') {
                int n = line.length();
                if (n >= 320
                        || (n < RecordingSource.PREFIX.length()
                                && c != RecordingSource.PREFIX.charAt(n))) {
                    skipping = true;
                    line.setLength(0);
                } else line.append(c);
            }
        }
    }

    static String classDigest(Path file, Path projectRoot) throws IOException {
        Path actual = file.toRealPath();
        if (!actual.startsWith(projectRoot.toRealPath()) || !Files.isRegularFile(actual))
            throw new IOException("UNVERIFIED_FIXTURE_BUILD");
        try (var in = Files.newInputStream(actual)) {
            byte[] bytes = in.readNBytes(512 * 1024 + 1);
            if (bytes.length > 512 * 1024) throw new IOException("UNVERIFIED_FIXTURE_BUILD");
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            } catch (NoSuchAlgorithmException impossible) {
                throw new AssertionError(impossible);
            }
        }
    }
}
