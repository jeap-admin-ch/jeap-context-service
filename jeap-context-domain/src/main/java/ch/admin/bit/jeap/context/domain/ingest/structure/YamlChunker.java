package ch.admin.bit.jeap.context.domain.ingest.structure;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * YAML by key: every top-level key is a section, with its key as path. A key whose block is long is divided further
 * by its own keys ({@code spring > datasource}), up to three levels - configuration keys are what people search for.
 * <p>
 * Reads the indentation, not the YAML: nothing is deserialised, so a document cannot instantiate anything, and a file
 * a YAML parser would reject is still chunked by its keys.
 */
public class YamlChunker implements ContentChunker {

    private static final Pattern KEY = Pattern.compile("^( *)(\"[^\"]+\"|'[^']+'|[^\\s#\\-\"'][^:#]*?)\\s*:(\\s|$)");
    private static final Pattern DOCUMENT_MARKER = Pattern.compile("^(---|\\.\\.\\.)(\\s.*)?$");
    private static final int DIVIDE_ABOVE_LINES = 40;
    private static final int MAX_DEPTH = 3;

    @Override
    public String strategy() {
        return "yaml";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return "yaml".equals(fileClass.language());
    }

    @Override
    public List<Section> sections(String text, List<String> lines) {
        List<Section> sections = new ArrayList<>();
        keys(lines, 1, lines.size(), 0, null, 1, sections);
        return sections;
    }

    private void keys(List<String> lines, int from, int to, int indent, String parentPath, int depth,
                      List<Section> sections) {
        List<int[]> starts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int line = from; line <= to; line++) {
            String content = lines.get(line - 1);
            if (indent == 0 && DOCUMENT_MARKER.matcher(content).matches()) {
                starts.add(new int[]{line, 0});
                names.add(null);
                continue;
            }
            Matcher key = KEY.matcher(content);
            if (key.find() && key.group(1).length() == indent) {
                starts.add(new int[]{line, 1});
                names.add(unquote(key.group(2).trim()));
            }
        }
        for (int i = 0; i < starts.size(); i++) {
            String name = names.get(i);
            if (name == null) {
                continue;
            }
            int start = starts.get(i)[0];
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] - 1 : to;
            String path = parentPath == null ? name : parentPath + " > " + name;
            int childIndent = childIndent(lines, start + 1, end);
            if (end - start + 1 > DIVIDE_ABOVE_LINES && depth < MAX_DEPTH && childIndent > indent) {
                sections.add(new Section(start, start, path, name, "key"));
                keys(lines, start + 1, end, childIndent, path, depth + 1, sections);
            } else {
                sections.add(new Section(start, end, path, name, "key"));
            }
        }
    }

    private static int childIndent(List<String> lines, int from, int to) {
        for (int line = from; line <= to; line++) {
            String content = lines.get(line - 1);
            if (content.isBlank() || content.trim().startsWith("#")) {
                continue;
            }
            return content.length() - content.stripLeading().length();
        }
        return -1;
    }

    private static String unquote(String key) {
        return key.length() > 1 && (key.startsWith("\"") || key.startsWith("'")) ? key.substring(1, key.length() - 1) : key;
    }
}
