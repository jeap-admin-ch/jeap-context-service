package ch.admin.bit.jeap.context.domain.ingest.structure;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;

/**
 * XML by element: every child of the root element is a section ({@code project > dependencies}); a long child is
 * divided by its own children ({@code project > dependencies > dependency}).
 * <p>
 * The reader is hardened against untrusted documents: no DTD, no external entities, no entity expansion - a document
 * that needs any of them cannot be read and is chunked generically.
 */
public class XmlChunker implements ContentChunker {

    private static final int DIVIDE_ABOVE_LINES = 60;
    private static final XMLInputFactory FACTORY = secureFactory();

    /** An element down to the grandchildren of the root; the end line is set when the element closes. */
    private static final class Element {
        private final String name;
        private final int earliestStart;
        private final List<Element> children = new ArrayList<>();
        private int endLine;

        private Element(String name, int earliestStart) {
            this.name = name;
            this.earliestStart = earliestStart;
        }
    }

    @Override
    public String strategy() {
        return "xml";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return "xml".equals(fileClass.language()) && !"svg".equals(fileClass.fileType());
    }

    @Override
    public List<Section> sections(String text, List<String> lines) {
        Element root = parse(text);
        List<Section> sections = new ArrayList<>();
        if (root == null) {
            return sections;
        }
        for (Element child : root.children) {
            String path = root.name + " > " + child.name;
            int start = startLine(child, lines);
            if (child.endLine - start + 1 > DIVIDE_ABOVE_LINES && !child.children.isEmpty()) {
                for (Element grandchild : child.children) {
                    sections.add(new Section(startLine(grandchild, lines), grandchild.endLine,
                            path + " > " + grandchild.name, grandchild.name, "element"));
                }
            } else {
                sections.add(new Section(start, child.endLine, path, child.name, "element"));
            }
        }
        return sections;
    }

    private static Element parse(String text) {
        Deque<Element> open = new ArrayDeque<>();
        Element root = null;
        try {
            XMLStreamReader reader = FACTORY.createXMLStreamReader(new StringReader(text));
            try {
                int previousLine = 1;
                while (reader.hasNext()) {
                    int event = reader.next();
                    int line = reader.getLocation().getLineNumber();
                    if (event == XMLStreamReader.START_ELEMENT) {
                        // the parser's position is after the start tag; the tag starts after the previous event
                        Element element = new Element(reader.getLocalName(), previousLine);
                        element.endLine = line;
                        if (open.isEmpty()) {
                            root = element;
                        } else if (open.size() <= 2) {
                            open.peek().children.add(element);
                        }
                        open.push(element);
                    } else if (event == XMLStreamReader.END_ELEMENT) {
                        open.pop().endLine = line;
                    }
                    previousLine = line;
                }
            } finally {
                reader.close();
            }
        } catch (XMLStreamException e) {
            throw new IllegalArgumentException("not well-formed XML: " + e.getMessage(), e);
        }
        return root;
    }

    /** The line of the element's start tag: the last line from the earliest possible one that opens the element. */
    private static int startLine(Element element, List<String> lines) {
        Pattern tag = Pattern.compile("<(\\w[\\w.-]*:)?" + Pattern.quote(element.name) + "[\\s/>]|<(\\w[\\w.-]*:)?"
                + Pattern.quote(element.name) + "$");
        int lowest = Math.max(1, element.earliestStart);
        for (int line = Math.min(element.endLine, lines.size()); line >= lowest; line--) {
            if (tag.matcher(lines.get(line - 1)).find()) {
                return line;
            }
        }
        return lowest;
    }

    private static XMLInputFactory secureFactory() {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        return factory;
    }
}
