package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import java.awt.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import javax.swing.*;
import org.codeperch.analysis.core.*;

final class AnalysisPanel extends JPanel {
    private final Project project;
    private final AnalysisSession session;
    private final java.util.function.Consumer<String> inspectRow;
    private final JComboBox<String> entries = new JComboBox<>();
    private final JTextArea detail = new JTextArea();
    private final SelectionDeclaration declaration;
    private final CitationDetails citations;
    private final JPanel commands = new JPanel();
    private final JBScrollPane commandScroll = new JBScrollPane(commands);
    private Review review;
    private final Timer leaseExpiry =
            new Timer(
                    1,
                    e -> {
                        if (review != null && isShowing()) render();
                    });
    private String selectedText = "";
    private long generation;
    private String activeQuestion;
    private List<ReviewStore.Request> requests = List.of();

    AnalysisPanel(
            Project project,
            AnalysisSession session,
            java.util.function.Consumer<String> inspectRow) {
        super(new BorderLayout(4, 4));
        this.project = project;
        this.session = session;
        this.inspectRow = inspectRow;
        leaseExpiry.setRepeats(false);
        setBorder(JBUI.Borders.empty(8));
        entries.getAccessibleContext().setAccessibleName(msg("reviews"));
        entries.addActionListener(event -> loadSelection());
        declaration = new SelectionDeclaration(project);
        var header = new JPanel(new BorderLayout());
        header.add(entries, BorderLayout.NORTH);
        header.add(declaration, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        detail.setEditable(false);
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        detail.setText(msg("window.empty"));
        citations = new CitationDetails(() -> render(true), this::openCitation);
        var content = new JPanel(new BorderLayout(0, 2));
        content.add(new JBScrollPane(detail), BorderLayout.CENTER);
        content.add(citations, BorderLayout.SOUTH);
        add(content, BorderLayout.CENTER);
        commands.setLayout(new GridLayout(0, 1, 2, 2));
        commandScroll.setBorder(JBUI.Borders.empty());
        commandScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        add(commandScroll, BorderLayout.SOUTH);
        buttons();
    }

    void addIfMissing(String id) {
        for (int i = 0; i < entries.getItemCount(); i++) {
            if (id.equals(entries.getItemAt(i))) return;
        }
        entries.addItem(id);
    }

    void reload(String id) {
        long ticket = ++generation;
        session.work(
                () -> session.store().ids(),
                ids -> {
                    if (ticket != generation) return;
                    entries.setModel(new DefaultComboBoxModel<>(ids.toArray(String[]::new)));
                    if (id != null && ids.contains(id)) entries.setSelectedItem(id);
                    loadSelection();
                });
    }

    private record Loaded(ReviewStore.Snapshot snapshot, String excerpt) {}

    private void loadSelection() {
        long ticket = ++generation;
        String id = (String) entries.getSelectedItem();
        review = null;
        declaration.clear();
        citations.clear();
        selectedText = "";
        detail.setText(msg("window.empty"));
        buttons();
        if (id == null) return;
        session.work(
                () -> new Loaded(session.store().snapshot(id), session.store().excerpt(id)),
                loaded -> {
                    if (ticket != generation) return;
                    review = loaded.snapshot.review();
                    requests = loaded.snapshot.requests();
                    selectedText = loaded.excerpt;
                    if (review.questions().stream().noneMatch(q -> q.id().equals(activeQuestion)))
                        activeQuestion = review.rootQuestionId();
                    render();
                });
    }

    AnalysisSession.QuestionTarget target() {
        return review == null ? null : new AnalysisSession.QuestionTarget(review, activeQuestion);
    }

    void showFollowUp(Review saved) {
        activeQuestion = saved.questions().getLast().id();
        session.select(saved.analysisId());
    }

    void refreshIfSelected(String id) {
        if (id.equals(entries.getSelectedItem())) loadSelection();
    }

    @Override
    public void removeNotify() {
        leaseExpiry.stop();
        super.removeNotify();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (review != null) render();
    }

    private void render() {
        render(false);
    }

    private void render(boolean revealEvidence) {
        leaseExpiry.stop();
        var anchor = review.anchorFor(activeQuestion);
        declaration.showFor(review.analysisId(), anchor);
        var q =
                review.questions().stream()
                        .filter(item -> item.id().equals(activeQuestion))
                        .findFirst()
                        .orElseThrow();
        var body =
                new StringBuilder(q.text())
                        .append("\n\n")
                        .append(anchor.path())
                        .append(" · ")
                        .append(anchor.fromLine())
                        .append("–")
                        .append(anchor.toLine())
                        .append("\n")
                        .append(anchor.contentBasis())
                        .append(" · SHA-256 ")
                        .append(anchor.sha256())
                        .append("\n")
                        .append(msg("revision", review.revision()));
        var request = activeRequest();
        if (request != null) {
            String state;
            if (request.state() == ReviewStore.RequestState.CLAIMED) {
                long remaining = request.lease().expiresAt() - System.currentTimeMillis();
                if (remaining <= 0) state = msg("request.expired");
                else {
                    state =
                            request.lease().baseRevision() != review.revision()
                                    ? msg("request.stale")
                                    : msg(
                                            "request.CLAIMED",
                                            java.time.Instant.ofEpochMilli(
                                                            request.lease().expiresAt())
                                                    .toString());
                    leaseExpiry.setInitialDelay((int) Math.min(120001, remaining + 1));
                    leaseExpiry.restart();
                }
            } else state = msg("request." + request.state());
            body.append("\n").append(state);
        }
        if ("DOCUMENT_SNAPSHOT".equals(anchor.type()))
            body.append("\n").append(msg("snapshot.origin"));
        if (anchor.diff() != null)
            body.append("\n").append(msg("diff.range", anchor.diff().side()));
        if (anchor.library() != null)
            body.append("\n")
                    .append(anchor.library().module())
                    .append(" · ")
                    .append(anchor.library().artifact());
        if (anchor.id().equals(review.anchorFor(review.rootQuestionId()).id())
                && !selectedText.isEmpty()) body.append("\n\n").append(selectedText);
        for (var f : review.findings()) {
            if (f.questionId().equals(activeQuestion)) body.append("\n\n").append(findingText(f));
        }
        int evidenceStart = body.length();
        citations.update(review, activeQuestion, body);
        detail.setText(body.toString());
        detail.setCaretPosition(
                revealEvidence && body.length() > evidenceStart ? evidenceStart + 2 : 0);
        buttons();
    }

    private String findingText(Review.Finding f) {
        String assessment = f.reviewState() == null ? "" : " · " + msg("review." + f.reviewState());
        // 评价保留原发现作者，原因是用户自己的记录。
        var origin = f;
        while (origin.supersedes() != null) {
            String previous = origin.supersedes();
            origin =
                    review.findings().stream()
                            .filter(candidate -> candidate.id().equals(previous))
                            .findFirst()
                            .orElseThrow();
        }
        String originalId = origin.id();
        boolean client =
                requests.stream()
                        .anyMatch(
                                r ->
                                        r.applied() != null
                                                && r.applied().resultId().equals(originalId));
        return (client ? msg("finding.client") : msg("finding." + f.status()))
                + assessment
                + " · "
                + String.join(", ", f.evidenceIds())
                + "\n"
                + f.text()
                + (f.reviewReason() == null ? "" : "\n" + msg("review.reason", f.reviewReason()));
    }

    private record Inspection(
            String details, SourceAnchor left, SourceAnchor right, String update) {}

    private void inspectObservation() {
        var item = review;
        var facts =
                item.findings().stream()
                        .filter(
                                f ->
                                        f.questionId().equals(activeQuestion)
                                                && "OBSERVED".equals(f.status()))
                        .map(f -> f.evidenceIds().getFirst())
                        .distinct()
                        .toArray(String[]::new);
        if (facts.length == 0) return;
        String selected =
                facts.length == 1
                        ? facts[0]
                        : (String)
                                JOptionPane.showInputDialog(
                                        this,
                                        msg("recordings.inspect"),
                                        msg("recordings.inspect"),
                                        JOptionPane.PLAIN_MESSAGE,
                                        null,
                                        facts,
                                        facts[0]);
        if (selected != null) inspectObservation(item, selected);
    }

    private void inspectObservation(Review item, String selected) {
        String question = activeQuestion;
        session.work(
                () -> {
                    var store = session.store();
                    var pair = store.comparison(item.analysisId(), selected);
                    var confirmed = store.verify(pair);
                    var stored =
                            item.evidence().stream()
                                    .filter(e -> e.id().equals(selected))
                                    .findFirst()
                                    .orElseThrow();
                    if (!confirmed.equals(stored.comparison()))
                        throw new IOException("OBSERVATION_MISMATCH");
                    var left = store.fixtureSite(pair.left());
                    var right = store.fixtureSite(pair.right());
                    String details =
                            msg("recordings.pinScope")
                                    + "\n\nA · "
                                    + describe(pair.left())
                                    + siteLabel(left)
                                    + "\n\nB · "
                                    + describe(pair.right())
                                    + siteLabel(right);
                    String update =
                            "OBSERVED_ROW_COUNT".equals(confirmed.kind())
                                    ? msg(
                                                    "database.updates",
                                                    stored.id(),
                                                    Integer.toString(item.revision()),
                                                    Long.toString(confirmed.leftRows()),
                                                    Long.toString(confirmed.rightRows()))
                                            + "\nA · "
                                            + describe(pair.left())
                                            + "\nB · "
                                            + describe(pair.right())
                                    : null;
                    return new Inspection(details, left, right, update);
                },
                view -> {
                    if (review != item || !question.equals(activeQuestion)) return;
                    var text = new JTextArea(view.details(), 14, 60);
                    text.setEditable(false);
                    text.setLineWrap(true);
                    text.setCaretPosition(0);
                    var buttons = new java.util.ArrayList<String>();
                    if (view.left() != null) buttons.add(msg("recordings.openSite", "A"));
                    if (view.right() != null) buttons.add(msg("recordings.openSite", "B"));
                    int lookup = -1;
                    if (view.update() != null
                            && project.getService(FixtureDatabaseAccess.class) != null) {
                        lookup = buttons.size();
                        buttons.add(msg("database.fromUpdate"));
                    }
                    String close = msg("close");
                    buttons.add(close);
                    int choice =
                            JOptionPane.showOptionDialog(
                                    this,
                                    new JBScrollPane(text),
                                    msg("recordings.inspect"),
                                    JOptionPane.DEFAULT_OPTION,
                                    JOptionPane.PLAIN_MESSAGE,
                                    null,
                                    buttons.toArray(),
                                    close);
                    if (choice < 0 || choice == buttons.size() - 1 || review != item) return;
                    if (choice == lookup) {
                        inspectRow.accept(view.update());
                        return;
                    }
                    var site = choice == 0 && view.left() != null ? view.left() : view.right();
                    var anchor =
                            new Review.Anchor(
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
                    navigateLive(anchor, () -> review == item);
                });
    }

    private static String siteLabel(SourceAnchor site) {
        return site == null
                ? ""
                : "\n"
                        + msg(
                                "recordings.reportedSite",
                                site.path(),
                                Integer.toString(site.fromLine()),
                                site.sha256());
    }

    private static String describe(org.codeperch.analysis.core.ComparisonReference.Side side) {
        return "runId "
                + side.runId()
                + "\ntraceId "
                + side.traceId()
                + "\nspanId "
                + java.util.Objects.toString(side.spanId(), "—")
                + "\n"
                + side.importId();
    }

    private void buttons() {
        commands.removeAll();
        if (review != null) {
            button("open.source", this::navigate);
            var anchor = review.anchorFor(activeQuestion);
            if (anchor.diff() != null && anchor.path().endsWith(".java")) {
                var java = project.getService(JavaReviewNavigation.class);
                if (java != null)
                    button(
                            "diff.calls",
                            () -> {
                                var item = review;
                                var question = activeQuestion;
                                java.showCalls(
                                        session,
                                        anchor,
                                        this,
                                        () -> review == item && question.equals(activeQuestion));
                            });
            }
            button("pin", this::pin);
            button("follow", this::follow);
            if (review.questions().size() > 1) button("questions", this::chooseQuestion);
            if (review.findings().stream().anyMatch(f -> f.questionId().equals(activeQuestion)))
                button("assess", this::assess);
            if (review.findings().stream()
                    .anyMatch(
                            f ->
                                    f.questionId().equals(activeQuestion)
                                            && "OBSERVED".equals(f.status())))
                button("recordings.inspect", this::inspectObservation);
            if (review.revision() > 1) button("history", this::history);
            var request = activeRequest();
            boolean enqueue =
                    request == null || request.state() == ReviewStore.RequestState.CANCELLED;
            if (request == null || request.state() != ReviewStore.RequestState.APPLIED)
                button(
                        enqueue ? "request.queue" : "request.cancel",
                        () -> changeRequest(request, enqueue));
            button("share", () -> share(false));
            if (GrantSelection.supportsSelectionSharing()
                    && com.intellij
                                    .openapi
                                    .actionSystem
                                    .ActionManager
                                    .getInstance()
                                    .getAction("CodePerch.Analysis.Grant")
                            != null) button("share.ai", () -> share(true));
            if (session.shared.hasGrants())
                button(
                        "share.stop",
                        () -> {
                            session.shared.revoke();
                            session.requestWaits.changed();
                            buttons();
                        });
        }
        button("import", this::importFile);
        commandScroll.setPreferredSize(
                new Dimension(
                        160, Math.min(JBUI.scale(230), commands.getPreferredSize().height + 2)));
        commands.revalidate();
        revalidate();
        commands.repaint();
    }

    private void button(String key, Runnable action) {
        var button = new JButton(msg(key));
        button.addActionListener(event -> action.run());
        // 键盘遍历到下方动作时，让整枚按钮进入当前面板的可视范围。
        button.addFocusListener(
                new java.awt.event.FocusAdapter() {
                    @Override
                    public void focusGained(java.awt.event.FocusEvent event) {
                        button.scrollRectToVisible(
                                new Rectangle(0, 0, button.getWidth(), button.getHeight()));
                    }
                });
        commands.add(button);
    }

    private ReviewStore.Request activeRequest() {
        return requests.stream()
                .filter(r -> r.questionId().equals(activeQuestion))
                .findFirst()
                .orElse(null);
    }

    private void changeRequest(ReviewStore.Request request, boolean enqueue) {
        var item = review;
        String question = activeQuestion;
        String expected = request == null ? null : request.requestId();
        session.work(
                () ->
                        session.store()
                                .changeRequest(
                                        item.analysisId(),
                                        item.revision(),
                                        question,
                                        expected,
                                        enqueue),
                saved -> {
                    session.requestWaits.changed();
                    if (review == item && !project.isDisposed()) loadSelection();
                });
    }

    private void navigate() {
        navigate(review.anchorFor(activeQuestion));
    }

    private void openCitation(CitationDetails.Citation citation) {
        if (review == null) return;
        if (citation.evidence().comparison() != null)
            inspectObservation(review, citation.evidence().id());
        else navigate(citation.anchor());
    }

    private void navigate(Review.Anchor a) {
        var item = review;
        String question = activeQuestion;
        java.util.function.BooleanSupplier current =
                () -> review == item && question.equals(activeQuestion);
        if (a.diff() != null) {
            HistoricalDiff.open(project, session, a, current);
            return;
        }
        if ("DOCUMENT_SNAPSHOT".equals(a.type())) {
            session.work(
                    () -> {
                        try {
                            return session.store().version(a.sha256());
                        } catch (IOException missing) {
                            if ("MISSING_DIFF_VERSION".equals(missing.getMessage())) return null;
                            throw missing;
                        }
                    },
                    body -> {
                        if (!current.getAsBoolean()) return;
                        if (body == null) navigateLive(a, current);
                        else {
                            var type =
                                    com.intellij
                                            .openapi
                                            .fileTypes
                                            .FileTypeManager
                                            .getInstance()
                                            .getFileTypeByFileName(a.path());
                            String name = Path.of(a.path()).getFileName().toString();
                            var frozen =
                                    new com.intellij.testFramework.LightVirtualFile(
                                            msg("snapshot.name", name, a.sha256().substring(0, 12)),
                                            type,
                                            body);
                            frozen.setWritable(false);
                            openRange(frozen, a);
                        }
                    });
            return;
        }
        navigateLive(a, current);
    }

    private void navigateLive(Review.Anchor a, java.util.function.BooleanSupplier current) {
        session.work(
                () -> {
                    if (a.library() != null) return LibrarySource.resolve(project, a);
                    Path path;
                    try {
                        path = a.source().resolve(session.root());
                    } catch (NoSuchFileException absent) {
                        throw new IOException(
                                "DOCUMENT_SNAPSHOT".equals(a.type())
                                        ? "MISSING_DOCUMENT_SNAPSHOT"
                                        : "MISSING_SOURCE");
                    }
                    if (Files.size(path) > SourceAnchor.MAX_BYTES)
                        throw new IOException("LIMIT_EXCEEDED");
                    var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
                    if (file == null) throw new IOException("MISSING_SOURCE");
                    if ("DISK_BYTES".equals(a.contentBasis())) {
                        try (var in = Files.newInputStream(path)) {
                            byte[] data = in.readNBytes(SourceAnchor.MAX_BYTES + 1);
                            if (data.length > SourceAnchor.MAX_BYTES)
                                throw new IOException("LIMIT_EXCEEDED");
                            var sha =
                                    java.security.MessageDigest.getInstance("SHA-256").digest(data);
                            if (!a.sha256().equals(java.util.HexFormat.of().formatHex(sha)))
                                throw new IOException("SOURCE_DRIFT");
                        }
                    }
                    return file;
                },
                file -> {
                    if (!current.getAsBoolean()) return;
                    var manager = FileDocumentManager.getInstance();
                    var doc = manager.getDocument(file);
                    if (doc == null
                            || doc.getTextLength() > SourceAnchor.MAX_BYTES
                            || a.toLine() > doc.getLineCount()
                            || ("DISK_BYTES".equals(a.contentBasis())
                                    && manager.isDocumentUnsaved(doc))) {
                        Messages.showInfoMessage(project, msg("drift"), "CodePerch");
                        return;
                    }
                    var frozen = doc.getImmutableCharSequence();
                    long stamp = doc.getModificationStamp(),
                            fileStamp = file.getModificationStamp();
                    session.work(
                            () ->
                                    !"DOCUMENT_UTF8".equals(a.contentBasis())
                                            || a.sha256()
                                                    .equals(SourceAnchor.digest(frozen.toString())),
                            matches -> {
                                if (!current.getAsBoolean()) return;
                                if (!matches
                                        || !file.isValid()
                                        || doc.getModificationStamp() != stamp
                                        || file.getModificationStamp() != fileStamp) {
                                    Messages.showInfoMessage(project, msg("drift"), "CodePerch");
                                    return;
                                }
                                openRange(file, a);
                            });
                });
    }

    private void openRange(com.intellij.openapi.vfs.VirtualFile file, Review.Anchor anchor) {
        var doc = FileDocumentManager.getInstance().getDocument(file);
        if (doc == null || anchor.toLine() > doc.getLineCount()) {
            Messages.showInfoMessage(project, msg("drift"), "CodePerch");
            return;
        }
        var target = new OpenFileDescriptor(project, file, anchor.fromLine() - 1, 0);
        var editor = FileEditorManager.getInstance(project).openTextEditor(target, true);
        if (editor != null)
            editor.getSelectionModel()
                    .setSelection(
                            doc.getLineStartOffset(anchor.fromLine() - 1),
                            doc.getLineEndOffset(anchor.toLine() - 1));
    }

    private void pin() {
        var item = review;
        var note = Messages.showInputDialog(project, msg("pin.prompt"), msg("pin"), null);
        if (note == null || note.isBlank()) return;
        String question = activeQuestion;
        session.work(
                () -> session.store().save(item.pin(question, note), item.revision(), ""),
                saved -> session.select(saved.analysisId()));
    }

    private record Choice<T>(String title, T value) {
        @Override
        public String toString() {
            return title;
        }
    }

    private void follow() {
        var item = review;
        String parent = activeQuestion;
        String text = Messages.showInputDialog(project, msg("follow.prompt"), msg("follow"), null);
        if (text == null || text.isBlank()) return;
        session.work(
                () -> session.store().saveQuestion(item.follow(parent, text), item.revision(), ""),
                saved -> {
                    activeQuestion = saved.questions().getLast().id();
                    session.select(saved.analysisId());
                });
    }

    private void chooseQuestion() {
        var choices =
                review.questions().stream()
                        .map(
                                q ->
                                        new Choice<>(
                                                (q.parentId() == null
                                                                ? msg("root.question")
                                                                : msg("follow"))
                                                        + " · "
                                                        + q.text(),
                                                q.id()))
                        .toArray();
        var selected =
                JOptionPane.showInputDialog(
                        this,
                        msg("questions"),
                        "CodePerch",
                        JOptionPane.PLAIN_MESSAGE,
                        null,
                        choices,
                        null);
        if (selected instanceof Choice<?> c) {
            activeQuestion = (String) c.value();
            render();
        }
    }

    private void assess() {
        var item = review;
        var replaced =
                item.findings().stream()
                        .map(Review.Finding::supersedes)
                        .collect(java.util.stream.Collectors.toSet());
        var choices =
                item.findings().stream()
                        .filter(
                                f ->
                                        f.questionId().equals(activeQuestion)
                                                && !replaced.contains(f.id()))
                        .map(f -> new Choice<>(findingText(f).replace('\n', ' '), f.id()))
                        .toArray();
        var selected =
                choices.length == 1
                        ? choices[0]
                        : JOptionPane.showInputDialog(
                                this,
                                msg("assess"),
                                "CodePerch",
                                JOptionPane.PLAIN_MESSAGE,
                                null,
                                choices,
                                null);
        if (!(selected instanceof Choice<?> choice)) return;
        String[] states = {
            msg("review.ACCEPTED"), msg("review.QUESTIONED"), msg("review.RECHECKED"), msg("cancel")
        };
        int result =
                JOptionPane.showOptionDialog(
                        this,
                        choice.title(),
                        msg("assess"),
                        JOptionPane.DEFAULT_OPTION,
                        JOptionPane.PLAIN_MESSAGE,
                        null,
                        states,
                        states[3]);
        String state =
                switch (result) {
                    case 0 -> "ACCEPTED";
                    case 1 -> "QUESTIONED";
                    case 2 -> "RECHECKED";
                    default -> null;
                };
        if (state == null) return;
        String reason =
                Messages.showInputDialog(project, msg("review.prompt"), states[result], null);
        if (reason == null || reason.isBlank()) return;
        session.work(
                () ->
                        session.store()
                                .save(
                                        item.assess((String) choice.value(), state, reason),
                                        item.revision(),
                                        ""),
                saved -> session.select(saved.analysisId()));
    }

    private void history() {
        var item = review;
        session.work(
                () -> session.store().history(item.analysisId()),
                versions -> {
                    if (review != item) return;
                    var choices =
                            versions.stream()
                                    .map(v -> new Choice<>(msg("revision", v.revision()), v))
                                    .toArray();
                    var selected =
                            JOptionPane.showInputDialog(
                                    this,
                                    msg("history"),
                                    "CodePerch",
                                    JOptionPane.PLAIN_MESSAGE,
                                    null,
                                    choices,
                                    null);
                    if (!(selected instanceof Choice<?> c)) return;
                    var version = (Review) c.value();
                    var text = new StringBuilder();
                    for (var q : version.questions()) {
                        text.append(q.text()).append("\n");
                        for (var f : version.findings())
                            if (q.id().equals(f.questionId()))
                                text.append(findingText(f)).append("\n");
                        text.append("\n");
                    }
                    var output = new JTextArea(text.toString(), 15, 55);
                    output.setEditable(false);
                    JOptionPane.showMessageDialog(
                            this, new JBScrollPane(output), c.title(), JOptionPane.PLAIN_MESSAGE);
                });
    }

    private void importFile() {
        var chooser = new JFileChooser();
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        session.work(
                () -> ReviewFile.read(path),
                incoming -> {
                    var a = incoming.anchors().getFirst();
                    String prompt =
                            msg(
                                    "bind",
                                    a.root(),
                                    a.path(),
                                    a.fromLine(),
                                    a.toLine(),
                                    incoming.revision());
                    if (Messages.showOkCancelDialog(
                                    project,
                                    prompt,
                                    msg("import"),
                                    msg("import"),
                                    msg("cancel"),
                                    null)
                            != Messages.OK) return;
                    session.work(
                            () -> session.store().save(incoming, 0, ""),
                            saved -> session.select(saved.analysisId()));
                });
    }

    private void share(boolean toClient) {
        var item = review;
        var snapshot = new ReviewStore.Snapshot(item, requests);
        var selectedRequest = activeRequest();
        String title = msg(toClient ? "share.ai" : "share");
        var publicQuestions = new java.util.ArrayList<String>();
        for (int i = 0; i < item.questions().size(); i++) {
            String text =
                    Messages.showInputDialog(
                            project,
                            msg("share.question")
                                    + " ("
                                    + (i + 1)
                                    + "/"
                                    + item.questions().size()
                                    + ")",
                            title,
                            null,
                            msg("share.default"),
                            null);
            if (text == null || text.isBlank()) return;
            publicQuestions.add(text);
        }
        var summaries = new java.util.ArrayList<String>();
        for (int i = 0; i < item.findings().size(); i++) {
            String note =
                    Messages.showInputDialog(
                            project,
                            msg("share.finding", i + 1),
                            title,
                            null,
                            msg("share.default.finding"),
                            null);
            if (note == null || note.isBlank()) return;
            summaries.add(note);
        }
        if (toClient) {
            session.work(
                    () -> SharedReviews.Preview.prepare(snapshot, publicQuestions, summaries),
                    preview -> {
                        if (review != item) return;
                        var content = new StringBuilder(preview.json());
                        if (!preview.pending().isEmpty()) {
                            content.append("\n\n").append(msg("request.preview"));
                            for (var pending : preview.pending())
                                content.append("\n")
                                        .append(pending.requestId())
                                        .append(" · ")
                                        .append(pending.questionId());
                        }
                        var fields = new JTextArea(content.toString(), 16, 55);
                        fields.setEditable(false);
                        boolean offerReply =
                                selectedRequest != null
                                        && preview.pending().stream()
                                                .anyMatch(
                                                        r ->
                                                                r.requestId()
                                                                        .equals(
                                                                                selectedRequest
                                                                                        .requestId()));
                        var prompt =
                                new Object[] {
                                    msg("share.ai.scope"),
                                    new JBScrollPane(fields),
                                    offerReply
                                            ? new String[] {
                                                msg("reply.scope"), selectedRequest.requestId()
                                            }
                                            : ""
                                };
                        String[] choices =
                                offerReply
                                        ? new String[] {
                                            msg("share.ai.allow"), msg("reply.allow"), msg("cancel")
                                        }
                                        : new String[] {msg("share.ai.allow"), msg("cancel")};
                        int choice =
                                JOptionPane.showOptionDialog(
                                        this,
                                        prompt,
                                        title,
                                        JOptionPane.DEFAULT_OPTION,
                                        JOptionPane.PLAIN_MESSAGE,
                                        null,
                                        choices,
                                        choices[choices.length - 1]);
                        if (choice == 0 || (offerReply && choice == 1)) {
                            try {
                                session.shared.allow(
                                        preview, choice == 1 ? selectedRequest.requestId() : null);
                                session.requestWaits.changed();
                                buttons();
                            } catch (IOException limit) {
                                Messages.showErrorDialog(
                                        project, msg("error", "LIMIT_EXCEEDED"), title);
                            }
                        }
                    });
            return;
        }
        var safe = item.share(publicQuestions, summaries);
        session.work(
                () -> new String(ReviewFile.encode(safe), StandardCharsets.UTF_8),
                json -> {
                    var preview = new JTextArea(json, 20, 60);
                    preview.setEditable(false);
                    String[] formats = {"JSON", "Markdown", msg("cancel")};
                    int format =
                            JOptionPane.showOptionDialog(
                                    this,
                                    new JBScrollPane(preview),
                                    msg("preview"),
                                    JOptionPane.DEFAULT_OPTION,
                                    JOptionPane.PLAIN_MESSAGE,
                                    null,
                                    formats,
                                    formats[2]);
                    if (format < 0 || format == 2) return;
                    var chooser = new JFileChooser();
                    chooser.setSelectedFile(
                            new java.io.File(
                                    item.analysisId()
                                            + (format == 0 ? ".codeperch-analysis.json" : ".md")));
                    if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
                    var path = chooser.getSelectedFile().toPath();
                    session.work(
                            () ->
                                    Files.writeString(
                                            path,
                                            format == 0 ? json : ReviewMarkdown.render(safe),
                                            StandardOpenOption.CREATE_NEW),
                            saved ->
                                    Messages.showInfoMessage(
                                            project, msg("exported"), "CodePerch"));
                });
    }
}
