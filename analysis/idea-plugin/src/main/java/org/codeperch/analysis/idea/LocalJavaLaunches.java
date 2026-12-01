package org.codeperch.analysis.idea;

import com.intellij.execution.DefaultExecutionTarget;
import com.intellij.execution.ExecutionListener;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.process.BaseOSProcessHandler;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.util.Key;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import org.codeperch.analysis.core.RunLedger;
import org.codeperch.analysis.core.SourceAnchor;
import org.jetbrains.annotations.NotNull;

/** 只读 IDEA 已启动的本机 Java Application 回执，不创建进程、套接字或附加连接。 */
public final class LocalJavaLaunches implements ExecutionListener {
    private static final Key<UUID> RUN = Key.create("codeperch.analysis.localRun");

    static UUID runId(ProcessHandler handler) {
        return handler.getUserData(RUN);
    }

    @Override
    public void processStarted(
            @NotNull String executor,
            @NotNull ExecutionEnvironment env,
            @NotNull ProcessHandler handler) {
        var session = env.getProject().getServiceIfCreated(LocalRunSession.class);
        if (session == null
                || !session.observing()
                || env.getExecutionTarget() != DefaultExecutionTarget.INSTANCE
                || !Set.of(DefaultRunExecutor.EXECUTOR_ID, DefaultDebugExecutor.EXECUTOR_ID)
                        .contains(executor)
                || !(env.getRunProfile() instanceof ApplicationConfiguration config)
                || config.getDefaultTargetName() != null
                || !(handler instanceof BaseOSProcessHandler local)
                || env.getExecutionId() <= 0) return;
        var settings = env.getRunnerAndConfigurationSettings();
        var module = config.getConfigurationModule().getModule();
        var process = local.getProcess();
        if (settings == null || module == null || process == null) return;
        // 运行配置可能使用包装器；不把启动器或子进程猜成本次 JVM。
        String executable =
                process.info().command().map(p -> Path.of(p).getFileName().toString()).orElse("");
        if (!Set.of("java", "java.exe", "javaw.exe").contains(executable)) return;
        synchronized (handler) {
            if (handler.getUserData(RUN) != null) return;
            var id = UUID.randomUUID();
            var launch =
                    new RunLedger.Launch(
                            id,
                            SourceAnchor.digest(settings.getUniqueID()),
                            module.getName(),
                            executor,
                            env.getExecutionId(),
                            process.pid(),
                            System.currentTimeMillis());
            session.start(launch);
            handler.putUserData(RUN, id);
            if (session.observingFixtures()
                    && "demo.OrderTelemetry".equals(config.getMainClassName()))
                FixtureSourceListener.register(local, module, launch, session);
            Integer code = handler.getExitCode();
            if (code != null) session.end(id, System.currentTimeMillis(), code);
        }
    }

    @Override
    public void processTerminated(
            @NotNull String executor,
            @NotNull ExecutionEnvironment env,
            @NotNull ProcessHandler handler,
            int exitCode) {
        synchronized (handler) {
            var id = handler.getUserData(RUN);
            var session = env.getProject().getServiceIfCreated(LocalRunSession.class);
            if (id != null && session != null)
                session.end(id, System.currentTimeMillis(), exitCode);
        }
    }
}
