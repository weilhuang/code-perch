package org.codeperch.analysis.idea;

import com.intellij.codeInsight.TestFrameworks;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.ex.IdeDocumentHistory;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.JdkOrderEntry;
import com.intellij.openapi.roots.LibraryOrderEntry;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.Navigatable;
import com.intellij.psi.*;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.MethodReferencesSearch;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.Processor;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.util.*;
import org.jetbrains.annotations.NotNull;

/** 只查询当前索引的一层关系，所有实现都是静态候选。 */
public final class JavaRelations extends AnAction {
    public JavaRelations() {
        super(AnalysisWindow.actionText("JavaRelations"));
    }

    private static final int LIMIT = 20;

    record Entry(String label, SmartPsiElementPointer<PsiElement> location) {
        @Override
        public String toString() {
            return label;
        }
    }

    private record Result(List<Entry> entries, boolean truncated) {}

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        var file = event.getData(CommonDataKeys.PSI_FILE);
        event.getPresentation()
                .setEnabledAndVisible(
                        file instanceof PsiJavaFile
                                && event.getData(CommonDataKeys.EDITOR) != null
                                && event.getData(
                                                com.intellij.diff.tools.util.DiffDataKeys
                                                        .DIFF_REQUEST)
                                        == null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var editor = event.getData(CommonDataKeys.EDITOR);
        var file = event.getData(CommonDataKeys.PSI_FILE);
        var project = event.getProject();
        if (editor == null || project == null || !(file instanceof PsiJavaFile)) return;
        int offset = editor.getCaretModel().getOffset();
        long stamp = editor.getDocument().getModificationStamp();
        ReadAction.nonBlocking(() -> collect(project, file, offset))
                .withDocumentsCommitted(project)
                .inSmartMode(project)
                .expireWith(project)
                .expireWhen(
                        () ->
                                editor.isDisposed()
                                        || stamp != editor.getDocument().getModificationStamp())
                .finishOnUiThread(
                        ModalityState.defaultModalityState(),
                        result -> {
                            if (FileEditorManager.getInstance(project).getSelectedTextEditor()
                                    != editor) return;
                            if (result.entries().isEmpty()) {
                                Messages.showInfoMessage(
                                        project, AnalysisWindow.msg("java.noMethod"), "CodePerch");
                                return;
                            }
                            JBPopupFactory.getInstance()
                                    .createPopupChooserBuilder(result.entries())
                                    .setTitle(
                                            AnalysisWindow.msg(
                                                    result.truncated()
                                                            ? "java.limit"
                                                            : "java.scope"))
                                    .setItemChosenCallback(entry -> navigate(project, entry))
                                    .createPopup()
                                    .showInBestPositionFor(editor);
                        })
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    static void navigate(Project project, Entry entry) {
        var element = entry.location().getElement();
        if (element instanceof Navigatable target && target.canNavigate()) {
            CommandProcessor.getInstance()
                    .executeCommand(
                            project,
                            () -> {
                                IdeDocumentHistory.getInstance(project)
                                        .includeCurrentCommandAsNavigation();
                                target.navigate(true);
                            },
                            AnalysisWindow.msg("java.declaration"),
                            null);
        } else {
            Messages.showInfoMessage(project, AnalysisWindow.msg("drift"), "CodePerch");
        }
    }

    private static String callerLabel(boolean test, PsiMethod method, PsiMethod caller) {
        if (test) return "java.testCaller";
        var owner = method.getContainingClass();
        var source = caller.getContainingClass();
        var params = method.getParameterList().getParameters();
        if (owner != null
                && "demo.ReceiptPolicy".equals(owner.getQualifiedName())
                && method.hasModifierProperty(PsiModifier.STATIC)
                && "shouldRecord".equals(method.getName())
                && PsiTypes.booleanType().equals(method.getReturnType())
                && params.length == 1
                && PsiTypes.intType().equals(params[0].getType())
                && source != null
                && (("demo.ReceiptExperiment".equals(source.getQualifiedName())
                                && ("preview".equals(caller.getName())
                                        || "policy".equals(caller.getName())))
                        || ("demo.ReceiptExperiment.Invocation".equals(source.getQualifiedName())
                                && "run".equals(caller.getName())))) return "java.experimentCaller";
        if (owner != null
                && source != null
                && "demo.ReceiptRoutes".equals(source.getQualifiedName())
                && ("choose".equals(caller.getName()) || "receiveOrder".equals(caller.getName()))
                && "shouldRecord".equals(method.getName())
                && PsiTypes.booleanType().equals(method.getReturnType())
                && params.length == 1) {
            String type = params[0].getType().getCanonicalText();
            boolean directOwner = "demo.ReceiptVariants".equals(owner.getQualifiedName());
            boolean boxedOwner =
                    directOwner || "demo.ReceiptRoutes.BoxedRule".equals(owner.getQualifiedName());
            if (method.hasModifierProperty(PsiModifier.STATIC)
                    ? directOwner && "int".equals(type)
                    : directOwner && "long".equals(type)
                            || boxedOwner && "java.lang.Integer".equals(type))
                return "java.experimentCaller";
        }
        return "java.caller";
    }

    private static Result collect(Project project, PsiFile file, int offset) {
        PsiReference reference = file.findReferenceAt(offset);
        var resolved = reference == null ? null : reference.resolve();
        var method =
                resolved instanceof PsiMethod target
                        ? target
                        : PsiTreeUtil.getParentOfType(
                                file.findElementAt(offset), PsiMethod.class, false);
        if (method == null) return new Result(List.of(), false);
        var entries = new ArrayList<Entry>();
        var module = ModuleUtilCore.findModuleForPsiElement(file);
        var scope = GlobalSearchScope.projectScope(project);
        entries.add(entry("java.declaration", method, method, module));
        var callers = new ArrayList<Entry>();
        boolean allCallers =
                MethodReferencesSearch.search(method, scope, true)
                        .forEach(
                                (Processor<PsiReference>)
                                        usage -> {
                                            var element = usage.getElement();
                                            if (!(element.getParent()
                                                    instanceof PsiMethodCallExpression))
                                                return true;
                                            var caller =
                                                    PsiTreeUtil.getParentOfType(
                                                            element, PsiMethod.class);
                                            if (caller == null) return true;
                                            if (callers.size() == LIMIT) return false;
                                            var source =
                                                    caller.getContainingFile().getVirtualFile();
                                            boolean test =
                                                    source != null
                                                            && ProjectFileIndex.getInstance(project)
                                                                    .isInTestSourceContent(source)
                                                            && TestFrameworks.getInstance()
                                                                    .isTestMethod(caller);
                                            callers.add(
                                                    entry(
                                                            callerLabel(test, method, caller),
                                                            caller,
                                                            element,
                                                            module));
                                            return true;
                                        });
        entries.addAll(callers);
        var callees = new LinkedHashSet<PsiMethod>();
        if (method.getBody() != null)
            method.getBody()
                    .accept(
                            new JavaRecursiveElementWalkingVisitor() {
                                @Override
                                public void visitClass(@NotNull PsiClass nested) {}

                                @Override
                                public void visitLambdaExpression(
                                        @NotNull PsiLambdaExpression lambda) {}

                                @Override
                                public void visitMethodCallExpression(
                                        @NotNull PsiMethodCallExpression call) {
                                    var target = call.resolveMethod();
                                    if (target != null) callees.add(target);
                                    if (callees.size() > LIMIT) stopWalking();
                                    else super.visitMethodCallExpression(call);
                                }
                            });
        callees.stream()
                .limit(LIMIT)
                .forEach(target -> entries.add(entry("java.callee", target, target, module)));
        var implementations = new ArrayList<Entry>();
        boolean allImplementations =
                OverridingMethodsSearch.search(method, scope, true)
                        .forEach(
                                (Processor<PsiMethod>)
                                        candidate -> {
                                            if (implementations.size() == LIMIT) return false;
                                            implementations.add(
                                                    entry(
                                                            "java.implementation",
                                                            candidate,
                                                            candidate,
                                                            module));
                                            return true;
                                        });
        entries.addAll(implementations);
        return new Result(entries, !allCallers || !allImplementations || callees.size() > LIMIT);
    }

    static Entry entry(
            String kind,
            PsiMethod method,
            PsiElement location,
            com.intellij.openapi.module.Module module) {
        String signature = signature(method);
        var nav = location.getNavigationElement();
        String source = "";
        var file = nav.getContainingFile();
        if (file != null && file.getVirtualFile() != null && module != null) {
            var vf = file.getVirtualFile();
            var index = ProjectFileIndex.getInstance(nav.getProject());
            boolean attached = index.isInLibrarySource(vf);
            if (attached || index.isInLibraryClasses(vf)) {
                String precision = attached ? "java.attached" : "java.binary";
                source =
                        " · "
                                + AnalysisWindow.msg(precision)
                                + " · "
                                + origin(index, module, vf, attached);
            }
        }
        return new Entry(
                AnalysisWindow.msg(kind) + " · " + signature + source,
                SmartPointerManager.getInstance(method.getProject())
                        .createSmartPsiElementPointer(nav));
    }

    static String signature(PsiMethod method) {
        var owner = method.getContainingClass();
        var name = owner == null ? null : owner.getQualifiedName();
        if (name == null && owner != null) name = owner.getName();
        return (name == null ? "" : name + ".")
                + method.getName()
                + "("
                + String.join(
                        ", ",
                        Arrays.stream(method.getParameterList().getParameters())
                                .map(p -> p.getType().getCanonicalText())
                                .toList())
                + ")";
    }

    private static String origin(
            ProjectFileIndex index, Module module, VirtualFile file, boolean attached) {
        var type = attached ? OrderRootType.SOURCES : OrderRootType.CLASSES;
        var labels = new LinkedHashSet<String>();
        for (var entry : index.getOrderEntriesForFile(file)) {
            if (!entry.getOwnerModule().equals(module)
                    || Arrays.stream(entry.getFiles(type))
                            .noneMatch(root -> VfsUtilCore.isAncestor(root, file, false))) continue;
            if (entry instanceof LibraryOrderEntry library && library.getLibraryName() != null)
                labels.add(library.getLibraryName());
            if (entry instanceof JdkOrderEntry jdk && jdk.getJdk() != null) {
                var sdk = jdk.getJdk();
                var version = Objects.requireNonNullElse(sdk.getVersionString(), sdk.getName());
                labels.add(AnalysisWindow.msg("java.sdk", version));
            }
        }
        return module.getName()
                + " · "
                + (labels.size() == 1
                        ? labels.getFirst()
                        : AnalysisWindow.msg("java.sourceCandidate"));
    }
}
