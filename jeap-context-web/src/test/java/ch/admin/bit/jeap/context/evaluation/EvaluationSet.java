package ch.admin.bit.jeap.context.evaluation;

import ch.admin.bit.jeap.context.testsupport.FixtureRepository;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The bilingual evaluation set: repositories of known content in a known language, each with questions about it in
 * English and in German - the same question in both languages, and the files that answer it. Below
 * {@code src/test/resources/embedding-evaluation/<name>/}: {@code repository/} holds the files of the repository,
 * {@code questions.json} the questions. All content is fictional.
 * <p>
 * {@code -Dembedding.evaluation.corpora} replaces the corpora, comma-separated: the name of one of those, or the
 * absolute path of a directory laid out the same way - for content that cannot be published, such as the
 * repositories of an instance.
 *
 * @param corpora the repositories with their questions
 */
record EvaluationSet(List<Corpus> corpora) {

    /** The question languages every question is asked in. */
    static final List<String> LANGUAGES = List.of("en", "de");

    private static final String CORPORA = "platform,permits";

    /** Reads the set and creates its repositories as local Git repositories, each with one commit. */
    static EvaluationSet load() {
        JsonMapper json = JsonMapper.builder().build();
        String corpora = System.getProperty("embedding.evaluation.corpora", CORPORA);
        return new EvaluationSet(Arrays.stream(corpora.split(",")).map(String::strip).map(name -> {
            Path directory = Path.of(name).isAbsolute() ? Path.of(name) : resource("embedding-evaluation/" + name);
            Corpus.Questions questions = json.readValue(directory.resolve("questions.json").toFile(),
                    Corpus.Questions.class);
            FixtureRepository repository = FixtureRepository.create(questions.repository());
            Path files = directory.resolve("repository");
            try (Stream<Path> paths = Files.walk(files)) {
                paths.filter(Files::isRegularFile).sorted().forEach(file ->
                        repository.write(files.relativize(file).toString().replace('\\', '/'), read(file)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            repository.commit("evaluation corpus " + name);
            return new Corpus(questions.repository(), questions.language(), repository.uri(), questions.questions());
        }).toList());
    }

    List<String> repositoryIds() {
        return corpora.stream().map(Corpus::repository).toList();
    }

    /**
     * One repository of the set.
     *
     * @param repository its id
     * @param language   the language of its content
     * @param uri        where it is cloned from
     */
    record Corpus(String repository, String language, String uri, List<Question> questions) {

        /** The file {@code questions.json}. */
        record Questions(String repository, String language, List<Question> questions) {
        }
    }

    /**
     * A question, asked in every language of {@link #LANGUAGES}.
     *
     * @param expected the paths of the files that answer it, in its corpus' repository
     * @param en       the question in English
     * @param de       the question in German
     */
    record Question(String id, List<String> expected, String en, String de) {

        String in(String language) {
            return Map.of("en", en, "de", de).get(language);
        }
    }

    private static Path resource(String name) {
        URL url = EvaluationSet.class.getClassLoader().getResource(name);
        if (url == null) {
            throw new IllegalStateException("No evaluation set at " + name);
        }
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] read(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
