package ch.admin.bit.jeap.context.domain.ingest.structure;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Terraform/HCL by top-level block: {@code resource "aws_ecs_service" "orders" { ... }} is a section named
 * {@code aws_ecs_service.orders} of kind {@code resource}; modules, variables, outputs, locals and providers alike.
 */
public class HclChunker implements ContentChunker {

    private static final Pattern BLOCK = Pattern.compile("^([A-Za-z_][\\w-]*)((?:\\s+(?:\"[^\"]*\"|[A-Za-z_][\\w-]*))*)\\s*\\{");
    private static final Pattern LABEL = Pattern.compile("\"([^\"]*)\"|([A-Za-z_][\\w-]*)");

    @Override
    public String strategy() {
        return "hcl";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return "hcl".equals(fileClass.language());
    }

    @Override
    public List<Section> sections(String text, List<String> lines) {
        List<Section> sections = new ArrayList<>();
        int line = 1;
        while (line <= lines.size()) {
            Matcher block = BLOCK.matcher(lines.get(line - 1));
            if (!block.find()) {
                line++;
                continue;
            }
            String type = block.group(1);
            List<String> labels = new ArrayList<>();
            Matcher label = LABEL.matcher(block.group(2));
            while (label.find()) {
                labels.add(label.group(1) != null ? label.group(1) : label.group(2));
            }
            int end = BraceScanner.closingLine(text, BraceScanner.offsetOfLine(text, line), line, true);
            String name = labels.isEmpty() ? type : String.join(".", labels);
            sections.add(new Section(line, end, labels.isEmpty() ? type : type + " " + name, name, type));
            line = end + 1;
        }
        return sections;
    }
}
