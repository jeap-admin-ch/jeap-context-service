package ch.admin.bit.jeap.context.domain.ingest;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Decides which files of a repository are indexed: a file is indexed if its path matches an include pattern and no
 * exclude pattern - exclude wins. Fixed, whatever the patterns: nothing below {@code .git}, no binary file, nothing
 * larger than the maximum size, nothing that is not UTF-8.
 * <p>
 * The checks on the path and the size run before a file is loaded, so an oversize file is never read; the checks on
 * the content run on what was loaded.
 */
public final class FilePolicy {

    /**
     * What is indexed unless an instance configures otherwise: source code, documentation, build and deployment
     * descriptors, configuration, schemas and contracts, registry descriptors and the process templates of the process
     * context service. Everything else - stylesheets, images and SVGs, test data, keys and tokens ({@code .pem},
     * {@code .env}, {@code .npmrc}) - is left out because it is not listed.
     */
    public static final List<String> DEFAULT_INCLUDE_PATTERNS = List.of(
            "**/*.java", "**/*.kt", "**/*.ts", "**/*.tsx", "**/*.js", "**/*.mjs", "**/*.py", "**/*.go", "**/*.rs",
            "**/*.groovy", "**/*.html", "**/*.md", "**/*.adoc", "**/README*", "**/pom.xml", "**/build.gradle*",
            "**/package.json", "**/Dockerfile*", "**/Jenkinsfile*", "**/*.yml", "**/*.yaml", "**/*.properties",
            "**/*.toml", "**/*.tf", "**/*.hcl", "**/*.avdl", "**/*.avsc", "**/*.avpr",
            "**/additional-spring-configuration-metadata.json", "**/*.schema.json", "**/openapi*.{json,yaml,yml}",
            "**/descriptor/**/*.json", "**/archive-types/**/*.json", "**/process/templates/*.json", "**/*.sql",
            "**/*.sh", "**/*.bash", "**/META-INF/spring/*.imports", "**/spring.factories");

    /**
     * What is never indexed unless an instance configures otherwise: generated, vendored and tool directories at any
     * depth, lock files, test snapshots, minified bundles, source maps, the Maven and Gradle wrappers, the
     * boilerplate every repository repeats (licences, third-party lists, contribution and security policies), and
     * change logs and {@code publiccode.yml}: they mention every name of a repository and filled the results of
     * questions they cannot answer.
     */
    public static final List<String> DEFAULT_EXCLUDE_PATTERNS = List.of(
            "**/node_modules/**", "**/target/**", "**/build/**", "**/dist/**", "**/out/**", "**/.next/**",
            "**/.nuxt/**", "**/.angular/**", "**/vendor/**", "**/.terraform/**", "**/.gradle/**", "**/.idea/**",
            "**/.vscode/**", "**/coverage/**", "**/__pycache__/**", "**/.venv/**", "**/venv/**", "**/.mvn/**",
            "**/package-lock.json", "**/npm-shrinkwrap.json", "**/yarn.lock", "**/pnpm-lock.yaml", "**/poetry.lock",
            "**/Pipfile.lock", "**/Cargo.lock", "**/composer.lock", "**/go.sum", "**/.terraform.lock.hcl",
            "**/mvnw", "**/mvnw.cmd", "**/gradlew", "**/gradlew.bat", "**/*.snap", "**/*.min.js", "**/*.min.css",
            "**/*.map", "**/THIRD-PARTY*.md", "**/SECURITY.md", "**/CONTRIBUTING.md", "**/CODE_OF_CONDUCT.md",
            "**/LICENSE*", "**/NOTICE*", "**/CHANGELOG.md", "**/publiccode.yml");

    /** Git's own files, should a repository ever contain them: never content. */
    private static final Pattern GIT_DIRECTORY = Pattern.compile("(^|/)\\.git/");

    private static final Pattern BINARY_EXTENSIONS = Pattern.compile(
            "\\.(png|jpe?g|gif|ico|bmp|webp|tiff?|pdf|zip|jar|war|ear|gz|tgz|bz2|xz|7z|rar|class|so|dll|dylib|exe|bin|"
                    + "woff2?|ttf|otf|eot|mp[34]|wav|mov|avi|mkv|xlsx?|docx?|pptx?|odt|ods|keystore|jks|p12|pfx|der|"
                    + "db|sqlite|onnx|parquet|avro)$", Pattern.CASE_INSENSITIVE);

    private static final int BINARY_PROBE_BYTES = 8000;

    private final long maxFileSize;
    private final List<Pattern> includePatterns;
    private final List<Pattern> excludePatterns;

    /**
     * @param maxFileSize     files larger than this are skipped as oversize
     * @param includePatterns glob patterns of the paths to index
     * @param excludePatterns glob patterns of the paths not to index, even if they match an include pattern
     * @see #glob(String)
     */
    public FilePolicy(long maxFileSize, List<String> includePatterns, List<String> excludePatterns) {
        this.maxFileSize = maxFileSize;
        this.includePatterns = includePatterns.stream().map(FilePolicy::glob).toList();
        this.excludePatterns = excludePatterns.stream().map(FilePolicy::glob).toList();
    }

    /** The checks that need only the path and the size of a file. */
    public Optional<SkipReason> beforeLoading(String path, long size) {
        if (GIT_DIRECTORY.matcher(path).find() || matchesAny(excludePatterns, path)) {
            return Optional.of(SkipReason.EXCLUDED);
        }
        if (!matchesAny(includePatterns, path)) {
            return Optional.of(SkipReason.NOT_INCLUDED);
        }
        if (BINARY_EXTENSIONS.matcher(path).find()) {
            return Optional.of(SkipReason.BINARY);
        }
        if (size > maxFileSize) {
            return Optional.of(SkipReason.OVERSIZE);
        }
        return Optional.empty();
    }

    private static boolean matchesAny(List<Pattern> patterns, String path) {
        return patterns.stream().anyMatch(pattern -> pattern.matcher(path).matches());
    }

    /**
     * The content of a file as text, or why it is not text.
     */
    public static Decoded decode(byte[] content) {
        int probe = Math.min(content.length, BINARY_PROBE_BYTES);
        for (int i = 0; i < probe; i++) {
            if (content[i] == 0) {
                return new Decoded(null, SkipReason.BINARY);
            }
        }
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
            if (!text.isEmpty() && text.charAt(0) == '﻿') {
                text = text.substring(1);
            }
            return new Decoded(text, null);
        } catch (CharacterCodingException e) {
            return new Decoded(null, SkipReason.NOT_UTF8);
        }
    }

    /**
     * @param text       the decoded content, if it is text
     * @param skipReason why it is not, otherwise
     */
    public record Decoded(String text, SkipReason skipReason) {
    }

    /**
     * A glob pattern as a regular expression over the whole path relative to the repository root: {@code *} matches
     * within a directory, {@code **} across directories ({@code **}{@code /} also none), {@code ?} one character
     * within a directory, and {@code {a,b}} one of the alternatives (nested alternatives are allowed). Everything else
     * matches itself.
     *
     * @throws IllegalArgumentException if the pattern is blank or its braces are not balanced
     */
    public static Pattern glob(String glob) {
        if (glob == null || glob.isBlank()) {
            throw new IllegalArgumentException("A glob pattern must not be blank");
        }
        StringBuilder regex = new StringBuilder();
        int alternatives = 0;
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                // "**/" matches any number of directories, including none
                boolean slash = i + 2 < glob.length() && glob.charAt(i + 2) == '/';
                regex.append(slash ? "(?:.*/)?" : ".*");
                i += slash ? 2 : 1;
            } else if (c == '*') {
                regex.append("[^/]*");
            } else if (c == '?') {
                regex.append("[^/]");
            } else if (c == '{') {
                alternatives++;
                regex.append("(?:");
            } else if (c == '}' && alternatives > 0) {
                alternatives--;
                regex.append(')');
            } else if (c == ',' && alternatives > 0) {
                regex.append('|');
            } else if (c == '}') {
                throw new IllegalArgumentException("The glob pattern '%s' closes a brace it did not open"
                        .formatted(glob));
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        if (alternatives > 0) {
            throw new IllegalArgumentException("The glob pattern '%s' does not close its braces".formatted(glob));
        }
        return Pattern.compile(regex.toString());
    }
}
