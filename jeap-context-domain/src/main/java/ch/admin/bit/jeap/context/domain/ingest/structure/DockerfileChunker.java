package ch.admin.bit.jeap.context.domain.ingest.structure;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dockerfile by build stage: every {@code FROM} starts a section named after the stage ({@code AS build}) or its base
 * image. Arguments before the first stage are chunked as they are.
 */
public class DockerfileChunker implements ContentChunker {

    private static final Pattern FROM = Pattern.compile("^\\s*FROM\\s+(?:--\\S+\\s+)*(\\S+)(?:\\s+AS\\s+(\\S+))?",
            Pattern.CASE_INSENSITIVE);

    @Override
    public String strategy() {
        return "dockerfile";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return "dockerfile".equals(fileClass.language());
    }

    @Override
    public List<Section> sections(String text, List<String> lines) {
        List<int[]> starts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Matcher from = FROM.matcher(lines.get(i));
            if (from.find()) {
                starts.add(new int[]{i + 1});
                names.add(from.group(2) != null ? from.group(2) : from.group(1));
            }
        }
        List<Section> sections = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) {
            int start = starts.get(i)[0];
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] - 1 : lines.size();
            sections.add(new Section(start, end, "stage " + names.get(i), names.get(i), "stage"));
        }
        return sections;
    }
}
