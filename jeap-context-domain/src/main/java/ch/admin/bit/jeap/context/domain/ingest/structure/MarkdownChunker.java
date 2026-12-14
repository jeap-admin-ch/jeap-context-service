package ch.admin.bit.jeap.context.domain.ingest.structure;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown by heading: every ATX heading ({@code #} to {@code ######}) starts a section that runs to the next heading,
 * with the headings above it as its path ({@code Deployment > Rolling out to ECS}). Headings inside fenced code blocks
 * are code, not headings.
 */
public class MarkdownChunker implements ContentChunker {

    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(```|~~~)");

    @Override
    public String strategy() {
        return "markdown";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return "markdown".equals(fileClass.language());
    }

    @Override
    public List<Section> sections(String text, List<String> lines) {
        record Heading(int line, int level, String title, String path) {
        }
        List<Heading> headings = new ArrayList<>();
        Deque<Heading> open = new ArrayDeque<>();
        String fence = null;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            Matcher fenceMatcher = FENCE.matcher(line);
            if (fenceMatcher.find()) {
                fence = fence == null ? fenceMatcher.group(1) : (fence.equals(fenceMatcher.group(1)) ? null : fence);
                continue;
            }
            Matcher heading = fence == null ? HEADING.matcher(line) : null;
            if (heading != null && heading.matches()) {
                int level = heading.group(1).length();
                String title = heading.group(2).trim();
                while (!open.isEmpty() && open.peek().level() >= level) {
                    open.pop();
                }
                List<String> titles = new ArrayList<>();
                open.descendingIterator().forEachRemaining(h -> titles.add(h.title()));
                titles.add(title);
                Heading h = new Heading(i + 1, level, title, String.join(" > ", titles));
                open.push(h);
                headings.add(h);
            }
        }
        List<Section> sections = new ArrayList<>();
        for (int i = 0; i < headings.size(); i++) {
            Heading heading = headings.get(i);
            int end = i + 1 < headings.size() ? headings.get(i + 1).line() - 1 : lines.size();
            sections.add(new Section(heading.line(), end, heading.path(), heading.title(), "heading"));
        }
        return sections;
    }
}
