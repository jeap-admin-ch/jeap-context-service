package ch.admin.bit.jeap.context.domain.ingest.structure;

/**
 * Finds where a block in braces ends, skipping strings and comments - what HCL and CSS need to find their blocks.
 */
final class BraceScanner {

    private BraceScanner() {
    }

    /**
     * The line (1-based) on which the brace block opened at or after {@code fromOffset} closes.
     *
     * @param hashComments whether {@code #} starts a line comment (HCL), in addition to {@code //} and block comments
     * @throws IllegalArgumentException if the block does not close
     */
    static int closingLine(String text, int fromOffset, int fromLine, boolean hashComments) {
        int depth = 0;
        int line = fromLine;
        boolean opened = false;
        for (int i = fromOffset; i < text.length(); i++) {
            char c = text.charAt(i);
            char next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
            if (c == '\n') {
                line++;
            } else if (c == '"' || c == '\'') {
                i = skipString(text, i, c);
            } else if ((c == '/' && next == '/') || (hashComments && c == '#')) {
                while (i + 1 < text.length() && text.charAt(i + 1) != '\n') {
                    i++;
                }
            } else if (c == '/' && next == '*') {
                int end = text.indexOf("*/", i + 2);
                if (end < 0) {
                    throw new IllegalArgumentException("unterminated comment");
                }
                line += count(text, i, end);
                i = end + 1;
            } else if (c == '{') {
                depth++;
                opened = true;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && opened) {
                    return line;
                }
                if (depth < 0) {
                    throw new IllegalArgumentException("unbalanced braces at line " + line);
                }
            }
        }
        throw new IllegalArgumentException("block opened at line " + fromLine + " does not close");
    }

    private static int skipString(String text, int start, char quote) {
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == quote || c == '\n') {
                return c == '\n' ? i - 1 : i;
            }
        }
        return text.length() - 1;
    }

    private static int count(String text, int from, int to) {
        int lines = 0;
        for (int i = from; i < to; i++) {
            if (text.charAt(i) == '\n') {
                lines++;
            }
        }
        return lines;
    }

    /** The offset of the first character of a 1-based line. */
    static int offsetOfLine(String text, int line) {
        int offset = 0;
        for (int current = 1; current < line; current++) {
            offset = text.indexOf('\n', offset) + 1;
            if (offset == 0) {
                return text.length();
            }
        }
        return offset;
    }
}
