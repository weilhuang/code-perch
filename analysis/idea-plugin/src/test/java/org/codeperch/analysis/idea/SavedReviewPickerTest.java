package org.codeperch.analysis.idea;

import static org.junit.jupiter.api.Assertions.*;

import org.codeperch.analysis.core.Review;
import org.codeperch.analysis.core.SourceAnchor;
import org.junit.jupiter.api.Test;

class SavedReviewPickerTest {
    @Test
    void usesTheRootQuestionWhenReadingAFollowUpAndPreservesItsText() {
        String prompt = "  <html>回执\r\n  retry\torder  ";
        var anchor = new SourceAnchor("src/demo/Receipt.java", "0".repeat(64), 4, 5);
        var review = Review.create(anchor, prompt).follow("q1", "Another question");
        var label = SavedReviewPicker.Summary.from(review);
        assertEquals("<html>回执 retry order", label.question());
        assertEquals("src/demo/Receipt.java:4–5", label.location());
        assertEquals("Receipt.java:4–5", label.shortLocation());
        assertEquals(prompt, review.questions().getFirst().text());
    }

    @Test
    void keepsSupplementaryCharactersWholeAtTheDisplayLimit() {
        var anchor = new SourceAnchor("Receipt.java", "1".repeat(64), 3, 3);
        String prefix = "收".repeat(95) + "📦";
        var review = Review.create(anchor, prefix + "a");
        assertEquals(prefix + "…", SavedReviewPicker.Summary.from(review).question());
        assertEquals("Receipt.java:3", SavedReviewPicker.Summary.from(review).location());
    }
}
