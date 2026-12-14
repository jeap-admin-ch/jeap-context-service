package ch.admin.bit.jeap.context.domain.ingest;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The search terms of code: identifiers and their parts.
 * <p>
 * PostgreSQL's text search parser was made for prose. It keeps {@code HybridSearchService} as one word, reads
 * {@code ch.admin.bit.jeap} as a host name and {@code spring.datasource.url} as a file name, so a search for
 * {@code search service} or {@code datasource} would not find them. Every run of letters and digits, and each part
 * of a camelCase, PascalCase or letter/digit compound, is therefore indexed as a term of its own, and a query is split
 * the same way.
 * <p>
 * A name is written in many spellings - {@code KeyReferenceCryptoService}, {@code keyreferencecryptoservice},
 * {@code key-reference-crypto-service}, {@code JAVA_TOOL_OPTIONS}, {@code jeap.datasource.aws.failover-retry.enabled}.
 * Each compound therefore also gets its <em>canonical form</em> as a term: its parts in lower case, joined without
 * separators ({@code keyreferencecryptoservice}, {@code javatooloptions}), for a dotted name also that of each segment
 * ({@code failoverretry}). The same text gives the same canonical forms in a chunk and in a query, whatever the
 * spelling.
 */
public final class IdentifierTerms {

    /**
     * The version of the term extraction. Raise it whenever the terms of the same text change: chunks reused from a
     * revision indexed under another version get their terms recomputed, without being embedded again.
     */
    public static final int VERSION = 2;

    private static final Pattern RUN = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern PART_BOUNDARY = Pattern.compile(
            "(?<=\\p{Ll})(?=\\p{Lu})|(?<=\\p{Lu})(?=\\p{Lu}\\p{Ll})|(?<=\\p{L})(?=\\p{N})|(?<=\\p{N})(?=\\p{L})");
    /** Runs of letters and digits joined by single separators: {@code a_b}, {@code a-b}, {@code a.b}, or one run. */
    private static final Pattern COMPOUND = Pattern.compile("[\\p{L}\\p{N}]+(?:[._-][\\p{L}\\p{N}]+)*");
    private static final Pattern SEPARATOR = Pattern.compile("[._-]");
    private static final Pattern DOT = Pattern.compile("\\.");
    /** Where the words of a camelCase or PascalCase name begin; digits stay with the letters before them. */
    private static final Pattern WORD_BOUNDARY = Pattern.compile(
            "(?<=\\p{Ll})(?=\\p{Lu})|(?<=\\p{Lu})(?=\\p{Lu}\\p{Ll})|(?<=\\p{N})(?=\\p{Lu})");
    /** A path of at least two segments in a query: {@code src/main/resources/application.yml}. */
    private static final Pattern PATH = Pattern.compile("[\\p{L}\\p{N}._-]+(?:/[\\p{L}\\p{N}._-]+)+");

    /**
     * Extensions that make a dotted token a file name ({@code application.yml}, {@code pom.xml}) rather than a
     * configuration key ({@code spring.datasource.url}).
     */
    private static final Set<String> FILE_EXTENSIONS = Set.of(
            "java", "kt", "kts", "groovy", "scala", "ts", "tsx", "js", "jsx", "mjs", "cjs", "py", "go", "rs", "cs",
            "html", "htm", "css", "scss", "less", "md", "adoc", "txt", "xml", "json", "yml", "yaml", "properties",
            "toml", "tf", "hcl", "avdl", "avsc", "avpr", "sql", "sh", "bash", "gradle", "imports", "factories",
            "cmd", "bat", "ps1", "conf", "cfg", "ini", "csv", "svg", "proto", "graphql", "vue", "jsp", "ftl");

    /** Words a natural-language question is made of, which would otherwise match nearly every chunk. */
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "can", "do", "does", "for", "from", "how", "i", "in",
            "is", "it", "of", "on", "or", "the", "this", "to", "what", "when", "where", "which", "who", "why", "with",
            "der", "die", "das", "und", "ist", "wie", "wo", "was", "ein", "eine", "mit", "von", "fuer", "für", "im");

    private static final int MAX_TERM_LENGTH = 64;
    private static final int MAX_NAME_LENGTH = 128;
    private static final int MAX_PATH_LENGTH = 512;
    /** Upper bound of the identifiers, file names and paths taken from one query, each. */
    private static final int MAX_PER_QUERY = 16;
    /**
     * A word without a case or separator boundary this long is compared with file names even within a longer query:
     * plain words are shorter, a class name written in lower case ({@code keyreferencecryptoservice}) rarely is.
     */
    static final int MIN_FILE_STEM_WORD_LENGTH = 16;

    private IdentifierTerms() {
    }

    /** All terms of a text, lower case, in order of first occurrence. */
    public static Set<String> of(String text) {
        Set<String> terms = new LinkedHashSet<>();
        Matcher compound = COMPOUND.matcher(text);
        while (compound.find()) {
            String token = compound.group();
            Matcher run = RUN.matcher(token);
            while (run.find()) {
                String word = run.group();
                add(terms, word);
                String[] parts = PART_BOUNDARY.split(word);
                if (parts.length > 1) {
                    for (String part : parts) {
                        add(terms, part);
                    }
                }
            }
            if (SEPARATOR.matcher(token).find()) {
                canonicalForms(token).forEach(form -> add(terms, form));
            }
        }
        return terms;
    }

    /** The terms of a text as one string, to be indexed beside the text itself. */
    public static String forIndex(String text) {
        return String.join(" ", of(text));
    }

    /** The terms of a query without stop words. */
    public static Set<String> forQuery(String query) {
        Set<String> terms = of(query);
        terms.removeIf(STOP_WORDS::contains);
        return terms;
    }

    /**
     * The canonical forms of the identifiers a query names as a whole - {@code KeyReferenceCryptoService},
     * {@code key_reference_crypto_service}, {@code JAVA_TOOL_OPTIONS}, {@code jeap-spring-boot-tx},
     * {@code jeap.datasource.aws.failover-retry.enabled}. Someone typing one is looking for exactly that identifier,
     * which is a stronger signal than its parts.
     * <p>
     * An identifier is a compound of at least two parts, each of at least two characters. {@code jEAP}, {@code iOS},
     * {@code OAuth2}, {@code S3} or {@code log4j} are words of their own, not compounds: a single letter before a
     * capitalised word belongs to it, and digits belong to the letters before them. A file name
     * ({@code KeyReferenceCryptoService.java}) is matched as a file name; its stem is one of its
     * {@linkplain #segments(String) segments}.
     */
    public static Set<String> identifiers(String query) {
        Set<String> identifiers = new LinkedHashSet<>();
        Matcher compound = COMPOUND.matcher(query);
        while (compound.find() && identifiers.size() < MAX_PER_QUERY) {
            String token = compound.group();
            if (!isFileName(token) && isIdentifier(token)) {
                String form = canonical(token);
                if (form.length() <= MAX_TERM_LENGTH) {
                    identifiers.add(form);
                }
            }
        }
        return identifiers;
    }

    /**
     * The canonical forms of the segments of the dotted names a query names that are identifiers themselves -
     * {@code failoverretry} of {@code jeap.datasource.aws.failover-retry.enabled}, {@code keyreferencecryptoservice}
     * of {@code KeyReferenceCryptoService.java} -, without the {@linkplain #identifiers(String) identifiers}.
     * <p>
     * A segment is a weaker signal than a whole identifier: {@code sequentialinbox} of
     * {@code jeap.messaging.sequential-inbox.config-location} is the start of the name of every class of that library.
     * It is matched against the name of a file for equality only.
     */
    public static Set<String> segments(String query) {
        Set<String> identifiers = identifiers(query);
        Set<String> segments = new LinkedHashSet<>();
        Matcher compound = COMPOUND.matcher(query);
        while (compound.find() && segments.size() < MAX_PER_QUERY) {
            segmentForms(compound.group()).stream()
                    .filter(form -> form.length() <= MAX_TERM_LENGTH && !identifiers.contains(form))
                    .forEach(segments::add);
        }
        return segments;
    }

    /**
     * The compounds of a text with their positions: runs of letters and digits joined by single separators
     * ({@code _ - .}), as every other method of this class sees them.
     */
    public static List<MatchResult> compounds(String text) {
        return COMPOUND.matcher(text).results().toList();
    }

    /**
     * The words of a query that may be a file's name written as one word - {@code keyreferencecryptoservice},
     * {@code dockerfile} -, to be compared with the canonical form of file names ({@link #fileStem(String)}), for
     * equality only.
     * <p>
     * Such a word has no case, digit or separator boundary, so it is not an {@linkplain #identifiers(String)
     * identifier}, although its lower-case form may equal a file's stem exactly. It counts if it is the whole query,
     * or if it has at least {@value #MIN_FILE_STEM_WORD_LENGTH} characters; stop words never count. A shorter word
     * within a question is far more often a plain word than a file's name.
     */
    public static Set<String> fileStemWords(String query) {
        List<String> tokens = new ArrayList<>();
        Matcher compound = COMPOUND.matcher(query);
        while (compound.find()) {
            tokens.add(compound.group());
        }
        boolean wholeQuery = tokens.size() == 1;
        Set<String> words = new LinkedHashSet<>();
        for (String token : tokens) {
            if (words.size() >= MAX_PER_QUERY) {
                break;
            }
            String word = token.toLowerCase(Locale.ROOT);
            boolean oneWord = !SEPARATOR.matcher(token).find() && PART_BOUNDARY.split(token).length == 1;
            boolean longEnough = wholeQuery || word.length() >= MIN_FILE_STEM_WORD_LENGTH;
            if (oneWord && longEnough && word.length() > 1 && word.length() <= MAX_TERM_LENGTH
                    && !STOP_WORDS.contains(word)) {
                words.add(word);
            }
        }
        return words;
    }

    /**
     * The file names a query names - {@code application.yml}, {@code KeyReferenceCryptoService.java} - lower case:
     * dotted tokens whose last segment is a known file extension.
     */
    public static Set<String> fileNames(String query) {
        Set<String> names = new LinkedHashSet<>();
        Matcher compound = COMPOUND.matcher(query);
        while (compound.find() && names.size() < MAX_PER_QUERY) {
            String token = compound.group();
            if (isFileName(token) && token.length() <= MAX_NAME_LENGTH) {
                names.add(token.toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    /**
     * The paths a query names - {@code src/main/resources/application.yml} -, lower case, to be matched against the
     * end of a file's path. A path has at least two segments of letters, digits, {@code .}, {@code _} and {@code -}.
     */
    public static Set<String> pathSuffixes(String query) {
        Set<String> paths = new LinkedHashSet<>();
        Matcher path = PATH.matcher(query);
        while (path.find() && paths.size() < MAX_PER_QUERY) {
            String candidate = path.group();
            // sentence punctuation after a path is not part of it, and ./ at its start says nothing
            candidate = candidate.replaceAll("\\.+$", "");
            while (candidate.startsWith("./")) {
                candidate = candidate.substring(2);
            }
            String[] segments = candidate.split("/");
            boolean valid = segments.length >= 2 && candidate.length() <= MAX_PATH_LENGTH;
            for (String segment : segments) {
                valid &= !segment.isEmpty() && RUN.matcher(segment).find() && !segment.equals("..");
            }
            if (valid) {
                paths.add(candidate.toLowerCase(Locale.ROOT));
            }
        }
        return paths;
    }

    /**
     * The canonical form of a file's name: without directory and last extension, lower case, without the separators
     * {@code _ - .} - {@code KeyReferenceCryptoService.java} gives {@code keyreferencecryptoservice}. The database
     * computes the same for every chunk ({@code chunk.file_stem}).
     */
    public static String fileStem(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int extension = name.lastIndexOf('.');
        if (extension >= 0) {
            name = name.substring(0, extension);
        }
        return canonical(name);
    }

    /** The canonical forms of a compound: of the whole, and of each segment of a dotted name. */
    private static List<String> canonicalForms(String token) {
        List<String> forms = new ArrayList<>();
        if (isIdentifier(token)) {
            forms.add(canonical(token));
        }
        forms.addAll(segmentForms(token));
        return forms;
    }

    /** The canonical forms of the segments of a dotted name that are identifiers themselves. */
    private static List<String> segmentForms(String token) {
        List<String> forms = new ArrayList<>();
        if (token.indexOf('.') >= 0) {
            for (String segment : DOT.split(token)) {
                if (isIdentifier(segment)) {
                    forms.add(canonical(segment));
                }
            }
        }
        return forms;
    }

    private static boolean isIdentifier(String token) {
        List<String> parts = parts(token);
        return parts.size() >= 2 && parts.stream().allMatch(part -> part.length() >= 2);
    }

    private static boolean isFileName(String token) {
        int dot = token.lastIndexOf('.');
        return dot > 0 && FILE_EXTENSIONS.contains(token.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    /**
     * The parts of a compound: its segments between separators, and the words of each. A single letter before a
     * capitalised word belongs to it: {@code jEAP}, {@code iOS} and {@code OAuth2} are one word each, and
     * {@code JeapOAuth2RestClient} has the parts {@code Jeap}, {@code OAuth2}, {@code Rest} and {@code Client}.
     */
    static List<String> parts(String token) {
        List<String> parts = new ArrayList<>();
        for (String segment : SEPARATOR.split(token, -1)) {
            String[] words = WORD_BOUNDARY.split(segment);
            String pending = "";
            for (int i = 0; i < words.length; i++) {
                String word = pending + words[i];
                if (word.length() == 1 && i + 1 < words.length) {
                    pending = word;
                } else {
                    pending = "";
                    parts.add(word);
                }
            }
        }
        return parts;
    }

    private static String canonical(String token) {
        return SEPARATOR.matcher(token).replaceAll("").toLowerCase(Locale.ROOT);
    }

    private static void add(Set<String> terms, String term) {
        if (term.length() > 1 && term.length() <= MAX_TERM_LENGTH) {
            terms.add(term.toLowerCase(Locale.ROOT));
        }
    }
}
