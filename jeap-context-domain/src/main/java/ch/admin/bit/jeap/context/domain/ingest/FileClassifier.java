package ch.admin.bit.jeap.context.domain.ingest;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Derives language, file type and content kind of a file from its path. The language is metadata and a hint for
 * chunking; it is never a precondition for indexing a file.
 * <p>
 * <b>Test code</b> ({@link ContentKind#TEST}) is decided by the path alone, before the file type:
 * <ul>
 *     <li>every file below a directory named {@code test}, {@code tests}, {@code __tests__} or {@code e2e} - which
 *     includes Maven's and Gradle's {@code src/test/}, with the test resources -, unless that directory is itself
 *     below {@code src/main/}: a package {@code ...kafka.test} in the main code of a test-support library is what
 *     developers use in their tests, so it stays source like the rest of the library;</li>
 *     <li>{@code *.spec.*} and {@code *.test.*} files of JavaScript and TypeScript ({@code ts}, {@code tsx},
 *     {@code js}, {@code jsx}), wherever they are.</li>
 * </ul>
 * Directory and file names are compared in lower case.
 */
public final class FileClassifier {

    /**
     * The version of the classification. Raise it whenever the same path is classified otherwise: it is part of the
     * fingerprint of a run, so every repository is indexed once more, and the files reused from the previous revision
     * are copied with the content kind of the new classification - without being embedded again.
     */
    public static final int VERSION = 2;

    /**
     * @param language    the programming or markup language, {@code text} when unknown
     * @param fileType    the extension in lower case, or a well-known file name such as {@code dockerfile}
     * @param contentKind source, documentation, configuration or test code
     */
    public record FileClass(String language, String fileType, ContentKind contentKind) {
    }

    private static final Map<String, String> LANGUAGES = Map.ofEntries(
            Map.entry("java", "java"), Map.entry("kt", "kotlin"), Map.entry("kts", "kotlin"),
            Map.entry("groovy", "groovy"), Map.entry("gradle", "groovy"),
            Map.entry("js", "javascript"), Map.entry("jsx", "javascript"), Map.entry("mjs", "javascript"),
            Map.entry("cjs", "javascript"), Map.entry("ts", "typescript"), Map.entry("tsx", "tsx"),
            Map.entry("html", "html"), Map.entry("htm", "html"), Map.entry("css", "css"), Map.entry("scss", "scss"),
            Map.entry("xml", "xml"), Map.entry("xsd", "xml"), Map.entry("xsl", "xml"), Map.entry("xslt", "xml"),
            Map.entry("wsdl", "xml"), Map.entry("svg", "xml"), Map.entry("pom", "xml"),
            Map.entry("md", "markdown"), Map.entry("mdx", "markdown"), Map.entry("adoc", "asciidoc"),
            Map.entry("rst", "restructuredtext"), Map.entry("txt", "text"),
            Map.entry("yml", "yaml"), Map.entry("yaml", "yaml"), Map.entry("json", "json"), Map.entry("jsonc", "json"),
            Map.entry("properties", "properties"), Map.entry("toml", "toml"), Map.entry("ini", "ini"),
            Map.entry("tf", "hcl"), Map.entry("tfvars", "hcl"), Map.entry("hcl", "hcl"),
            Map.entry("py", "python"), Map.entry("go", "go"), Map.entry("rs", "rust"), Map.entry("cs", "csharp"),
            Map.entry("php", "php"), Map.entry("rb", "ruby"), Map.entry("sql", "sql"), Map.entry("sh", "shell"),
            Map.entry("bash", "shell"), Map.entry("ps1", "powershell"), Map.entry("bal", "ballerina"),
            Map.entry("puml", "plantuml"), Map.entry("avdl", "avro"), Map.entry("avsc", "json"),
            Map.entry("graphql", "graphql"), Map.entry("proto", "protobuf"));

    private static final Set<String> DOCUMENTATION = Set.of("md", "mdx", "adoc", "rst", "txt", "puml");
    private static final Set<String> CONFIG = Set.of("yml", "yaml", "json", "jsonc", "properties", "toml", "ini",
            "conf", "env", "tf", "tfvars", "hcl", "xml", "pom", "gradle", "dockerfile", "dockerignore", "gitignore",
            "editorconfig", "containerfile");
    /** Directories whose files are test code, unless they are below {@code src/main/}. */
    private static final Set<String> TEST_DIRECTORIES = Set.of("test", "tests", "__tests__", "e2e");
    /** The second-to-last part of the name of a test file of JavaScript and TypeScript: {@code order.spec.ts}. */
    private static final Set<String> TEST_FILE_MARKERS = Set.of("spec", "test");
    private static final Set<String> TEST_FILE_TYPES = Set.of("ts", "tsx", "js", "jsx");

    private FileClassifier() {
    }

    public static FileClass classify(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        String lowerName = name.toLowerCase(Locale.ROOT);
        String fileType = fileType(lowerName);
        String language = switch (fileType) {
            case "dockerfile", "containerfile" -> "dockerfile";
            default -> LANGUAGES.getOrDefault(fileType, "text");
        };
        return new FileClass(language, fileType, contentKind(path.toLowerCase(Locale.ROOT), fileType));
    }

    private static String fileType(String lowerName) {
        if (lowerName.startsWith("dockerfile") || lowerName.endsWith(".dockerfile")) {
            return "dockerfile";
        }
        if (lowerName.startsWith("containerfile")) {
            return "containerfile";
        }
        int dot = lowerName.lastIndexOf('.');
        if (dot < 0) {
            return lowerName.equals("makefile") ? "makefile" : "none";
        }
        // .gitignore, .dockerignore, .editorconfig: the name is the type
        return lowerName.substring(dot + 1);
    }

    private static ContentKind contentKind(String lowerPath, String fileType) {
        if (isTest(lowerPath, fileType)) {
            return ContentKind.TEST;
        }
        if (DOCUMENTATION.contains(fileType)) {
            return ContentKind.DOCUMENTATION;
        }
        if (CONFIG.contains(fileType)) {
            return ContentKind.CONFIG;
        }
        if ((lowerPath.startsWith("docs/") || lowerPath.contains("/docs/")) && !LANGUAGES.containsKey(fileType)) {
            return ContentKind.DOCUMENTATION;
        }
        return ContentKind.SOURCE;
    }

    /** Whether a path, in lower case, is test code - see the class comment. */
    static boolean isTest(String lowerPath, String fileType) {
        String[] segments = lowerPath.split("/");
        for (int i = 0; i < segments.length - 1; i++) {
            if (segments[i].equals("src") && segments[i + 1].equals("main")) {
                // below src/main/ only a file name can make a file a test
                break;
            }
            if (TEST_DIRECTORIES.contains(segments[i])) {
                return true;
            }
        }
        String name = segments[segments.length - 1];
        if (!TEST_FILE_TYPES.contains(fileType)) {
            return false;
        }
        String[] parts = name.split("\\.");
        return parts.length >= 3 && TEST_FILE_MARKERS.contains(parts[parts.length - 2]);
    }
}
