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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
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
        int protocol;
        String target;
        String route;
        long pid;
        long processStart;
        int attempt;
        int inputCase;
        String phase;
        boolean returned;
    }

    private record Target(long pid, long start) {}

    enum Route {
        POLICY(
                "demo.ReceiptPolicy.shouldRecord(I)Z",
                "static boolean demo.ReceiptPolicy.shouldRecord(int)",
                "Pure calculation / 仅计算"),
        STATIC_INT(
                "demo.ReceiptVariants.shouldRecord(I)Z",
                "static boolean demo.ReceiptVariants.shouldRecord(int)",
                "Static calculation / 静态计算"),
        BEAN_BOXED(
                "demo.ReceiptVariants.shouldRecord(Ljava/lang/Integer;)Z",
                "Spring bean · boolean demo.ReceiptVariants.shouldRecord(Integer)",
                "receiptRule bean with Spring counting advice / 带计数拦截器的 Bean"),
        INSTANCE_LONG(
                "demo.ReceiptVariants.shouldRecord(J)Z",
                "existing instance · boolean demo.ReceiptVariants.shouldRecord(long)",
                "One existing fixture instance / 本次夹具的已有实例"),
        ORDER_ENTRY(
                "demo.ReceiptVariants.shouldRecord(Ljava/lang/Integer;)Z",
                "order entry · boolean demo.ReceiptVariants.shouldRecord(Integer)",
                "Order entry normalizes rows, then calls receiptRule / 订单入口归并行数后调用 Bean"),
        INSTANCE_BOXED(
                "demo.ReceiptVariants.shouldRecord(Ljava/lang/Integer;)Z",
                "existing instance · boolean demo.ReceiptVariants.shouldRecord(Integer)",
                "Direct calculation on the same fixture instance / 直接使用同一个夹具实例计算");
        final String target, signature, context;

        Route(String target, String signature, String context) {
            this.target = target;
            this.signature = signature;
            this.context = context;
        }
    }

    record Choice(Route route, int rows, BooleanSupplier calculation) {}

    public static void main(String[] args) throws Exception {
        console(
                args,
                ReceiptExperiment.class,
                "Choose fixture rows / 选择夹具行数 0, 1, 2",
                ReceiptExperiment::policy);
    }

    private static Choice policy(String command) {
        if (!("0".equals(command) || "1".equals(command) || "2".equals(command))) return null;
        int rows = command.charAt(0) - '0';
        return new Choice(Route.POLICY, rows, () -> ReceiptPolicy.shouldRecord(rows));
    }

    // 两个自建入口共用一次性确认。命令只映射到各入口编译时确定的计算。
    static void console(
            String[] args, Class<?> entry, String prompt, Function<String, Choice> choose)
            throws Exception {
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
            var invocation = new Invocation();
            boolean stayForReceipt = false;
            for (int attempt = 1; attempt <= 8; ) {
                System.out.println(
                        prompt + " · status 状态 · save (wait / 保存并等候) · finish (exit / 保存并退出)");
                String choice = command(input);
                if (choice == null || "finish".equals(choice)) break;
                if ("save".equals(choice)) {
                    stayForReceipt = true;
                    break;
                }
                if ("status".equals(choice)) {
                    System.out.println(
                            invocation.running()
                                    ? "Previous invocation is still running / 上次调用仍在执行"
                                    : "Ready for another preview / 可以预览下一次调用");
                    continue;
                }
                Choice request = choose.apply(choice);
                if (request == null) continue;
                if (!preview(input, target, attempt++, request, invocation)) break;
            }
            recording.stop();
            long ended = System.currentTimeMillis();
            Path file =
                    Files.createFile(
                            output.resolve("manual-" + target.pid + "-" + target.start + ".jfr"));
            recording.dump(file);
            System.out.println("Saved / 已保存 " + file.getFileName());
            String receipt = fileReceipt(entry, file, target.pid, target.start, started, ended);
            System.out.println(receipt);
            if (stayForReceipt) {
                for (; ; ) {
                    System.out.println(
                            "Recording saved / 录制已保存 · receipt (resend / 重发回执) · finish (exit / 退出)");
                    String request = command(input);
                    if (request == null || "finish".equals(request)) break;
                    if ("receipt".equals(request)) {
                        System.out.println("Sending saved receipt / 重发已保存的回执");
                        System.out.println(receipt);
                    }
                }
            }
        }
    }

    private static boolean preview(
            BufferedReader input, Target target, int attempt, Choice choice, Invocation invocation)
            throws IOException, InterruptedException {
        record(target, attempt, choice, "PREVIEW", false);
        long began = System.nanoTime();
        System.out.printf(
                Locale.ROOT,
                "Preview / 预览 #%d · PID %d · %s · fixture rows %d%n",
                attempt,
                target.pid,
                choice.route.signature,
                choice.rows);
        System.out.println(choice.route.context + " · wait 2 s / 等待 2 秒");
        System.out.printf(
                Locale.ROOT,
                "run %d share result / 分享结果 · private %d share start only / 仅分享开始 · cancel %d 取消%n",
                attempt,
                attempt,
                attempt);
        String confirmation = command(input);
        if (System.nanoTime() - began >= CONFIRM_NANOS) {
            record(target, attempt, choice, "EXPIRED", false);
        } else if (("run " + attempt).equals(confirmation)
                || ("private " + attempt).equals(confirmation)) {
            invocation.run(target, attempt, choice, confirmation.startsWith("run "));
        } else {
            record(target, attempt, choice, "CANCELLED", false);
        }
        return confirmation != null && !"finish".equals(confirmation);
    }

    /** 观察超时只结束本次等待。仍在执行的调用不能再次提交。 */
    private static final class Invocation {
        private FutureTask<Boolean> active;

        boolean running() {
            return active != null && !active.isDone();
        }

        void run(Target target, int attempt, Choice choice, boolean share)
                throws InterruptedException {
            if (running()) {
                record(target, attempt, choice, "BUSY", false);
                System.out.println("Previous invocation is still running / 上次调用仍在执行");
                return;
            }
            active =
                    new FutureTask<>(
                            () -> {
                                record(target, attempt, choice, "STARTED", false);
                                return choice.calculation.getAsBoolean();
                            });
            Thread.ofPlatform().daemon().name("order-fixture-experiment").start(active);
            try {
                boolean result = active.get(2, TimeUnit.SECONDS);
                System.out.println("Returned / 实际返回 " + result);
                if (share) record(target, attempt, choice, "RETURNED", result);
            } catch (TimeoutException timeout) {
                if (share) record(target, attempt, choice, "DEADLINE", false);
                System.out.println("Observation timed out / 等待结果超时");
            } catch (ExecutionException failed) {
                var cause = failed.getCause();
                if (cause instanceof Error fatal) throw fatal;
                String kind =
                        cause instanceof IllegalStateException
                                ? "THREW_STATE"
                                : cause instanceof IllegalArgumentException
                                        ? "THREW_ARGUMENT"
                                        : "THREW_OTHER";
                System.out.println("Exception / 异常 " + kind);
                if (share) record(target, attempt, choice, kind, false);
            }
        }
    }

    private static void record(
            Target target, int attempt, Choice choice, String phase, boolean result) {
        var event = new AttemptEvent();
        event.pid = target.pid;
        event.processStart = target.start;
        event.attempt = attempt;
        event.protocol = choice.route == Route.POLICY ? 2 : 3;
        event.route = choice.route.name();
        event.target = choice.route.target;
        event.inputCase = choice.rows;
        event.phase = phase;
        event.returned = result;
        event.commit();
    }

    // 控制台只接受短命令。过长输入整体丢弃。
    static String command(BufferedReader input) throws IOException {
        return command(input, 24);
    }

    static String command(BufferedReader input, int limit) throws IOException {
        var text = new StringBuilder(limit);
        boolean overflow = false;
        for (int c; (c = input.read()) != -1; ) {
            if (c == '\n') return overflow ? "" : text.toString().strip();
            if (text.length() == limit) overflow = true;
            else text.append((char) c);
        }
        return null;
    }

    static String fileReceipt(
            Class<?> entry, Path file, long pid, long processStart, long started, long ended)
            throws Exception {
        return String.format(
                Locale.ROOT,
                "CODEPERCH_FILE_V1 %d %d %d %d JFR %s %s",
                pid,
                processStart,
                started,
                ended,
                digest(entry.getResourceAsStream(entry.getSimpleName() + ".class")),
                digest(Files.newInputStream(file)));
    }

    static Path outputDirectory() throws IOException {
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

    static String digest(InputStream input) throws Exception {
        if (input == null) throw new IOException("Missing fixture class");
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(input, digest)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
