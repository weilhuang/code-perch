package org.codeperch.analysis.idea;

import java.util.function.BooleanSupplier;
import javax.swing.JComponent;
import org.codeperch.analysis.core.Review;
import org.codeperch.analysis.core.SourceAnchor;

/** 审查面板仅在项目提供 Java 服务时使用这些导航能力。 */
interface JavaReviewNavigation {
    String resolve(SourceAnchor source);

    void showCalls(
            AnalysisSession session,
            Review.Anchor anchor,
            JComponent owner,
            BooleanSupplier current);
}
