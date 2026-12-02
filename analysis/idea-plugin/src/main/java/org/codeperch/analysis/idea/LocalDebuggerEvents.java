package org.codeperch.analysis.idea;

import com.intellij.debugger.impl.DebuggerManagerListener;
import com.intellij.debugger.impl.DebuggerSession;

/** 只订阅原生调试器生命周期，连接和断开均由 IDEA 用户操作。 */
public final class LocalDebuggerEvents implements DebuggerManagerListener {
    @Override
    public void sessionCreated(DebuggerSession debugger) {
        var session = debugger.getProject().getServiceIfCreated(LocalRunSession.class);
        if (session != null) session.debuggerCreated(debugger);
    }

    @Override
    public void sessionAttached(DebuggerSession debugger) {
        var session = debugger.getProject().getServiceIfCreated(LocalRunSession.class);
        if (session != null) session.debuggerAttached(debugger);
    }

    @Override
    public void sessionDetached(DebuggerSession debugger) {
        var session = debugger.getProject().getServiceIfCreated(LocalRunSession.class);
        if (session != null)
            session.closeDebugger(
                    debugger, org.codeperch.analysis.core.RunLedger.ConnectionEnd.DETACHED);
    }

    @Override
    public void sessionRemoved(DebuggerSession debugger) {
        var session = debugger.getProject().getServiceIfCreated(LocalRunSession.class);
        if (session != null)
            session.closeDebugger(
                    debugger,
                    org.codeperch.analysis.core.RunLedger.ConnectionEnd.OBSERVATION_ENDED);
    }
}
