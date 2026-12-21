package ch.admin.bit.jeap.context.evaluation;

import ch.admin.bit.jeap.context.embedding.OnnxEmbeddingModel;
import ch.admin.bit.jeap.context.testsupport.EnvironmentProxy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * An embedding model the evaluation compares: its ONNX file and tokenizer, pinned to a revision of their Hugging Face
 * repository and checked by SHA-256, and how the service is configured for it. The default model comes from the
 * classpath, as in the service; the others are downloaded once into a cache outside the build directory
 * ({@code ~/.cache/jeap-context-service/models}, or {@code -Dembedding.evaluation.cache}).
 *
 * @param id        the name the report and {@code -Dembedding.evaluation.models} use
 * @param model     the ONNX model
 * @param tokenizer its {@code tokenizer.json}
 * @param maxTokens {@code jeap.context.embedding.max-tokens} for it
 * @param profile   its pooling, query and passage prefixes and languages
 */
record CandidateModel(String id, String description, ModelFile model, ModelFile tokenizer, int maxTokens,
                      OnnxEmbeddingModel.Profile profile) {

    private static final String E5 = "intfloat/multilingual-e5-small";
    private static final String E5_REVISION = "614241f622f53c4eeff9890bdc4f31cfecc418b3";
    private static final String PARAPHRASE = "sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2";
    private static final String PARAPHRASE_REVISION = "e8f8c211226b894fcb81acc59f3b34ba3efd5f42";
    private static final String GRANITE = "ibm-granite/granite-embedding-107m-multilingual";
    private static final String GRANITE_REVISION = "d6cffd338414d6a1c1f5decfad5fec62eebc90d5";
    private static final String GRANITE_TOKENIZER_SHA256 =
            "7fc9e475f2ac473f070052d92b0c46ec2b91d9cd672935feb6fd837a65d33f78";
    private static final List<String> BILINGUAL = List.of("en", "de");
    private static final OnnxEmbeddingModel.Profile E5_PROFILE =
            new OnnxEmbeddingModel.Profile(OnnxEmbeddingModel.Pooling.MEAN, "query: ", "passage: ", BILINGUAL);
    private static final ModelFile E5_TOKENIZER = ModelFile.huggingFace(E5, E5_REVISION, "tokenizer.json",
            "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39");

    /** Every candidate, the service's default first. */
    static final List<CandidateModel> ALL = List.of(
            new CandidateModel("all-minilm-l6-v2", "all-MiniLM-L6-v2, the default (English, 6 layers)",
                    ModelFile.classpath("all-minilm-l6-v2/model.onnx"),
                    ModelFile.classpath("all-minilm-l6-v2/tokenizer.json"), 256, OnnxEmbeddingModel.Profile.ENGLISH),
            new CandidateModel("multilingual-e5-small", "multilingual-e5-small (12 layers, fp32)",
                    ModelFile.huggingFace(E5, E5_REVISION, "onnx/model.onnx",
                            "ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665"),
                    E5_TOKENIZER, 256, E5_PROFILE),
            new CandidateModel("multilingual-e5-small-int8", "multilingual-e5-small (12 layers, int8 quantized)",
                    ModelFile.huggingFace(E5, E5_REVISION, "onnx/model_qint8_avx512_vnni.onnx",
                            "dd476dd0c2514e9b9be83aeb3853fac0763e0bdf4a71645407587d77c48a2d88"),
                    E5_TOKENIZER, 256, E5_PROFILE),
            new CandidateModel("paraphrase-multilingual-minilm-l12-v2",
                    "paraphrase-multilingual-MiniLM-L12-v2 (12 layers, fp32, trained on 128 tokens)",
                    ModelFile.huggingFace(PARAPHRASE, PARAPHRASE_REVISION, "onnx/model.onnx",
                            "10f7a088420252b26caf819236ca2c9d2987afd0fc06fec7553b542a5655a05a"),
                    ModelFile.huggingFace(PARAPHRASE, PARAPHRASE_REVISION, "tokenizer.json",
                            "2c3387be76557bd40970cec13153b3bbf80407865484b209e655e5e4729076b8"),
                    128, new OnnxEmbeddingModel.Profile(OnnxEmbeddingModel.Pooling.MEAN, "", "", BILINGUAL)),
            new CandidateModel("granite-embedding-107m-multilingual",
                    "granite-embedding-107m-multilingual (6 layers, fp32, CLS pooling, trained for retrieval)",
                    ModelFile.huggingFace(GRANITE, GRANITE_REVISION, "model.onnx",
                            "387e6f91dce3c651cb3dc06661d74fb1d3947f20ed9c3ecf49d2b3b77086b954"),
                    ModelFile.huggingFace(GRANITE, GRANITE_REVISION, "tokenizer.json", GRANITE_TOKENIZER_SHA256),
                    256, new OnnxEmbeddingModel.Profile(OnnxEmbeddingModel.Pooling.CLS, "", "", BILINGUAL)));

    /** The candidates {@code -Dembedding.evaluation.models} names, comma-separated; all without it. */
    static List<CandidateModel> selected() {
        String names = System.getProperty("embedding.evaluation.models", "");
        if (names.isBlank()) {
            return ALL;
        }
        Map<String, CandidateModel> byId = ALL.stream()
                .collect(Collectors.toMap(CandidateModel::id, Function.identity()));
        return Arrays.stream(names.split(",")).map(String::strip).map(id -> {
            CandidateModel candidate = byId.get(id);
            if (candidate == null) {
                throw new IllegalArgumentException("Unknown model " + id + ", known: " + byId.keySet());
            }
            return candidate;
        }).toList();
    }

    OnnxEmbeddingModel load(int threads) {
        return new OnnxEmbeddingModel(model.read(), tokenizer.read(), maxTokens, 384, threads, profile);
    }

    /**
     * A file of a model.
     *
     * @param location a classpath resource, or the path of the file in its Hugging Face repository
     * @param sha256   the SHA-256 it must have; none for a classpath resource, which a dependency pins
     */
    record ModelFile(String repository, String revision, String location, String sha256) {

        private static final HttpClient HTTP = client();

        static ModelFile classpath(String resource) {
            return new ModelFile(null, null, resource, null);
        }

        static ModelFile huggingFace(String repository, String revision, String path, String sha256) {
            return new ModelFile(repository, revision, path, sha256);
        }

        byte[] read() {
            try {
                if (repository == null) {
                    try (InputStream input = CandidateModel.class.getClassLoader().getResourceAsStream(location)) {
                        if (input == null) {
                            throw new IllegalStateException("No resource " + location + " on the classpath");
                        }
                        return input.readAllBytes();
                    }
                }
                return Files.readAllBytes(cached());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /** The size of the file in bytes. */
        long size() {
            return repository == null ? read().length : uncheckedSize(cached());
        }

        /** The file in the cache, downloaded and checked first if it is not there. */
        private Path cached() {
            Path file = cache().resolve(repository).resolve(revision).resolve(location);
            try {
                if (Files.exists(file) && sha256(file).equals(sha256)) {
                    return file;
                }
                Files.createDirectories(file.getParent());
                Path part = file.resolveSibling(file.getFileName() + ".part");
                URI uri = URI.create("https://huggingface.co/%s/resolve/%s/%s".formatted(repository, revision,
                        location));
                HttpResponse<Path> response = HTTP.send(HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(30))
                        .build(), HttpResponse.BodyHandlers.ofFile(part));
                if (response.statusCode() != 200) {
                    throw new IllegalStateException("Downloading " + uri + " answered " + response.statusCode());
                }
                String actual = sha256(part);
                if (!actual.equals(sha256)) {
                    Files.delete(part);
                    throw new IllegalStateException("%s has the SHA-256 %s, not %s".formatted(uri, actual, sha256));
                }
                return Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }

        private static Path cache() {
            String configured = System.getProperty("embedding.evaluation.cache");
            return configured != null ? Path.of(configured)
                    : Path.of(System.getProperty("user.home"), ".cache", "jeap-context-service", "models");
        }

        private static String sha256(Path file) throws IOException {
            try (DigestInputStream input = new DigestInputStream(Files.newInputStream(file),
                    MessageDigest.getInstance("SHA-256"))) {
                input.transferTo(OutputStream.nullOutputStream());
                return HexFormat.of().formatHex(input.getMessageDigest().digest());
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        private static long uncheckedSize(Path file) {
            try {
                return Files.size(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private static HttpClient client() {
            EnvironmentProxy.apply();
            return HttpClient.newBuilder()
                    .proxy(ProxySelector.getDefault())
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(30))
                    .build();
        }
    }
}
