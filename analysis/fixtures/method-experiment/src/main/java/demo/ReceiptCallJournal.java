package demo;

import java.util.UUID;
import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** 固定源码探针。只允许当前窗口中的调用编号在本线程上配对。 */
final class ReceiptCallJournal {
    static final String EVENT = "codeperch.OrderMethodBoundary";
    static final int LIMIT = 20;
    private static volatile ReceiptCallJournal active;
    private static final ThreadLocal<Ticket> current = new ThreadLocal<>();

    @Name(EVENT)
    @Enabled(false)
    @StackTrace(false)
    static final class Boundary extends Event {
        String window;
        String connection;
        int sequence;
        String phase;
        int invocation;
        int parent;
        long omittedEntries;
        Class<?> target;
        long offsetNanos;
        String method;
        String descriptor;
    }

    record Ticket(ReceiptCallJournal window, int invocation, int parent, Ticket previous) {}

    private final String id;
    private final ReceiptWindowLease lease;

    ReceiptCallJournal(ReceiptWindowLease lease) {
        this.lease = lease;
        this.id = (lease == null ? UUID.randomUUID() : lease.window).toString();
    }

    boolean lostLink() {
        return lease != null && !lease.live();
    }

    private long began;
    private int sequence;
    private int count;
    private long omittedEntries;
    private boolean sealed;
    private boolean expired;

    String id() {
        return id;
    }

    synchronized void open() {
        began = System.nanoTime();
        emit("OPEN", 0, 0);
        active = this;
    }

    boolean due() {
        return System.nanoTime() - began >= ReceiptWatchAgent.WINDOW.toNanos();
    }

    static Ticket enter() {
        var window = active;
        return window == null ? null : window.admit();
    }

    private synchronized Ticket admit() {
        if (active != this || sealed || due() || lostLink()) return null;
        if (count == LIMIT) {
            if (omittedEntries < Long.MAX_VALUE) omittedEntries++;
            return null;
        }
        Ticket previous = current.get();
        int parent = previous != null && previous.window == this ? previous.invocation : 0;
        var ticket = new Ticket(this, ++count, parent, previous);
        emit("ENTER", ticket.invocation, parent);
        current.set(ticket);
        return ticket;
    }

    static void leave(Ticket ticket, boolean returned) {
        if (ticket == null) return;
        if (ticket.previous == null) current.remove();
        else current.set(ticket.previous);
        var window = ticket.window;
        synchronized (window) {
            if (active == window && !window.sealed && !window.due() && !window.lostLink())
                window.emit(returned ? "RETURN" : "THROW", ticket.invocation, ticket.parent);
        }
    }

    synchronized boolean seal() {
        if (!sealed) {
            expired = due();
            sealed = true;
            if (active == this) active = null;
            emit(lostLink() ? "LINK_ENDED" : expired ? "EXPIRE" : "STOP", 0, 0);
        }
        return expired;
    }

    synchronized void disarm() {
        sealed = true;
        if (active == this) active = null;
    }

    private void emit(String phase, int invocation, int parent) {
        var event = new Boundary();
        event.window = id;
        event.connection = lease == null ? null : lease.connection.toString();
        event.sequence = sequence++;
        event.phase = phase;
        event.invocation = invocation;
        event.parent = parent;
        event.omittedEntries =
                phase.equals("STOP") || phase.equals("EXPIRE") || phase.equals("LINK_ENDED")
                        ? omittedEntries
                        : 0;
        event.offsetNanos = phase.equals("OPEN") ? 0 : System.nanoTime() - began;
        event.target = ReceiptWatch.class;
        event.method = "review";
        event.descriptor = "(I)Z";
        event.commit();
    }
}
