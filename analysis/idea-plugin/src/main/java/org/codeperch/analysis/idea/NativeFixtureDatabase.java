package org.codeperch.analysis.idea;

import com.intellij.database.dataSource.LocalDataSource;
import com.intellij.database.dataSource.LocalDataSourceManager;
import com.intellij.database.psi.DbPsiFacade;
import com.intellij.database.view.DatabaseView;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.codeperch.analysis.core.FixtureOrderReader;
import org.sqlite.JDBC;

public final class NativeFixtureDatabase implements FixtureDatabaseAccess {
    private final Project project;

    public NativeFixtureDatabase(Project project) {
        this.project = project;
    }

    private Path root() throws IOException {
        if (project.getBasePath() == null) throw new IOException("MISSING_FIXTURE");
        return Path.of(project.getBasePath());
    }

    // 仅接受夹具保留名称与固定的本机只读 URL。其他数据源的连接字段无需读取。
    private static boolean matches(LocalDataSource source, String url) {
        return "CodePerch training".equals(source.getName())
                && "org.sqlite.JDBC".equals(source.getDriverClass())
                && url.equals(source.getUrl());
    }

    @Override
    public List<Source> sources() throws IOException {
        String expected = FixtureOrderReader.readOnlyUrl(root());
        return ReadAction.compute(
                () ->
                        LocalDataSourceManager.getInstance(project).getDataSources().stream()
                                .filter(item -> matches(item, expected))
                                .map(item -> new Source(item.getUniqueId(), item.getName()))
                                .toList());
    }

    @Override
    public FixtureOrderReader.Observation read(
            Source source, int order, FixtureOrderReader.Column column) throws IOException {
        if (!sources().contains(source)) throw new IOException("MISSING_BINDING");
        return FixtureOrderReader.read(root(), new JDBC(), "training", order, column);
    }

    @Override
    public void open(Source source) {
        var session = project.getService(AnalysisSession.class);
        session.work(
                () -> FixtureOrderReader.readOnlyUrl(root()),
                expected -> {
                    var entry = DbPsiFacade.getInstance(project).findDataSource(source.id());
                    if (entry == null
                            || !(entry.getDelegate() instanceof LocalDataSource actual)
                            || !matches(actual, expected)) {
                        Messages.showInfoMessage(
                                project,
                                AnalysisWindow.msg("database.MISSING_BINDING"),
                                AnalysisWindow.msg("database.tab"));
                        return;
                    }
                    DatabaseView.select(entry, true);
                });
    }
}
