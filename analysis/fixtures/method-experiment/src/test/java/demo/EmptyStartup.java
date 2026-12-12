package demo;

import java.lang.instrument.Instrumentation;

/** 仅用于自建订单 JVM 的对照组，保留代理启动流程，不注册任何观察。 */
public final class EmptyStartup {
    private EmptyStartup() {}

    public static void premain(String ignored, Instrumentation unused) {}
}
