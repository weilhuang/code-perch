package org.codeperch.analysis.idea;

import java.io.IOException;
import java.util.List;
import org.codeperch.analysis.core.FixtureOrderReader;

/** 选中的夹具数据源只保留本次项目会话内的 ID。 */
interface FixtureDatabaseAccess {
    record Source(String id, String name) {
        @Override
        public String toString() {
            return name + " · " + id;
        }
    }

    List<Source> sources() throws IOException;

    FixtureOrderReader.Observation read(Source source, int order, FixtureOrderReader.Column column)
            throws IOException;

    void open(Source source);
}
