package ch.admin.bit.jeap.context.domain.ingest.structure;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;

import java.util.ArrayList;
import java.util.List;

/**
 * CSS and SCSS by top-level rule: every rule ({@code .order-list { ... }}) or at-rule block ({@code @media ...}) is a
 * section named after its selector, so a search for a class name finds the rule that styles it.
 */
public class CssChunker implements ContentChunker {

    private static final int MAX_SELECTOR_LENGTH = 120;

    @Override
    public String strategy() {
        return "css";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return "css".equals(fileClass.language()) || "scss".equals(fileClass.language());
    }

    @Override
    public List<Section> sections(String text, List<String> lines) {
        List<Section> sections = new ArrayList<>();
        int line = 1;
        int statementLine = -1;
        StringBuilder selector = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            char next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
            if (c == '\n') {
                line++;
                if (!selector.isEmpty()) {
                    selector.append(' ');
                }
            } else if (c == '/' && next == '*') {
                int end = text.indexOf("*/", i + 2);
                if (end < 0) {
                    throw new IllegalArgumentException("unterminated comment");
                }
                line += (int) text.substring(i, end).chars().filter(ch -> ch == '\n').count();
                i = end + 1;
            } else if (c == ';') {
                statementLine = -1;
                selector.setLength(0);
            } else if (c == '{') {
                int start = statementLine < 0 ? line : statementLine;
                int end = BraceScanner.closingLine(text, i, line, false);
                String name = selector.toString().trim().replaceAll("\\s+", " ");
                if (name.length() > MAX_SELECTOR_LENGTH) {
                    name = name.substring(0, MAX_SELECTOR_LENGTH);
                }
                sections.add(new Section(start, end, name, name, name.startsWith("@") ? "at-rule" : "rule"));
                i = skipTo(text, i, end - line);
                line = end;
                statementLine = -1;
                selector.setLength(0);
            } else if (c == '}') {
                throw new IllegalArgumentException("unbalanced braces at line " + line);
            } else if (Character.isWhitespace(c)) {
                if (!selector.isEmpty()) {
                    selector.append(' ');
                }
            } else {
                if (statementLine < 0) {
                    statementLine = line;
                }
                selector.append(c);
            }
        }
        return sections;
    }

    /** The offset of the closing brace of the block opened at {@code open}, {@code lines} lines further on. */
    private static int skipTo(String text, int open, int lines) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                i = end < 0 ? text.length() : end + 1;
            } else if (c == '"' || c == '\'') {
                int end = text.indexOf(c, i + 1);
                i = end < 0 ? text.length() : end;
            } else if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return text.length();
    }
}
