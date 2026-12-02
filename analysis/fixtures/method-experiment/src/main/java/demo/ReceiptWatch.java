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
    private volatile ReceiptWatchAgent.Window active;
    private ReceiptWindowLease bound;
    private Path leaseDirectory;
    private final java.util.Set<java.util.UUID> used = new java.util.HashSet<>();
    private int windows;
    private volatile String lastReceipt;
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
            System.out.println(
                    "trace-reload observes a manual reload of ReceiptWatch / trace-reload 核对固定类的一次手动重载。\n"
                            + "prepare-link prepares this fixture for a connected window / prepare-link 准备连接专用观察");
            while (true) {
                System.out.println(
                        "Observer commands / 夹具命令 · start 开启 · orders 三笔订单 · status 状态 · stop 停止 · finish 退出");
                String command = ReceiptExperiment.command(input, 48);
                saveEnded();
                if (command == null || "finish".equals(command)) break;
                if (command.startsWith("linked ")) {
                    startLinked(command.substring(7));
                    continue;
                }
                switch (command) {
                    case "prepare-link" -> prepareLink();
                    case "start" -> start(false, false);
                    case "trace" -> start(true, false);
                    case "trace-reload" -> start(true, true);
                    case "call-batch" -> callBatch();
                    case "hold" -> hold();
                    case "release" -> releaseHeld();
                    case "receipt" -> {
                        if (lastReceipt != null) System.out.println(lastReceipt);
                        else System.out.println("No saved receipt / 尚无已保存回执");
                    }
                    case "stop" -> {
                        if (!save()) System.out.println("No active window / 当前没有观察窗口");
                    }
                    case "orders" -> orders();
                    case "status" -> {
                        var current = active;
                        String reason = current == null ? ReceiptWatchAgent.unavailable() : null;
                        if (reason != null) System.out.println(reason);
                        else
                            System.out.println(
                                    current == null
                                            ? "No active window / 当前没有观察窗口"
                                            : current.perCall()
                                                    ? "Per-call window open / 逐次观察窗口已开启"
                                                    : "Counting window open / 计数窗口已开启");
                    }
                    default -> System.out.println("Unknown fixture command / 无此夹具命令");
                }
            }
            save();
        } finally {
            synchronized (this) {
                if (active != null) active.close();
                if (bound != null) bound.close();
            }
            releaseHeld();
        }
    }

    private void prepareLink() {
        try {
            if (ReceiptWatchAgent.unavailable(true) != null && leaseDirectory == null)
                throw new java.io.IOException();
            if (leaseDirectory == null)
                leaseDirectory = ReceiptWindowLease.prepare(pid, processStart);
            System.out.println("Connected window directory ready / 已准备连接观察目录");
        } catch (Exception unavailable) {
            System.out.println("Connection authorization unavailable / 无法准备连接许可");
        }
    }

    private synchronized void startLinked(String token) {
        if (active != null || windows == 4) {
            System.out.println("Window busy or limit reached / 窗口忙或数量已达上限");
            return;
        }
        try {
            var id = java.util.UUID.fromString(token);
            if (used.contains(id)) throw new java.io.IOException();
            var permit = ReceiptWindowLease.open(leaseDirectory, token, pid, processStart);
            try {
                var window = ReceiptWatchAgent.Window.start(true, permit);
                active = window;
                bound = permit;
                used.add(id);
                windows++;
                Thread.ofPlatform()
                        .daemon()
                        .name("fixture-window-end")
                        .start(() -> awaitEnd(window));
                System.out.println("Connected window open / 连接观察窗口已开启");
            } catch (RuntimeException failed) {
                permit.close();
                throw failed;
            }
        } catch (java.io.IOException
                | IllegalArgumentException
                | IllegalStateException unavailable) {
            String reason = String.valueOf(unavailable.getMessage());
            String detail =
                    switch (reason) {
                        case "Permit absent" -> "missing file / 缺少许可文件";
                        case "Ended permit" -> "lock released / 许可锁已释放";
                        case "Unbound permit", "Unbound connection" -> "identity mismatch / 运行身份不符";
                        default ->
                                unavailable instanceof ReceiptWatchAgent.Unavailable
                                        ? reason
                                        : "unverified or used / 未核实或已使用";
                    };
            System.out.println("Connection grant unavailable or used / 连接许可不可用 · " + detail);
        }
    }

    private void awaitEnd(ReceiptWatchAgent.Window window) {
        try {
            while (active == window) {
                synchronized (this) {
                    if (active != window) return;
                    if (window.expired()) {
                        save();
                        return;
                    }
                }
                Thread.sleep(40);
            }
        } catch (Exception stopped) {
            System.out.println("Connected window save unavailable / 无法保存连接观察窗口");
        }
    }

    private synchronized void saveEnded() throws Exception {
        if (active != null && active.expired()) save();
    }

    private synchronized void start(boolean perCall, boolean observeReload) {
        if (active != null) {
            System.out.println("Already observing / 同一窗口已开启");
            return;
        }
        if (windows == 4) {
            System.out.println("Four windows used / 本次运行的四个窗口均已用完");
            return;
        }
        try {
            active =
                    observeReload
                            ? ReceiptWatchAgent.Window.startReload()
                            : ReceiptWatchAgent.Window.start(perCall);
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

    private synchronized boolean save() throws Exception {
        var window = active;
        if (window == null) return false;
        var permit = bound;
        bound = null;
        active = null;
        try (permit;
                window) {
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
                return true;
            }
            System.out.println(
                    (permit != null && !permit.live()
                                    ? "Connection grant ended / 连接许可已结束"
                                    : expired ? "Window expired / 计数已到期" : "Window stopped / 计数已停止")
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
        return true;
    }

    /** 只有这个固定方法有源码探针。业务异常继续向原调用方传播。 */
    static boolean review(int step) {
        // 标记写在执行中的方法体里，旧栈帧在热替换后仍携带原标记。
        var ticket = ReceiptCallJournal.enter(0);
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
