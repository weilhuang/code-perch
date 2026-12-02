package demo;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 自建订单控制台。业务输入与计数窗口分别由用户选择。 */
public final class ReceiptWatch {
    private final long pid = ProcessHandle.current().pid();
    private final long processStart =
            ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli();
    private ReceiptWatchAgent.Window active;
    private int windows;
    private String lastReceipt;
    private static volatile CountDownLatch release;
    private Thread worker;

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("This fixture takes no arguments");
        new ReceiptWatch().console();
    }

    private void console() throws Exception {
        try (var input =
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            System.out.println("Order method observer / 订单方法观察 · PID " + pid);
            System.out.println(
                    "demo.ReceiptPolicy.shouldRecord(int) · 30 s · invocation count / 调用次数");
            System.out.println(
                    "trace opens a 30 s window on demo.ReceiptWatch.review(I)Z (20 calls). "
                            + "call-batch, hold and release run fixed orders. receipt resends the last saved receipt. "
                            + "/ trace 观察固定方法，最多 20 次。call-batch 执行订单，hold 和 release 控制一笔等候订单，receipt 重发回执。");
            while (true) {
                System.out.println(
                        "Observer commands / 夹具命令 · start 开启 · orders 三笔订单 · status 状态 · stop 停止 · finish 退出");
                String command = ReceiptExperiment.command(input);
                if (active != null && active.expired()) save();
                if (command == null || "finish".equals(command)) break;
                switch (command) {
                    case "start" -> start(false);
                    case "trace" -> start(true);
                    case "call-batch" -> callBatch();
                    case "hold" -> hold();
                    case "release" -> releaseHeld();
                    case "receipt" -> {
                        if (lastReceipt != null) System.out.println(lastReceipt);
                        else System.out.println("No saved receipt / 尚无已保存回执");
                    }
                    case "stop" -> {
                        if (active != null) save();
                        else System.out.println("No active window / 当前没有观察窗口");
                    }
                    case "orders" -> orders();
                    case "status" -> {
                        String reason = active == null ? ReceiptWatchAgent.unavailable() : null;
                        if (reason != null) System.out.println(reason);
                        else
                            System.out.println(
                                    active == null
                                            ? "No active window / 当前没有观察窗口"
                                            : active.perCall()
                                                    ? "Per-call window open / 逐次观察窗口已开启"
                                                    : "Counting window open / 计数窗口已开启");
                    }
                    default -> System.out.println("Unknown fixture command / 无此夹具命令");
                }
            }
            if (active != null) save();
        } finally {
            if (active != null) active.close();
            releaseHeld();
        }
    }

    private void start(boolean perCall) {
        if (active != null) {
            System.out.println("Already observing / 同一窗口已开启");
            return;
        }
        if (windows == 4) {
            System.out.println("Four windows used / 本次运行的四个窗口均已用完");
            return;
        }
        try {
            active = ReceiptWatchAgent.Window.start(perCall);
            windows++;
            System.out.println(
                    (perCall
                                    ? "Per-call window open / 逐次观察窗口已开启 #"
                                    : "Counting window open / 计数窗口已开启 #")
                            + windows);
        } catch (ReceiptWatchAgent.Unavailable missing) {
            System.out.println(missing.getMessage());
        } catch (RuntimeException failed) {
            System.out.println("Window could not start / 无法开启方法计数窗口");
        }
    }

    private void save() throws Exception {
        var window = active;
        active = null;
        try (window) {
            boolean expired = window.stop();
            Path path =
                    ReceiptExperiment.outputDirectory()
                            .resolve(
                                    (window.perCall() ? "calls-" : "watch-")
                                            + pid
                                            + "-"
                                            + processStart
                                            + "-"
                                            + windows
                                            + ".jfr");
            if (!window.save(path)) {
                System.out.println("Window could not be isolated / 无法独立核对此窗口");
                return;
            }
            System.out.println(
                    (expired ? "Window expired / 计数已到期" : "Window stopped / 计数已停止")
                            + " · "
                            + path.getFileName());
            lastReceipt =
                    ReceiptExperiment.fileReceipt(
                            ReceiptWatch.class,
                            path,
                            pid,
                            processStart,
                            window.began(),
                            window.ended());
            System.out.println(lastReceipt);
        } catch (java.io.IOException failure) {
            System.out.println("Recording could not be saved / 无法保存录制文件");
        }
    }

    /** 只有这个固定方法有源码探针。业务异常继续向原调用方传播。 */
    static boolean review(int step) {
        var ticket = ReceiptCallJournal.enter();
        boolean returned = false;
        try {
            if (step < 0) throw new IllegalArgumentException();
            if (step == 3) {
                System.out.println("Held order entered / 等候订单已进入");
                try {
                    if (!release.await(120, TimeUnit.SECONDS)) throw new IllegalStateException();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException();
                }
            }
            boolean result =
                    step == 2 ? review(1) : ReceiptPolicy.shouldRecord(step == 3 ? 1 : step);
            returned = true;
            return result;
        } finally {
            ReceiptCallJournal.leave(ticket, returned);
        }
    }

    private static void callBatch() {
        boolean accepted = review(2);
        boolean declined = !review(0);
        try {
            review(-1);
        } catch (IllegalArgumentException expected) {
            if (accepted && declined) {
                System.out.println(
                        "Order outcomes: accepted, declined, expected failure / 订单已接受、拒绝、预期异常");
                return;
            }
        }
        throw new IllegalStateException("Unexpected fixture outcome");
    }

    private void hold() {
        if (worker != null) {
            System.out.println("Order already held / 已有等候订单");
            return;
        }
        release = new CountDownLatch(1);
        worker =
                Thread.ofPlatform()
                        .name("fixture-order")
                        .start(
                                () -> {
                                    if (review(3))
                                        System.out.println("Held order finished / 等候订单已完成");
                                });
    }

    private void releaseHeld() throws InterruptedException {
        if (worker == null) return;
        release.countDown();
        worker.join();
        worker = null;
    }

    private static void orders() {
        int accepted = 0;
        for (int rows : new int[] {0, 1, 2}) if (ReceiptPolicy.shouldRecord(rows)) accepted++;
        System.out.println("Order batch / 三笔订单 · accepted / 已接受 " + accepted + "/3");
    }
}
