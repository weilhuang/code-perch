package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.options.ConfigurableWithId;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.ActionLink;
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
    private final SavedReviewPicker entries;
    private final ReviewReader detail;
    private final SelectionDeclaration declaration;
    private final CitationDetails citations;
    private final ReviewWorkspace workspace;
    private final ActionLink source = new ActionLink(msg("open.source"));
    private final ActionLink revisions = new ActionLink();
    private final ActionLink latest = new ActionLink(msg("reviews.latest"));
    private Review savedVersion;
    private Review.Anchor savedAnchor;
    private final ReviewCopy copy = new ReviewCopy();
    private final SavedSourceStatus location = new SavedSourceStatus();
    private final ActionLink actions = new ActionLink(msg("review.actions"));
    private final JPopupMenu menu = new JPopupMenu();
    private Review review;
    private final Timer leaseExpiry =
            new Timer(
                    1,
                    e -> {
                        if (review != null && savedVersion == null && isShowing()) render();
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
        entries = new SavedReviewPicker(session, this::selectFromList, this::openSelection);
        declaration = new SelectionDeclaration(project);
        detail = new ReviewReader(project);
        source.setIcon(AllIcons.Actions.EditSource, false);
        source.addActionListener(e -> navigate());
        revisions.setIcon(AllIcons.General.History, false);
        revisions.setToolTipText(msg("history"));
        revisions.addActionListener(e -> history());
        latest.addActionListener(e -> loadSelection());
        actions.setDropDownLinkIcon();
        actions.addActionListener(e -> showActions());
        var tools = new JPanel(new BorderLayout());
        var lead =
                new JPanel(
                        new com.intellij.util.ui.WrapLayout(FlowLayout.LEADING, 0, JBUI.scale(4)));
        lead.add(source);
        revisions.setBorder(JBUI.Borders.emptyLeft(12));
        lead.add(revisions);
        var trailing = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(4), 0));
        trailing.add(copy);
        trailing.add(actions);
        tools.add(lead, BorderLayout.CENTER);
        tools.add(trailing, BorderLayout.LINE_END);
        var header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        for (var control : List.of(tools, latest, declaration, location)) {
            control.setAlignmentX(LEFT_ALIGNMENT);
            header.add(control);
        }
        header.setBorder(JBUI.Borders.emptyBottom(5));
        citations = new CitationDetails(() -> render(true), this::openCitation);
        workspace =
                new ReviewWorkspace(
                        entries,
                        detail,
                        header,
                        citations,
                        () -> AnalyzeSelection.start(project, this),
                        this::importFile,
                        this::retryRead,
                        this::settings);
        add(workspace);
        DumbAwareAction.create(e -> navigate())
                .registerCustomShortcutSet(CommonShortcuts.getEditSource(), detail);
        buttons();
    }

    private void selectFromList() {
        activeQuestion = null;
        loadSelection();
    }

    private void openSelection() {
        workspace.openSelection();
    }

    private void retryRead() {
        if (entries.selectedId() == null) reload(null);
        else loadSelection();
    }

    JComponent readingFocus() {
        return workspace.focusTarget();
    }

    void addIfMissing(String id) {
        entries.addId(id);
    }

    void reload(String id) {
        long ticket = ++generation;
        if (id != null) workspace.showSelected();
        workspace.loading(entries.selectedId() != null);
        session.work(
                () -> session.store().ids(),
                ids -> {
                    if (ticket != generation) return;
                    entries.replaceIds(ids, id);
                    if (ids.size() == 1) workspace.showSelected();
                    loadSelection();
                },
                error -> {
                    if (ticket == generation) workspace.failed(error);
                });
    }

    private record Loaded(ReviewStore.Snapshot snapshot, String excerpt) {}

    private void loadSelection() {
        long ticket = ++generation;
        String id = entries.selectedId();
        review = null;
        leaseExpiry.stop();
        savedVersion = null;
        savedAnchor = null;
        declaration.clear();
        location.clear();
        copy.updateContent("", List.of());
        citations.clear();
        selectedText = "";
        buttons();
        if (id == null) {
            workspace.empty();
            return;
        }
        workspace.loading(true);
        session.work(
                () -> {
                    var store = session.store();
                    return new Loaded(store.snapshot(id), store.excerpt(id));
                },
                loaded -> {
                    if (ticket != generation) return;
                    review = loaded.snapshot.review();
                    entries.showQuestion(review);
                    requests = loaded.snapshot.requests();
                    selectedText = loaded.excerpt;
                    if (review.questions().stream().noneMatch(q -> q.id().equals(activeQuestion)))
                        activeQuestion = review.rootQuestionId();
                    render();
                    workspace.ready();
                },
                error -> {
                    if (ticket == generation) workspace.failed(error);
                });
    }

    AnalysisSession.QuestionTarget target() {
        return review == null || savedVersion != null
                ? null
                : new AnalysisSession.QuestionTarget(review, activeQuestion);
    }

    void showFollowUp(Review saved) {
        activeQuestion = saved.questions().getLast().id();
        session.select(saved.analysisId());
    }

    void refreshIfSelected(String id) {
        if (savedVersion == null && id.equals(entries.selectedId())) loadSelection();
    }

    @Override
    public void removeNotify() {
        leaseExpiry.stop();
        super.removeNotify();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (review != null
                && savedVersion == null
                && activeRequest() != null
                && activeRequest().state() == ReviewStore.RequestState.CLAIMED) render();
    }

    private void render() {
        render(false);
    }

    private void render(boolean revealEvidence) {
        leaseExpiry.stop();
        var anchor = review.anchorFor(activeQuestion);
        declaration.showFor(review.analysisId(), anchor);
        location.check(project, session, review.analysisId(), anchor, revealEvidence);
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
                        .append(anchor.toLine());
        int codeStart = -1;
        if (hasExcerpt()) {
            body.append("\n\n");
            codeStart = body.length();
            body.append(selectedText);
        }
        body.append("\n\n").append(msg("revision", review.revision()));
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
        var blocks = new java.util.ArrayList<ReplyBlocks.Block>();
        boolean limited = false;
        for (var f : review.findings()) {
            if (f.questionId().equals(activeQuestion)) {
                body.append("\n\n");
                limited |= appendFinding(body, blocks, review, f);
            }
        }
        if (limited) body.append("\n\n").append(msg("reply.limit", ReplyBlocks.MAX_BLOCKS));
        body.append("\n\n")
                .append(msg("source.basis", anchor.contentBasis()))
                .append(" · SHA-256 ")
                .append(anchor.sha256());
        copy.updateContent(hasExcerpt() ? selectedText : "", blocks);
        int evidenceStart = body.length();
        citations.update(review, activeQuestion, body);
        detail.display(
                body.toString(),
                codeStart,
                anchor.path().endsWith(".java") && codeStart >= 0 ? selectedText : "",
                blocks,
                revealEvidence && body.length() > evidenceStart ? evidenceStart + 2 : 0);
        buttons();
    }

    private boolean appendFinding(
            StringBuilder body, List<ReplyBlocks.Block> blocks, Review version, Review.Finding f) {
        body.append(findingHeader(version, f)).append('\n');
        boolean limited = ReplyBlocks.append(body, blocks, f.text(), n -> msg("reply.block", n));
        if (f.reviewReason() != null)
            body.append('\n').append(msg("review.reason", f.reviewReason()));
        return limited;
    }

    private String findingHeader(Review version, Review.Finding f) {
        String assessment = f.reviewState() == null ? "" : " · " + msg("review." + f.reviewState());
        // 评价保留原发现作者，原因是用户自己的记录。
        var origin = f;
        while (origin.supersedes() != null) {
            String previous = origin.supersedes();
            origin =
                    version.findings().stream()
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
                + String.join(", ", f.evidenceIds());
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

    private boolean hasExcerpt() {
        return review != null
                && !selectedText.isEmpty()
                && review.anchorFor(activeQuestion)
                        .id()
                        .equals(review.anchorFor(review.rootQuestionId()).id());
    }

    private void buttons() {
        menu.setVisible(false);
        source.setEnabled(review != null);
        boolean historical = savedVersion != null;
        latest.setVisible(historical);
        actions.setVisible(!historical);
        revisions.setVisible(review != null && review.revision() > 1);
        if (review != null) {
            revisions.setText(
                    msg("revision", historical ? savedVersion.revision() : review.revision()));
            source.setToolTipText(
                    (historical ? savedAnchor : review.anchorFor(activeQuestion)).path());
        }
        copy.setVisible(copy.isEnabled());
    }

    private void showActions() {
        menu.removeAll();
        if (review != null) {
            reviewActions();
            menu.addSeparator();
        }
        button("settings.language", this::settings);
        actions.requestFocusInWindow();
        menu.show(actions, actions.getWidth() - menu.getPreferredSize().width, actions.getHeight());
        MenuSelectionManager.defaultManager()
                .setSelectedPath(new MenuElement[] {menu, (JMenuItem) menu.getComponent(0)});
    }

    private void settings() {
        ShowSettingsUtil.getInstance()
                .showSettingsDialog(
                        project,
                        page ->
                                page instanceof ConfigurableWithId item
                                        && LanguageConfigurable.ID.equals(item.getId()),
                        null);
    }

    private void reviewActions() {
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
        boolean enqueue = request == null || request.state() == ReviewStore.RequestState.CANCELLED;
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
        button("import", this::importFile);
    }

    private void button(String key, Runnable action) {
        var item = new JMenuItem(msg(key));
        item.addActionListener(event -> action.run());
        menu.add(item);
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
        if (review != null)
            navigate(savedVersion == null ? review.anchorFor(activeQuestion) : savedAnchor);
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
        var version = savedVersion;
        java.util.function.BooleanSupplier current =
                () -> review == item && version == savedVersion && question.equals(activeQuestion);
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
                            SourceNavigation.openRange(project, frozen, a);
                        }
                    });
            return;
        }
        navigateLive(a, current);
    }

    private void navigateLive(Review.Anchor anchor, java.util.function.BooleanSupplier current) {
        SourceNavigation.verify(
                project,
                session,
                anchor,
                current,
                file -> {
                    location.showResult(anchor, null);
                    SourceNavigation.openRange(project, file, anchor);
                },
                error -> {
                    location.showResult(anchor, error);
                    SourceNavigation.showUnavailable(project, error);
                });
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
                        .map(
                                f ->
                                        new Choice<>(
                                                (findingHeader(item, f)
                                                                + "\n"
                                                                + f.text()
                                                                + (f.reviewReason() == null
                                                                        ? ""
                                                                        : "\n"
                                                                                + msg(
                                                                                        "review.reason",
                                                                                        f
                                                                                                .reviewReason())))
                                                        .replace('\n', ' '),
                                                f.id()))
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
        var current = savedVersion;
        session.work(
                () -> session.store().history(item.analysisId()),
                versions -> {
                    if (review != item || savedVersion != current) return;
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
                    if (!(selected instanceof Choice<?> c)
                            || review != item
                            || savedVersion != current) return;
                    var version = (Review) c.value();
                    if (version.revision() == versions.getFirst().revision()) loadSelection();
                    else showSavedRevision(version);
                },
                error -> {
                    if (review != item || savedVersion != current) return;
                    Messages.showErrorDialog(
                            project, msg("reviews.history.error", error), msg("history"));
                });
    }

    private void showSavedRevision(Review version) {
        var question =
                version.questions().stream()
                        .filter(q -> q.id().equals(activeQuestion))
                        .findFirst()
                        .orElse(version.questions().getFirst());
        leaseExpiry.stop();
        savedVersion = version;
        savedAnchor = version.anchorFor(question.id());
        declaration.clear();
        location.check(project, session, version.analysisId(), savedAnchor, true);
        citations.clear();
        var text = new StringBuilder(msg("history.saved", version.revision()));
        var blocks = new java.util.ArrayList<ReplyBlocks.Block>();
        boolean limited = false;
        for (var q : version.questions()) {
            var anchor = version.anchorFor(q.id());
            text.append("\n\n")
                    .append(q.text())
                    .append("\n")
                    .append(anchor.path())
                    .append(" · ")
                    .append(anchor.fromLine())
                    .append("–")
                    .append(anchor.toLine());
            for (var f : version.findings()) {
                if (q.id().equals(f.questionId())) {
                    text.append("\n\n");
                    limited |= appendFinding(text, blocks, version, f);
                }
            }
            text.append("\n\nSHA-256 ").append(anchor.sha256());
        }
        if (limited) text.append("\n").append(msg("reply.limit", ReplyBlocks.MAX_BLOCKS));
        detail.display(text.toString(), -1, "", blocks, 0);
        copy.updateContent("", blocks);
        buttons();
        detail.getFocusTarget().requestFocusInWindow();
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
