package org.codeperch.analysis.idea;

import com.intellij.execution.DefaultExecutionTarget;
import com.intellij.execution.ExecutionListener;
import com.intellij.execution.JavaRunConfigurationBase;
import com.intellij.execution.JavaTestConfigurationBase;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.process.BaseOSProcessHandler;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.target.TargetEnvironmentAwareRunProfile;
import com.intellij.openapi.util.Key;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import org.codeperch.analysis.core.RunLedger;
import org.codeperch.analysis.core.SourceAnchor;
import org.jetbrains.annotations.NotNull;

/** 记录 IDEA 已启动的本机应用或原生 JUnit 运行器进程。 */
public final class LocalJavaLaunches implements ExecutionListener {
    private static final Key<RunLedger.Launch> RUN = Key.create("codeperch.analysis.localRun");

    static UUID runId(ProcessHandler handler) {
        var launch = handler.getUserData(RUN);
        return launch == null ? null : launch.runId();
    }

    static RunLedger.Launch launch(ProcessHandler handler) {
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
                || !(env.getRunProfile() instanceof JavaRunConfigurationBase config)
                || !(config instanceof TargetEnvironmentAwareRunProfile target)
                || target.getDefaultTargetName() != null
                || !(handler instanceof BaseOSProcessHandler local)
                || env.getExecutionId() <= 0) return;
        boolean junit =
                config instanceof JavaTestConfigurationBase
                        && "JUnit".equals(config.getType().getId())
                        && DefaultRunExecutor.EXECUTOR_ID.equals(executor);
        if (!(config instanceof ApplicationConfiguration) && !junit) return;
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
            var entry = RunLedger.Entry.APPLICATION;
            Long start = null;
            if (junit) entry = RunLedger.Entry.NATIVE_JUNIT;
            else if (config instanceof ApplicationConfiguration app
                    && "demo.ReceiptWatch".equals(app.getMainClassName())) {
                entry = RunLedger.Entry.RECEIPT_WATCH;
                if (DefaultRunExecutor.EXECUTOR_ID.equals(executor))
                    start =
                            process.info()
                                    .startInstant()
                                    .map(java.time.Instant::toEpochMilli)
                                    .orElse(null);
            } else if (config instanceof ApplicationConfiguration app
                    && DefaultRunExecutor.EXECUTOR_ID.equals(executor)
                    && "demo.ReconnectOrders".equals(app.getMainClassName())) {
                start =
                        process.info()
                                .startInstant()
                                .map(java.time.Instant::toEpochMilli)
                                .orElse(null);
                if (start != null) entry = RunLedger.Entry.RECONNECT_ORDERS;
            }
            var launch =
                    new RunLedger.Launch(
                            id,
                            SourceAnchor.digest(settings.getUniqueID()),
                            module.getName(),
                            executor,
                            env.getExecutionId(),
                            process.pid(),
                            System.currentTimeMillis(),
                            entry,
                            start);
            session.start(launch);
            if (start != null) session.trackProcess(launch, process);
            handler.putUserData(RUN, launch);
            if (config instanceof ApplicationConfiguration app)
                FixtureSourceListener.register(
                        local, module, launch, session, app.getMainClassName());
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
            var id = runId(handler);
            var session = env.getProject().getServiceIfCreated(LocalRunSession.class);
            if (id != null && session != null)
                session.end(id, System.currentTimeMillis(), exitCode);
        }
    }
}
