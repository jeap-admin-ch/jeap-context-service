package ch.admin.bit.jeap.context.domain.ingest.structure;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;

import java.util.ArrayList;
import java.util.List;

/**
 * JSON by top-level member: every key of the top-level object (or every element of a top-level array) is a section,
 * with the key as path. Scans the text instead of parsing it into objects, so the line of every key is known; a file
 * whose brackets do not balance is not JSON and is chunked generically.
 */
public class JsonChunker implements ContentChunker {

    @Override
    public String strategy() {
        return "json";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return "json".equals(fileClass.fileType());
    }

    @Override
    public List<Section> sections(String text, List<String> lines) {
        record Member(int line, String name) {
        }
        List<Member> members = new ArrayList<>();
        int depth = 0;
        int line = 1;
        int closingLine = -1;
        boolean topLevelArray = false;
        int arrayIndex = 0;
        boolean expectElement = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                line++;
                continue;
            }
            if (Character.isWhitespace(c)) {
                continue;
            }
            if (depth == 1 && topLevelArray && expectElement && c != ']') {
                members.add(new Member(line, "[" + arrayIndex++ + "]"));
                expectElement = false;
            }
            if (c == '"') {
                int end = endOfString(text, i);
                if (depth == 1 && !topLevelArray && isKey(text, end + 1)) {
                    members.add(new Member(line, text.substring(i + 1, end)));
                }
                i = end;
            } else if (c == '{' || c == '[') {
                if (depth == 0) {
                    topLevelArray = c == '[';
                    expectElement = topLevelArray;
                }
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth < 0) {
                    throw new IllegalArgumentException("unbalanced brackets at line " + line);
                }
                if (depth == 0) {
                    closingLine = line;
                }
            } else if (c == ',' && depth == 1 && topLevelArray) {
                expectElement = true;
            }
        }
        if (depth != 0) {
            throw new IllegalArgumentException("unbalanced brackets");
        }
        List<Section> sections = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            Member member = members.get(i);
            int end = i + 1 < members.size() ? members.get(i + 1).line() - 1 : Math.max(member.line(), closingLine - 1);
            sections.add(new Section(member.line(), Math.max(member.line(), end), member.name(), member.name(), "key"));
        }
        return sections;
    }

    private static int endOfString(String text, int start) {
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                return i;
            } else if (c == '\n') {
                break;
            }
        }
        throw new IllegalArgumentException("unterminated string");
    }

    private static boolean isKey(String text, int from) {
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c)) {
                return c == ':';
            }
        }
        return false;
    }
}
