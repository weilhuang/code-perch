package org.codeperch.analysis.idea;

import java.util.List;
import java.util.function.IntFunction;

/** 只识别完整的 Java 围栏。编辑器可以软换行，剪贴板始终取自保存的回复。 */
final class ReplyBlocks {
    static final int MAX_BLOCKS = 32;

    record Block(int start, String raw) {}

    static boolean append(
            StringBuilder body, List<Block> blocks, String reply, IntFunction<String> label) {
        int copied = 0, opening = -1, code = 0, fence = 0;
        boolean java = false, limited = false;
        for (int line = 0; line < reply.length(); ) {
            int end = line;
            while (end < reply.length() && reply.charAt(end) != '\r' && reply.charAt(end) != '\n')
                end++;
            int next = end;
            if (next < reply.length() && reply.charAt(next) == '\r') next++;
            if (next < reply.length() && reply.charAt(next) == '\n') next++;
            int first = line;
            while (first < end && first - line < 3 && reply.charAt(first) == ' ') first++;
            int info = first;
            while (info < end && reply.charAt(info) == '`') info++;
            int width = info - first;
            if (width >= 3) {
                String tag = reply.substring(info, end).strip();
                if (opening < 0 && !tag.contains("`")) {
                    opening = line;
                    code = next;
                    fence = width;
                    java = tag.equalsIgnoreCase("java");
                } else if (opening >= 0 && width >= fence && tag.isEmpty()) {
                    if (java && code < line) {
                        if (blocks.size() < MAX_BLOCKS) {
                            body.append(reply, copied, opening)
                                    .append(label.apply(blocks.size() + 1))
                                    .append('\n');
                            String raw = reply.substring(code, line);
                            blocks.add(new Block(body.length(), raw));
                            body.append(raw);
                            copied = next;
                        } else limited = true;
                    }
                    opening = -1;
                }
            }
            line = next;
        }
        body.append(reply, copied, reply.length());
        return limited;
    }

    private ReplyBlocks() {}
}
