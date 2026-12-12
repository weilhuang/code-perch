package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import java.awt.*;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import javax.swing.*;
import org.codeperch.analysis.core.*;

final class RecordingPanel extends JPanel {
    private final AnalysisSession session;
    private final JComboBox<String> files = new JComboBox<>(), traces = new JComboBox<>();
    private final JTextArea body = new JTextArea();
    private final JButton compare = new JButton(msg("recordings.compare"));
    private final JButton openCall = new JButton(msg("recordings.call.open"));
    private List<CallChoice> callChoices = List.of();
    private long callGeneration;
    private final JButton follow = new JButton(msg("recordings.openLink"));
    private final JButton openSubmission = new JButton(msg("recordings.openSubmission"));
    private final JButton openCondition = new JButton(msg("recordings.branch.open"));
    private List<BranchChoice> branchChoices = List.of();
    private final JPanel controls = new JPanel(new GridLayout(0, 1, 2, 2));
    private List<LinkChoice> choices = List.of();
    private RuntimeRecording.SpanLink focused;
    private RuntimeRecording current;
    private long generation;
    private RunLedger.DebugLink windowLink;
    private List<RecordingSource> origins = List.of();
    private Map<RuntimeRecording.SpanLink, RuntimeRecording.Span> linkedSpans = Map.of();

    private record Loaded(
            RuntimeRecording recording,
            List<RecordingSource> origins,
            RunLedger.DebugLink windowLink,
            Map<RuntimeRecording.SpanLink, RuntimeRecording.Span> linkedSpans) {}

    private record LinkChoice(RuntimeRecording.SpanLink link, String operation) {
        public String toString() {
            return operation + " · " + link.traceId() + " / " + link.spanId();
        }
    }

    private record CallChoice(RuntimeRecording.Span span) {
        @Override
        public String toString() {
            String rows =
                    span.rows() == null
                            ? ""
                            : " · " + msg("recordings.call.rows", Long.toString(span.rows()));
            return span.operation()
                    + rows
                    + " · OrderTelemetry.java:"
                    + span.fixtureSite().line()
                    + " · "
                    + span.spanId();
        }
    }

    private record BranchChoice(FixtureBranches.Hit hit) {
        public String toString() {
            return hit.method()
                    + hit.descriptor()
                    + " · BCI "
                    + hit.bci()
                    + " · "
                    + hit.condition();
        }
    }

    RecordingPanel(Project project) {
        super(new BorderLayout(4, 4));
        session = project.getService(AnalysisSession.class);
        setBorder(JBUI.Borders.empty(8));
        var header = new JPanel(new GridLayout(0, 1, 2, 2));
        files.getAccessibleContext().setAccessibleName(msg("recordings.tab"));
        traces.getAccessibleContext().setAccessibleName(msg("recordings.traceId"));
        files.addActionListener(e -> load());
        traces.addActionListener(e -> showSelected());
        header.add(files);
        header.add(traces);
        add(header, BorderLayout.NORTH);
        body.setEditable(false);
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        add(new JBScrollPane(body), BorderLayout.CENTER);
        var select = new JButton(msg("recordings.import"));
        select.addActionListener(
                e -> {
                    var chooser = new JFileChooser();
                    chooser.setFileFilter(
                            new javax.swing.filechooser.FileNameExtensionFilter(
                                    "OTLP JSON / JFR", "json", "jfr"));
                    if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
                    Path input = chooser.getSelectedFile().toPath();
                    session.work(
                            () -> store().importFile(input), saved -> reload(saved.importId()));
                });
        compare.addActionListener(e -> compare());
        openCall.addActionListener(e -> chooseCall(project));
        follow.addActionListener(e -> openLink());
        openSubmission.addActionListener(e -> openSubmission(project));
        openCondition.addActionListener(e -> openCondition(project));
        controls.add(select);
        controls.add(compare);
        add(controls, BorderLayout.SOUTH);
        reload(null);
    }

    private RecordingImports store() throws java.io.IOException {
        return new RecordingImports(Path.of(PathManager.getConfigPath()), session.root());
    }

    private Loaded loadRecording(String id) throws java.io.IOException {
        var recording = store().load(id);
        var targets = new HashSet<RuntimeRecording.SpanLink>();
        for (var span : recording.spans()) targets.addAll(span.links());
        var found = new HashMap<RuntimeRecording.SpanLink, RuntimeRecording.Span>();
        if (!targets.isEmpty()) {
            for (var span : recording.spans()) {
                var identity = new RuntimeRecording.SpanLink(span.traceId(), span.spanId());
                if (targets.contains(identity)) found.put(identity, span);
            }
        }
        var ledger = new RunLedger(Path.of(PathManager.getConfigPath()), session.root());
        var sources = ledger.sources(id);
        RunLedger.DebugLink link = null;
        if (sources.size() == 1) {
            for (var event : recording.eventTypes()) {
                var calls = event.methodCalls();
                if (calls != null && calls.connection() != null)
                    link =
                            ledger.windowConnection(
                                    sources.getFirst().runId(), calls.window(), calls.connection());
            }
        }
        return new Loaded(recording, sources, link, Map.copyOf(found));
    }

    private static String identity(List<RecordingSource> origins) {
        if (origins.isEmpty()) return msg("recordings.unbound");
        if (origins.size() != 1)
            return msg("recordings.ambiguous", Integer.toString(origins.size()));
        var origin = origins.getFirst();
        return msg(
                "recordings.bound",
                origin.runId().toString(),
                Long.toString(origin.pid()),
                origin.mainClassSha256(),
                java.time.Instant.ofEpochMilli(origin.windowStart()).toString(),
                java.time.Instant.ofEpochMilli(origin.windowEnd()).toString());
    }

    private void reload(String pick) {
        long token = ++generation;
        session.work(
                () -> store().ids(),
                ids -> {
                    if (token != generation) return;
                    files.setModel(new DefaultComboBoxModel<>(ids.toArray(String[]::new)));
                    if (pick != null) files.setSelectedItem(pick);
                    load();
                });
    }

    private static String[] traces(RuntimeRecording r) {
        return r.spans().stream()
                .map(RuntimeRecording.Span::traceId)
                .distinct()
                .sorted()
                .toArray(String[]::new);
    }

    private void load() {
        long token = ++generation;
        current = null;
        windowLink = null;
        origins = List.of();
        focused = null;
        linkedSpans = Map.of();
        traces.setModel(new DefaultComboBoxModel<>());
        showSelected();
        String id = (String) files.getSelectedItem();
        if (id == null) return;
        session.work(
                () -> loadRecording(id),
                loaded -> {
                    if (token != generation) return;
                    var recording = loaded.recording();
                    current = recording;
                    windowLink = loaded.windowLink();
                    origins = loaded.origins();
                    linkedSpans = loaded.linkedSpans();
                    traces.setModel(new DefaultComboBoxModel<>(traces(recording)));
                    showSelected();
                },
                error -> {
                    if (token != generation) return;
                    body.setText(
                            msg(
                                    switch (error) {
                                        case "INVALID_RECORDING", "CORRUPT_RECORDING" ->
                                                "recordings.readError";
                                        default -> "error";
                                    },
                                    error));
                    body.setCaretPosition(0);
                });
    }

    private void showSelected() {
        callGeneration++;
        callChoices = List.of();
        branchChoices = List.of();
        var r = current;
        String trace = (String) traces.getSelectedItem();
        if (focused != null && !focused.traceId().equals(trace)) focused = null;
        var available = new LinkedHashSet<LinkChoice>();
        int start = -1, end = -1;
        traces.setVisible(r != null && !r.spans().isEmpty());
        compare.setEnabled(trace != null);
        if (r == null) {
            linkChoices(List.of());
            body.setText(msg("recordings.empty"));
            return;
        }
        var text =
                new StringBuilder(identity(origins))
                        .append("\nSHA-256 ")
                        .append(r.fileSha256())
                        .append("\n\n");
        if (r.source().equals("JFR")) {
            text.append(msg("recordings.jfr", Integer.toString(r.eventTypes().size())))
                    .append("\n");
            appendReceiptMethods(text, r.eventTypes());
            for (var event : r.eventTypes()) {
                if (event.methodCalls() != null) appendMethodCalls(text, event.methodCalls());
                if (event.transactions() != null) appendTransactions(text, event.transactions());
                if (event.replicaReads() != null) appendReplicaReads(text, event.replicaReads());
                if (event.experiments() != null)
                    appendExperiments(text, event.experiments(), origins);
                if (event.branches() != null) {
                    appendBranches(text, event.branches());
                    branchChoices =
                            event.branches().hits().stream()
                                    .filter(h -> h.condition() != null)
                                    .map(BranchChoice::new)
                                    .toList();
                }
            }
            r.eventTypes().stream()
                    .filter(t -> t.observedCount() > 0)
                    .limit(200)
                    .forEach(
                            t ->
                                    text.append(t.name())
                                            .append(" × ")
                                            .append(t.observedCount())
                                            .append("\n")
                                            .append(t.firstObserved())
                                            .append(" – ")
                                            .append(t.lastObserved())
                                            .append("\n"));
        } else if (trace != null) {
            var spans =
                    r.spans().stream()
                            .filter(s -> s.traceId().equals(trace))
                            .sorted(Comparator.comparing(s -> new BigInteger(s.startUnixNano())))
                            .toList();
            text.append(msg("recordings.trace", Integer.toString(spans.size()))).append("\n");
            var displayed = new ArrayList<>(spans.subList(0, Math.min(200, spans.size())));
            if (focused != null && spans.size() > 200)
                spans.subList(200, spans.size()).stream()
                        .filter(s -> focused.spanId().equals(s.spanId()))
                        .findFirst()
                        .ifPresent(displayed::add);
            var sites =
                    displayed.stream()
                            .filter(s -> s.fixtureSite() != null)
                            .map(CallChoice::new)
                            .toList();
            if (!sites.isEmpty() && origins.size() == 1) {
                if (r.hasCheckedTrace()) callChoices = sites;
                else text.append(msg("recordings.call.legacy")).append("\n");
            }
            for (var s : displayed) {
                boolean selected = focused != null && focused.spanId().equals(s.spanId());
                if (selected) start = text.length();
                text.append(s.operation()).append(" · ").append(s.spanId());
                if (selected) end = text.length();
                if (!callChoices.isEmpty() && s.fixtureSite() != null)
                    text.append(" · OrderTelemetry.java:").append(s.fixtureSite().line());
                if (s.parentSpanId() != null) text.append(" ← ").append(s.parentSpanId());
                text.append("\n")
                        .append(s.startUnixNano())
                        .append(" – ")
                        .append(s.endUnixNano())
                        .append(" ns");
                text.append(" · status ")
                        .append(s.status())
                        .append(" · flags ")
                        .append(s.flags())
                        .append(" · ")
                        .append(
                                msg(
                                        (s.flags() & 1) == 1
                                                ? "recordings.sampled"
                                                : "recordings.noSampleFlag"));
                if (s.droppedAttributes() + s.droppedEvents() + s.droppedLinks() > 0)
                    text.append("\n")
                            .append(
                                    msg(
                                            "recordings.dropped",
                                            Long.toString(s.droppedAttributes()),
                                            Long.toString(s.droppedEvents()),
                                            Long.toString(s.droppedLinks())));
                if (s.reportedDescendants() != null)
                    text.append("\n")
                            .append(
                                    msg(
                                            "recordings.coverage",
                                            String.valueOf(s.reportedDescendants()),
                                            Integer.toString(spans.size() - 1)));
                if (s.rows() != null) text.append("\napp.order.rows_affected = ").append(s.rows());
                for (var link : s.links()) {
                    var target = linkedSpans.get(link);
                    if (target != null) available.add(new LinkChoice(link, target.operation()));
                    text.append("\n")
                            .append(
                                    msg(
                                            "recordings.spanLink",
                                            link.traceId(),
                                            link.spanId(),
                                            target == null
                                                    ? msg("recordings.missingLink")
                                                    : msg(
                                                            "recordings.observedLink",
                                                            target.operation())));
                    if (target != null
                            && "demo.AsyncOrders.execute".equals(s.operation())
                            && "demo.AsyncOrders.enqueue".equals(target.operation())) {
                        Long nanos = RuntimeRecording.AsyncSample.elapsed(s, target);
                        text.append("\n")
                                .append(
                                        nanos == null
                                                ? msg("recordings.clockUnknown")
                                                : msg(
                                                        "recordings.asyncElapsed",
                                                        Long.toString(nanos)));
                    }
                }
                if (s.moreLinks()) text.append("\n").append(msg("recordings.linkLimit"));
                if (s.parentSpanId() == null && s.links().isEmpty())
                    text.append("\n").append(msg("recordings.noRecordedLink"));
                text.append("\n");
            }
        } else text.append(msg("recordings.noSpans"));
        linkChoices(List.copyOf(available));
        body.setText(text.toString());
        if (start >= 0) body.select(start, end);
        else body.setCaretPosition(0);
    }

    private void linkChoices(List<LinkChoice> available) {
        choices = available;
        updateButton(openCall, !callChoices.isEmpty());
        updateButton(openCondition, !branchChoices.isEmpty());
        updateButton(follow, !choices.isEmpty());
        var target = focused == null ? null : linkedSpans.get(focused);
        updateButton(
                openSubmission,
                target != null
                        && target.asyncSample() != null
                        && "demo.AsyncOrders.enqueue".equals(target.operation()));
    }

    private void updateButton(JButton action, boolean visible) {
        if (visible == (action.getParent() == controls)) return;
        if (visible) controls.add(action);
        else controls.remove(action);
        controls.revalidate();
        controls.repaint();
    }

    private void chooseCall(Project project) {
        if (callChoices.isEmpty()) return;
        var shown = current;
        var witness = origins.getFirst();
        long ticket = ++callGeneration;
        java.util.function.BooleanSupplier active = () -> ticket == callGeneration && isShowing();
        java.util.function.Consumer<CallChoice> open =
                choice -> {
                    if (!active.getAsBoolean()) return;
                    session.work(
                            () -> session.store().recordedSite(shown, witness, choice.span()),
                            site -> {
                                if (active.getAsBoolean())
                                    SourceNavigation.open(
                                            project, session, siteAnchor(site), active);
                            },
                            error -> {
                                if (!active.getAsBoolean()) return;
                                load();
                                com.intellij.openapi.ui.Messages.showInfoMessage(
                                        project,
                                        msg("recordings.call.changed", error),
                                        "CodePerch");
                            });
                };
        if (callChoices.size() == 1) open.accept(callChoices.getFirst());
        else
            JBPopupFactory.getInstance()
                    .createPopupChooserBuilder(callChoices)
                    .setTitle(msg("recordings.call.choose"))
                    .setItemChosenCallback(open::accept)
                    .createPopup()
                    .showInCenterOf(this);
    }

    private static Review.Anchor siteAnchor(SourceAnchor site) {
        return new Review.Anchor(
                "site",
                "WORKTREE",
                "project",
                site.path(),
                "DISK_BYTES",
                site.sha256(),
                site.fromLine(),
                site.toLine(),
                null,
                null);
    }

    private void openSubmission(Project project) {
        var link = focused;
        var span = link == null ? null : linkedSpans.get(link);
        if (span == null
                || span.asyncSample() == null
                || !"demo.AsyncOrders.enqueue".equals(span.operation())) return;
        var anchor = siteAnchor(span.asyncSample().anchor());
        long ticket = generation;
        SourceNavigation.open(
                project, session, anchor, () -> ticket == generation && link.equals(focused));
    }

    private void openCondition(Project project) {
        if (branchChoices.isEmpty()) return;
        long ticket = generation;
        if (branchChoices.size() == 1) {
            openCondition(project, branchChoices.getFirst().hit(), ticket);
            return;
        }
        JBPopupFactory.getInstance()
                .createPopupChooserBuilder(branchChoices)
                .setTitle(msg("recordings.branch.pick"))
                .setItemChosenCallback(choice -> openCondition(project, choice.hit(), ticket))
                .createPopup()
                .showInCenterOf(this);
    }

    private void openCondition(Project project, FixtureBranches.Hit hit, long ticket) {
        var anchor =
                new Review.Anchor(
                        "condition",
                        "WORKTREE",
                        "project",
                        "src/main/java/demo/branch/BranchPolicy.java",
                        "DISK_BYTES",
                        hit.sourceSha(),
                        hit.line(),
                        hit.line(),
                        null,
                        null);
        SourceNavigation.open(
                project, session, anchor, () -> ticket == generation, hit.condition());
    }

    private void openLink() {
        if (choices.isEmpty()) return;
        var choice =
                choices.size() == 1
                        ? choices.getFirst()
                        : (LinkChoice)
                                JOptionPane.showInputDialog(
                                        this,
                                        msg("recordings.pickLink"),
                                        msg("recordings.openLink"),
                                        JOptionPane.PLAIN_MESSAGE,
                                        null,
                                        choices.toArray(),
                                        choices.getFirst());
        if (choice == null) return;
        focused = choice.link();
        traces.setSelectedItem(focused.traceId());
        showSelected();
        body.requestFocusInWindow();
    }

    private static void appendReceiptMethods(
            StringBuilder text, List<RuntimeRecording.EventType> events) {
        for (var event : events) {
            if (event.receiptMethod().isEmpty()) continue;
            text.append("\ndemo.ReceiptPolicy.shouldRecord(I)Z · ")
                    .append(event.name())
                    .append("\n");
            for (var method : event.receiptMethod()) {
                text.append(
                                msg(
                                        "recordings.methodDefinition",
                                        Long.toString(method.classId()),
                                        method.loaderId() == null
                                                ? msg("recordings.unknown")
                                                : method.loaderId().toString()))
                        .append("\n");
                text.append(
                                method.latestInvocations() == null
                                        ? msg(
                                                "recordings.methodTraces",
                                                Long.toString(method.records()),
                                                method.latestAt())
                                        : msg(
                                                "recordings.methodTiming",
                                                method.latestInvocations().toString(),
                                                method.latestAt(),
                                                Long.toString(method.records())))
                        .append("\n");
            }
            if (event.moreDefinitions()) text.append(msg("recordings.methodOverflow")).append("\n");
            text.append("\n");
        }
    }

    private void appendMethodCalls(StringBuilder text, FixtureMethodCalls facts) {
        text.append(msg("recordings.calls.title")).append("\n");
        if (facts.incomplete()) {
            text.append(msg("recordings.calls.incomplete")).append("\n");
            return;
        }
        text.append(
                        msg(
                                "recordings.calls.window",
                                facts.window().toString(),
                                msg("recordings.calls." + facts.end())))
                .append("\n")
                .append(
                        msg(
                                facts.reload() == null
                                        ? "recordings.calls.definition"
                                        : "recordings.calls.class",
                                facts.classId().toString(),
                                facts.loaderId() == null
                                        ? msg("frame.unknown")
                                        : facts.loaderId().toString()))
                .append("\n");
        if (facts.reload() != null) {
            var reload = facts.reload();
            text.append(
                            msg(
                                    "recordings.calls.reload",
                                    Long.toString(reload.redefinitionId()),
                                    Integer.toString(reload.newEpoch() - 1),
                                    Integer.toString(reload.newEpoch())))
                    .append("\n");
        }
        if (facts.connection() != null) {
            var link = windowLink;
            if (link == null)
                text.append(msg("recordings.calls.unverified", facts.connection().toString()));
            else
                text.append(
                        msg(
                                "recordings.calls.connected",
                                link.id().toString(),
                                link.end() == null
                                        ? msg("runs.debugEndUnknown")
                                        : msg(
                                                "runs.debugEnd." + link.end(),
                                                java.time.Instant.ofEpochMilli(link.endedAt())
                                                        .toString())));
            text.append("\n");
        }
        if (facts.calls().isEmpty()) text.append(msg("recordings.calls.empty")).append("\n");
        for (var call : facts.calls()) {
            if (facts.reload() != null) {
                int epoch =
                        facts.reload().newEpoch()
                                - (call.id() < facts.reload().firstNewCall() ? 1 : 0);
                text.append(msg("recordings.calls.epoch", Integer.toString(epoch))).append(" · ");
            }
            text.append(
                            msg(
                                    "recordings.calls.row",
                                    Integer.toString(call.id()),
                                    Integer.toString(call.parent()),
                                    Long.toString(call.thread()),
                                    Integer.toString(call.entrySequence()),
                                    msg("recordings.calls." + call.outcome()),
                                    call.terminalSequence() == null
                                            ? msg("frame.unknown")
                                            : call.terminalSequence().toString(),
                                    Long.toString(call.entryOffsetNanos()),
                                    call.terminalOffsetNanos() == null
                                            ? msg("frame.unknown")
                                            : call.terminalOffsetNanos().toString()))
                    .append("\n");
        }
        if (facts.omittedEntries() > 0)
            text.append(msg("recordings.calls.limited", Long.toString(facts.omittedEntries())))
                    .append("\n");
    }

    private static void appendTransactions(StringBuilder text, FixtureTransactions transactions) {
        text.append(msg("recordings.tx.title")).append("\n");
        for (var tx : transactions.items()) {
            text.append(
                            msg(
                                    "recordings.tx.group",
                                    tx.id(),
                                    tx.scopeId() == null
                                            ? msg("recordings.unknown")
                                            : tx.scopeId()))
                    .append("\n")
                    .append(msg("recordings.tx.outcome", msg("recordings.tx." + tx.completion())))
                    .append("\n");
            if (tx.boundary() != null)
                text.append(msg("recordings.tx." + tx.boundary().name())).append("\n");
            if (tx.borrow() != null)
                text.append(
                                msg(
                                        "recordings.tx.borrow",
                                        tx.borrow().connectionId(),
                                        tx.borrow().leaseId()))
                        .append("\n");
            for (var step : tx.steps()) {
                text.append(step.at()).append(" · ").append(msg("recordings.tx." + step.phase()));
                if (step.slot() != null)
                    text.append(" · ").append(msg("recordings.tx.slot", step.slot().toString()));
                if (step.rows() >= 0)
                    text.append(" · ")
                            .append(msg("recordings.tx.rows", Integer.toString(step.rows())));
                else if (step.phase().equals("BATCH_RESULT"))
                    text.append(" · ")
                            .append(
                                    msg(
                                            step.rows() == java.sql.Statement.SUCCESS_NO_INFO
                                                    ? "recordings.tx.unknownRows"
                                                    : "recordings.tx.executeFailed"));
                if (!step.state().isEmpty()) text.append(" · ").append(step.state());
                text.append("\n");
            }
            text.append("\n");
        }
        if (transactions.ignoredEvents() > 0)
            text.append(
                            msg(
                                    "recordings.tx.ignored",
                                    Integer.toString(transactions.ignoredEvents())))
                    .append("\n");
        if (transactions.moreTransactions()) text.append(msg("recordings.tx.limit")).append("\n");
    }

    private static void appendReplicaReads(StringBuilder text, ReplicaReads reads) {
        text.append(msg("recordings.replica.title")).append("\n");
        String unknown = msg("recordings.unknown");
        for (var p : reads.samples()) {
            text.append(msg("recordings.replica.read", p.readAt(), p.state()))
                    .append("\n")
                    .append(
                            msg(
                                    "recordings.replica.attempt",
                                    p.attemptId(),
                                    p.scopeId(),
                                    Integer.toString(p.updateCount())))
                    .append("\n")
                    .append(
                            msg(
                                    "recordings.replica.positions",
                                    Objects.toString(p.afterCommit(), unknown),
                                    Objects.toString(p.received(), unknown),
                                    Objects.toString(p.replayed(), unknown)))
                    .append("\n")
                    .append(msg("recordings.replica." + p.progress().name()))
                    .append("\n");
            if (p.paused()) text.append(msg("recordings.replica.paused")).append("\n");
            text.append("\n");
        }
        if (reads.ignored() > 0)
            text.append(msg("recordings.tx.ignored", Integer.toString(reads.ignored())))
                    .append("\n");
        if (reads.more()) text.append(msg("recordings.replica.limit")).append("\n");
    }

    private static void appendExperiments(
            StringBuilder text, FixtureExperiments evidence, List<RecordingSource> origins) {
        text.append("\n").append(msg("experiment.title")).append("\n");
        for (var attempt : evidence.attempts()) {
            long observed = java.time.Instant.parse(attempt.observedAt()).toEpochMilli();
            boolean matched =
                    origins.size() == 1
                            && origins.getFirst().pid() == attempt.pid()
                            && origins.getFirst().processStartedAt() == attempt.processStart()
                            && origins.getFirst().windowStart() <= observed
                            && origins.getFirst().windowEnd() >= observed;
            String status =
                    attempt.state() == FixtureExperiments.State.RETURNED
                            ? msg("experiment.RETURNED", attempt.returned().toString())
                            : msg("experiment." + attempt.state().name());
            text.append(msg("experiment.route." + attempt.route().name())).append("\n");
            text.append(
                            msg(
                                    "experiment.attempt",
                                    Integer.toString(attempt.number()),
                                    Integer.toString(attempt.inputCase()),
                                    status,
                                    Long.toString(attempt.pid()),
                                    msg(matched ? "experiment.matched" : "experiment.unbound"),
                                    attempt.observedAt()))
                    .append("\n");
        }
        if (evidence.incomplete()) text.append(msg("experiment.incomplete")).append("\n");
    }

    private static void appendBranches(StringBuilder text, FixtureBranches branches) {
        text.append(msg("recordings.branch.title")).append("\n");
        for (var hit : branches.hits()) {
            text.append(hit.at())
                    .append(" · demo.branch.BranchPolicy.")
                    .append(hit.method())
                    .append(hit.descriptor())
                    .append("\n")
                    .append(
                            msg(
                                    "recordings.branch.location",
                                    Long.toString(hit.classId()),
                                    Long.toString(hit.loaderId()),
                                    Integer.toString(hit.bci()),
                                    hit.line() > 0
                                            ? Integer.toString(hit.line())
                                            : msg("recordings.unknown")))
                    .append("\n")
                    .append(msg("recordings.branch." + hit.mapping().name()))
                    .append("\n")
                    .append(msg("recordings.branch." + hit.epoch().name()))
                    .append("\n")
                    .append(msg("recordings.branch.build", hit.classSha(), hit.sourceSha()))
                    .append("\n\n");
        }
        if (branches.ignored() > 0)
            text.append(msg("recordings.tx.ignored", Integer.toString(branches.ignored())))
                    .append("\n");
        if (branches.more()) text.append(msg("recordings.branch.limit")).append("\n");
    }

    private void compare() {
        var first = current;
        var firstOrigins = origins;
        String left = (String) traces.getSelectedItem();
        if (first == null || left == null) return;
        var choices = new ArrayList<TraceFile>();
        for (int i = 0; i < files.getItemCount(); i++)
            if (files.getItemAt(i).startsWith("OTLP_JSON-"))
                choices.add(new TraceFile(files.getItemAt(i)));
        com.intellij.openapi.ui.popup.JBPopupFactory.getInstance()
                .createPopupChooserBuilder(choices)
                .setTitle(msg("recordings.other"))
                .setItemChosenCallback(file -> compareWith(first, firstOrigins, left, file.id()))
                .createPopup()
                .showInCenterOf(this);
    }

    private record TraceFile(String id) {
        @Override
        public String toString() {
            String sha = id.substring("OTLP_JSON-".length());
            return "OTLP · " + sha.substring(0, 16) + "…" + sha.substring(sha.length() - 8);
        }
    }

    private void compareWith(
            RuntimeRecording first, List<RecordingSource> firstOrigins, String left, String id) {
        session.work(
                () -> loadRecording(id),
                loaded -> {
                    var other = loaded.recording();
                    var candidates = traces(other);
                    if (candidates.length == 0) return;
                    String selection =
                            candidates.length == 1
                                    ? candidates[0]
                                    : (String)
                                            JOptionPane.showInputDialog(
                                                    this,
                                                    "Trace ID",
                                                    msg("recordings.compare"),
                                                    JOptionPane.PLAIN_MESSAGE,
                                                    null,
                                                    candidates,
                                                    null);
                    if (selection == null) return;
                    session.work(
                            () -> TraceComparison.compare(first, left, other, selection),
                            result -> {
                                String detail =
                                        msg("recordings." + result.kind())
                                                + "\nA · "
                                                + Objects.toString(result.left(), "—")
                                                + " · "
                                                + Objects.toString(result.leftRows(), "—")
                                                + "\nB · "
                                                + Objects.toString(result.right(), "—")
                                                + " · "
                                                + Objects.toString(result.rightRows(), "—")
                                                + (result.missingRows()
                                                        ? "\n" + msg("recordings.missingRows")
                                                        : "");
                                var output =
                                        new JTextArea(
                                                detail
                                                        + "\n\nA · "
                                                        + left
                                                        + "\nSHA-256 "
                                                        + first.fileSha256()
                                                        + "\n"
                                                        + identity(firstOrigins)
                                                        + "\n\nB · "
                                                        + selection
                                                        + "\nSHA-256 "
                                                        + other.fileSha256()
                                                        + "\n"
                                                        + identity(loaded.origins()),
                                                15,
                                                60);
                                output.setEditable(false);
                                output.setLineWrap(true);
                                output.setWrapStyleWord(true);
                                var target = session.target();
                                boolean observed =
                                        Set.of("OBSERVED_ROW_COUNT", "OBSERVED_PATH")
                                                .contains(result.kind());
                                if (target == null
                                        || firstOrigins.size() != 1
                                        || loaded.origins().size() != 1
                                        || !observed) {
                                    JOptionPane.showMessageDialog(
                                            this,
                                            new JBScrollPane(output),
                                            msg("recordings.compare"),
                                            JOptionPane.PLAIN_MESSAGE);
                                    return;
                                }
                                var question =
                                        target.review().questions().stream()
                                                .filter(q -> q.id().equals(target.question()))
                                                .findFirst()
                                                .orElseThrow();
                                var content =
                                        new Object[] {
                                            new JBScrollPane(output),
                                            msg("recordings.question", question.text()),
                                            msg("recordings.pinScope")
                                        };
                                int choice =
                                        JOptionPane.showOptionDialog(
                                                this,
                                                content,
                                                msg("recordings.compare"),
                                                JOptionPane.DEFAULT_OPTION,
                                                JOptionPane.PLAIN_MESSAGE,
                                                null,
                                                new Object[] {msg("recordings.pin"), msg("cancel")},
                                                msg("cancel"));
                                if (choice != 0) return;
                                var pair =
                                        new ComparisonReference(
                                                new ComparisonReference.Side(
                                                        first.importId(),
                                                        left,
                                                        result.leftSpan(),
                                                        firstOrigins.getFirst().runId()),
                                                new ComparisonReference.Side(
                                                        other.importId(),
                                                        selection,
                                                        result.rightSpan(),
                                                        loaded.origins().getFirst().runId()));
                                session.work(
                                        () ->
                                                session.store()
                                                        .pinComparison(
                                                                target.review(),
                                                                target.question(),
                                                                pair,
                                                                detail),
                                        saved -> session.changedInBackground(saved.analysisId()));
                            });
                });
    }
}
