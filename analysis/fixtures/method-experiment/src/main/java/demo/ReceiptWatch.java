package demo;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/** 自建订单控制台。业务输入与计数窗口分别由用户选择。 */
public final class ReceiptWatch {
    private final long pid = ProcessHandle.current().pid();
    private final long processStart =
            ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli();
    private ReceiptWatchAgent.Window active;
    private int windows;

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
            while (true) {
                System.out.println(
                        "Observer commands / 夹具命令 · start 开启 · orders 三笔订单 · status 状态 · stop 停止 · finish 退出");
                String command = ReceiptExperiment.command(input);
                if (active != null && active.expired()) save();
                if (command == null || "finish".equals(command)) break;
                switch (command) {
                    case "start" -> start();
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
                                            : "Counting window open / 计数窗口已开启");
                    }
                    default -> System.out.println("Unknown fixture command / 无此夹具命令");
                }
            }
            if (active != null) save();
        } finally {
            if (active != null) active.close();
        }
    }

    private void start() {
        if (active != null) {
            System.out.println("Already observing / 同一窗口已开启");
            return;
        }
        if (windows == 4) {
            System.out.println("Four windows used / 本次运行的四个窗口均已用完");
            return;
        }
        try {
            active = ReceiptWatchAgent.Window.start();
            windows++;
            System.out.println("Counting window open / 计数窗口已开启 #" + windows);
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
                            .resolve("watch-" + pid + "-" + processStart + "-" + windows + ".jfr");
            if (!window.save(path)) {
                System.out.println("Window could not be isolated / 无法独立核对此窗口");
                return;
            }
            System.out.println(
                    (expired ? "Window expired / 计数已到期" : "Window stopped / 计数已停止")
                            + " · "
                            + path.getFileName());
            System.out.println(
                    ReceiptExperiment.fileReceipt(
                            ReceiptWatch.class,
                            path,
                            pid,
                            processStart,
                            window.began(),
                            window.ended()));
        } catch (java.io.IOException failure) {
            System.out.println("Recording could not be saved / 无法保存录制文件");
        }
    }

    private static void orders() {
        int accepted = 0;
        for (int rows : new int[] {0, 1, 2}) if (ReceiptPolicy.shouldRecord(rows)) accepted++;
        System.out.println("Order batch / 三笔订单 · accepted / 已接受 " + accepted + "/3");
    }
}
