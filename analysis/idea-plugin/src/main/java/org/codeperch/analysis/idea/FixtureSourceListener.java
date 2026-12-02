package org.codeperch.analysis.idea;

import com.intellij.execution.process.*;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.util.Key;
import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;
import org.codeperch.analysis.core.RecordingSource;
import org.codeperch.analysis.core.RunLedger;
import org.jetbrains.annotations.NotNull;

/** 只读自建订单夹具的七字段输出行。其他控制台文本不缓存、不持久化。 */
final class FixtureSourceListener extends ProcessAdapter {
    private static final Pattern RECEIPT =
            Pattern.compile(
                    "CODEPERCH_FILE_V1 [0-9]{1,19} [0-9]{1,19} [0-9]{1,19} [0-9]{1,19} (JFR|OTLP_JSON) [0-9a-f]{64} [0-9a-f]{64}");
    private final RunLedger.Launch launch;
    private final LocalRunSession session;
    private final long processStart;
    private final Path outputClass, projectRoot;
    private final StringBuilder line = new StringBuilder(256);
    private boolean skipping;
    private final String processPrefix;
    private final boolean jfrOnly;
    private final Set<String> submitted = new HashSet<>(4);

    private FixtureSourceListener(
            RunLedger.Launch launch, LocalRunSession session, long start, Path file, Path root) {
        this.launch = launch;
        this.session = session;
        processStart = start;
        processPrefix = RecordingSource.PREFIX + launch.pid() + " " + start + " ";
        outputClass = file;
        jfrOnly = !"OrderTelemetry.class".equals(file.getFileName().toString());
        projectRoot = root;
    }

    static void register(
            BaseOSProcessHandler handler,
            Module module,
            RunLedger.Launch launch,
            LocalRunSession session,
            String mainClass) {
        String relative;
        if ("demo.OrderTelemetry".equals(mainClass)) relative = "demo/OrderTelemetry.class";
        else if ("demo.ReceiptExperiment".equals(mainClass))
            relative = "demo/ReceiptExperiment.class";
        else if ("demo.ReceiptRoutes".equals(mainClass)) relative = "demo/ReceiptRoutes.class";
        else return;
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
                            output.resolve(relative),
                            Path.of(base)));
    }

    @Override
    public synchronized void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
        if (!ProcessOutputTypes.STDOUT.equals(outputType)
                || submitted.size() >= 4
                || !session.observingFixtures()) return;
        String text = event.getText();
        for (int i = 0; i < text.length() && submitted.size() < 4; i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                if (!skipping && line.length() > RecordingSource.PREFIX.length()) {
                    String candidate = line.toString();
                    long observedAt = System.currentTimeMillis();
                    // 失效进程的输出和精确重送不占用本次运行的四个文件名额。
                    if (candidate.startsWith(processPrefix)
                            && RECEIPT.matcher(candidate).matches()
                            && (!jfrOnly || candidate.contains(" JFR "))
                            && submitted.add(candidate)) {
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
