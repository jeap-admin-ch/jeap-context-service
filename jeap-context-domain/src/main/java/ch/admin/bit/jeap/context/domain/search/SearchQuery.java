package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.ingest.IdentifierTerms;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.NamedFiles;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a query asks for, read once before the retrieval paths run: the terms of the keyword search, the files it
 * names, the repositories it names, and whether it is a sentence.
 * <p>
 * Two kinds of compounds are not taken for the names they look like:
 * <ul>
 *     <li>A <em>repository id</em> ({@code jme-crypto-example}) says where to look, not what: it is neither an
 *     identifier, nor a file-stem word, nor a term of the keyword search - every README listing the repositories and
 *     every {@code publiccode.yml} contain it -, but the repository it names is searched once more
 *     ({@link #repositories()}). Only ids of at least two words count; a one-word id like {@code jeap} is an ordinary
 *     word of a question. Part of a path, it stays part of the path.</li>
 *     <li>A <em>placeholder value</em> in a sentence - a quoted lower-case kebab or snake case value as in
 *     {@code There is no client registration with id 'task-service' configured} - is a value from someone's
 *     configuration, not the name of a class: it is a term of the keyword search only, not an identifier.</li>
 * </ul>
 *
 * <p>
 * A query is <em>about testing</em> ({@link #aboutTesting()}) when one of its words, or one of the words of a camelCase
 * name in it, is one of {@link #TESTING_WORDS} (in any case), or is {@code IT} in upper case - a word of its own
 * ({@code an IT for the inbox}) or the end of a name ({@code SequentialInboxIT}). So {@code @SpringBootTest},
 * {@code OrderServiceTest}, {@code MockMvc} and {@code WireMock} make a query about testing, {@code latest},
 * {@code contest} and {@code attestation} do not. A repository id the query names does not count: the repository
 * {@code jeap-messaging-test} is where to look, not what for. The search leaves test code out unless a query is about
 * testing ({@link HybridSearchService}).
 *
 * @param repositories the known repositories the query names, by id
 * @param lexicalTerms the terms of the keyword search, before the common ones are left out ({@link LexicalTerms})
 * @param named        the identifiers, segments, file-stem words, file names and paths the query names
 * @param sentence     whether the query has at least {@value #SENTENCE_WORDS} words - a question or a pasted message
 *                     rather than a name or a few keywords
 * @param aboutTesting whether the query asks about tests: how to test something, a test class, a test library
 */
public record SearchQuery(Set<String> repositories, Set<String> lexicalTerms, NamedFiles named, boolean sentence,
                          boolean aboutTesting) {

    /** From this many words on, a query is a sentence rather than a name or a few keywords. */
    public static final int SENTENCE_WORDS = 6;

    /**
     * The words, in lower case, that make a query about testing: testing in English and German, the test libraries
     * of Java and JavaScript, and what tests are made of.
     */
    public static final Set<String> TESTING_WORDS = Set.of(
            "test", "tests", "tested", "testing", "unittest", "unittests", "testen", "teste", "testet", "getestet",
            "junit", "mockito", "mock", "mocks", "mocked", "mocking", "testcontainers", "wiremock", "assertj",
            "jest", "jasmine", "karma", "vitest", "cypress", "playwright", "e2e",
            "assert", "asserts", "assertion", "assertions", "fixture", "fixtures");

    /** {@code IT}, in upper case, as a word or the end of a name: an integration test. */
    private static final Set<String> INTEGRATION_TEST = Set.of("IT", "ITs");

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    /** Where the words of a camelCase or PascalCase name begin. */
    private static final Pattern NAME_PART = Pattern.compile(
            "(?<=\\p{Ll})(?=\\p{Lu})|(?<=\\p{Lu})(?=\\p{Lu}\\p{Ll})");

    /** A value like {@code task-service} or {@code task_service}: lower case, at least two parts. */
    private static final Pattern PLACEHOLDER = Pattern.compile("[a-z0-9]+(?:[-_][a-z0-9]+)+");

    public SearchQuery {
        repositories = Set.copyOf(repositories);
        lexicalTerms = Collections.unmodifiableSet(new LinkedHashSet<>(lexicalTerms));
    }

    /**
     * @param query         the query as the caller wrote it
     * @param repositoryIds the ids of the known repositories
     */
    public static SearchQuery parse(String query, Collection<String> repositoryIds) {
        List<MatchResult> compounds = IdentifierTerms.compounds(query);
        boolean sentence = compounds.size() >= SENTENCE_WORDS;
        // what is not a term or name is blanked out, so that the positions of everything else stay as they are
        StringBuilder lexicalText = new StringBuilder(query);
        StringBuilder namesText = new StringBuilder(query);
        Set<String> repositories = new LinkedHashSet<>();
        for (MatchResult compound : compounds) {
            String token = compound.group();
            String lowerCase = token.toLowerCase(Locale.ROOT);
            if (token.indexOf('-') > 0 && repositoryIds.contains(lowerCase) && !inPath(query, compound)) {
                repositories.add(lowerCase);
                blank(lexicalText, compound);
                blank(namesText, compound);
            } else if (sentence && quoted(query, compound) && PLACEHOLDER.matcher(token).matches()) {
                blank(namesText, compound);
            }
        }
        String names = namesText.toString();
        NamedFiles named = new NamedFiles(IdentifierTerms.identifiers(names), IdentifierTerms.fileStemWords(names),
                IdentifierTerms.fileNames(names), IdentifierTerms.pathSuffixes(names), IdentifierTerms.segments(names));
        String lexical = lexicalText.toString();
        return new SearchQuery(repositories, IdentifierTerms.forQuery(lexical), named, sentence, aboutTesting(lexical));
    }

    /** Whether a text has a word about testing - see the class comment. */
    static boolean aboutTesting(String text) {
        Matcher word = WORD.matcher(text);
        while (word.find()) {
            String token = word.group();
            if (testingWord(token)) {
                return true;
            }
            for (String part : NAME_PART.split(token)) {
                if (testingWord(part)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean testingWord(String word) {
        return INTEGRATION_TEST.contains(word) || TESTING_WORDS.contains(word.toLowerCase(Locale.ROOT));
    }

    private static boolean inPath(String query, MatchResult compound) {
        return compound.start() > 0 && query.charAt(compound.start() - 1) == '/'
                || compound.end() < query.length() && query.charAt(compound.end()) == '/';
    }

    private static boolean quoted(String query, MatchResult compound) {
        if (compound.start() == 0 || compound.end() >= query.length()) {
            return false;
        }
        char before = query.charAt(compound.start() - 1);
        return (before == '\'' || before == '"') && query.charAt(compound.end()) == before;
    }

    private static void blank(StringBuilder text, MatchResult compound) {
        for (int i = compound.start(); i < compound.end(); i++) {
            text.setCharAt(i, ' ');
        }
    }
}
