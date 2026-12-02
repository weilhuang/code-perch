package org.codeperch.analysis.idea;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReplyBlocksTest {
    private static final String FENCE = "```";

    @Test
    void copiesOriginalCodeAndIndexesTheDisplayedUtf16Text() {
        String one = "    // 回执 🧾\r\n\treturn 1;  \r\n";
        String two = "\n  return 0;\n";
        String prose = "前言\r\n";
        String reply =
                prose
                        + FENCE
                        + "JAVA\r\n"
                        + one
                        + FENCE
                        + "\r\nmore\n  "
                        + FENCE
                        + "java\n"
                        + two
                        + FENCE
                        + "\nend";
        var display = new StringBuilder("标题\n");
        var blocks = new ArrayList<ReplyBlocks.Block>();
        assertFalse(ReplyBlocks.append(display, blocks, reply, n -> "Java " + n));
        assertEquals(
                "标题\n" + prose + "Java 1\n" + one + "more\nJava 2\n" + two + "end",
                display.toString());
        assertEquals(List.of(one, two), blocks.stream().map(ReplyBlocks.Block::raw).toList());
        for (var block : blocks)
            assertEquals(
                    block.raw(),
                    display.substring(block.start(), block.start() + block.raw().length()));
    }

    @Test
    void preservesUnknownNestedEmptyAndUnclosedFencesAsText() {
        for (String text :
                List.of(
                        FENCE + "js\n" + FENCE + "java\nreturn 1;\n" + FENCE,
                        FENCE + "java\r\n",
                        FENCE + "java\n" + FENCE,
                        "<html>\n\nend",
                        "    " + FENCE + "java\nreturn;\n" + FENCE,
                        "````java\n" + FENCE + "\nno wider close",
                        "中".repeat(4096))) {
            var display = new StringBuilder();
            var blocks = new ArrayList<ReplyBlocks.Block>();
            assertFalse(ReplyBlocks.append(display, blocks, text, Integer::toString));
            assertEquals(text, display.toString());
            assertTrue(blocks.isEmpty());
        }
    }

    @Test
    void preservesOverflowAcrossFindingsAndSkipsShorterClosingFences() {
        String piece = "  ````java\n```\nreturn;\n   `````  \n";
        var display = new StringBuilder();
        var blocks = new ArrayList<ReplyBlocks.Block>();
        assertFalse(ReplyBlocks.append(display, blocks, piece.repeat(31), Integer::toString));
        assertTrue(ReplyBlocks.append(display, blocks, piece.repeat(3), Integer::toString));
        assertEquals(32, blocks.size());
        assertEquals("```\nreturn;\n", blocks.getLast().raw());
        assertTrue(display.toString().endsWith(piece.repeat(2)));
    }
}
