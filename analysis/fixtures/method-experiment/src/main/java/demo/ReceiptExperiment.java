package demo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.StackTrace;

/** 自建测试程序。只有本机控制台的一次确认能调用固定方法。 */
public final class ReceiptExperiment {
    private static final long CONFIRM_NANOS = Duration.ofSeconds(60).toNanos();

    @Name("codeperch.fixture.ReceiptExperiment")
    @StackTrace(false)
    static final class AttemptEvent extends Event {
        int protocol = 1;
        String target = "demo.ReceiptPolicy.shouldRecord(I)Z";
        long pid;
        long processStart;
        int attempt;
        int inputCase;
        String phase;
        boolean returned;
    }

    private record Target(long pid, long start) {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("This fixture takes no arguments");
        var process = ProcessHandle.current();
        var target =
                new Target(
                        process.pid(), process.info().startInstant().orElseThrow().toEpochMilli());
        Path output = outputDirectory();
        long started = System.currentTimeMillis();
        try (var input =
                        new BufferedReader(
                                new InputStreamReader(System.in, StandardCharsets.UTF_8));
                var recording = new Recording()) {
            recording.enable(AttemptEvent.class).withoutStackTrace();
            recording.start();
            for (int attempt = 1; attempt <= 8; ) {
                System.out.println("Choose fixture rows / 选择夹具行数 0, 1, 2 · finish 保存并退出");
                String choice = command(input);
                if (choice == null || "finish".equals(choice)) break;
                if (!("0".equals(choice) || "1".equals(choice) || "2".equals(choice))) continue;
                int rows = choice.charAt(0) - '0';
                if (!preview(input, target, attempt++, rows)) break;
            }
            recording.stop();
            long ended = System.currentTimeMillis();
            Path file =
                    Files.createFile(
                            output.resolve("manual-" + target.pid + "-" + target.start + ".jfr"));
            recording.dump(file);
            String build =
                    digest(ReceiptExperiment.class.getResourceAsStream("ReceiptExperiment.class"));
            System.out.println("Saved / 已保存 " + file.getFileName());
            System.out.printf(
                    Locale.ROOT,
                    "CODEPERCH_FILE_V1 %d %d %d %d JFR %s %s%n",
                    target.pid,
                    target.start,
                    started,
                    ended,
                    build,
                    digest(Files.newInputStream(file)));
        }
    }

    private static boolean preview(BufferedReader input, Target target, int attempt, int rows)
            throws IOException {
        record(target, attempt, rows, "PREVIEW", false);
        long began = System.nanoTime();
        System.out.printf(
                Locale.ROOT,
                "Preview / 预览 #%d · PID %d · static boolean demo.ReceiptPolicy.shouldRecord(int) · fixture rows %d%n",
                attempt,
                target.pid,
                rows);
        System.out.printf(
                Locale.ROOT,
                "Pure calculation / 仅计算 · run %d share result / 分享结果 · private %d share start only / 仅分享开始 · cancel %d 取消%n",
                attempt,
                attempt,
                attempt);
        String confirmation = command(input);
        if (System.nanoTime() - began >= CONFIRM_NANOS) {
            record(target, attempt, rows, "EXPIRED", false);
        } else if (("run " + attempt).equals(confirmation)
                || ("private " + attempt).equals(confirmation)) {
            record(target, attempt, rows, "STARTED", false);
            boolean result = ReceiptPolicy.shouldRecord(rows);
            System.out.println("Returned / 实际返回 " + result);
            if (confirmation.startsWith("run ")) record(target, attempt, rows, "RETURNED", result);
        } else {
            record(target, attempt, rows, "CANCELLED", false);
        }
        return confirmation != null && !"finish".equals(confirmation);
    }

    private static void record(Target target, int attempt, int rows, String phase, boolean result) {
        var event = new AttemptEvent();
        event.pid = target.pid;
        event.processStart = target.start;
        event.attempt = attempt;
        event.inputCase = rows;
        event.phase = phase;
        event.returned = result;
        event.commit();
    }

    // 控制台只接受短命令。过长输入整体丢弃。
    private static String command(BufferedReader input) throws IOException {
        var text = new StringBuilder(24);
        boolean overflow = false;
        for (int c; (c = input.read()) != -1; ) {
            if (c == '\n') return overflow ? "" : text.toString().strip();
            if (text.length() == 24) overflow = true;
            else text.append((char) c);
        }
        return null;
    }

    private static Path outputDirectory() throws IOException {
        Path dir = Path.of("").toRealPath();
        for (String name : new String[] {"build", "codeperch-fixture"}) {
            dir = dir.resolve(name);
            try {
                Files.createDirectory(dir);
            } catch (java.nio.file.FileAlreadyExistsException existing) {
                // 并行夹具可以共用已存在的本机目录。
            }
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Fixture output is not a local directory");
        }
        return dir;
    }

    private static String digest(InputStream input) throws Exception {
        if (input == null) throw new IOException("Missing fixture class");
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(input, digest)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
