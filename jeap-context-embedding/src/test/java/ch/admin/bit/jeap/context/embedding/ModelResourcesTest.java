package ch.admin.bit.jeap.context.embedding;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelResourcesTest {

    private final DefaultResourceLoader loader = new DefaultResourceLoader();

    @TempDir
    Path directory;

    @Test
    void readsLocalFile() throws Exception {
        Path model = Files.writeString(directory.resolve("model.onnx"), "model bytes");

        byte[] content = ModelResources.read(loader, model.toUri().toString(), null);

        assertThat(new String(content, StandardCharsets.UTF_8)).isEqualTo("model bytes");
    }

    @Test
    void rejectsRemoteModelBeforeOpeningIt() {
        assertThatThrownBy(() -> ModelResources.read(loader, "https://example.org/model", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void matchingChecksum_isAccepted_inAnyCase() throws Exception {
        Path model = Files.writeString(directory.resolve("model.onnx"), "model bytes");
        String sha256 = ModelResources.hash("model bytes".getBytes(StandardCharsets.UTF_8));

        assertThat(ModelResources.read(loader, model.toUri().toString(), sha256.toUpperCase())).isNotEmpty();
    }

    @Test
    void otherChecksum_failsTheStartup() throws Exception {
        Path model = Files.writeString(directory.resolve("model.onnx"), "replaced model");

        assertThatThrownBy(() -> ModelResources.read(loader, model.toUri().toString(), "00".repeat(32)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not the configured");
    }

    @Test
    void defaultModel_isOnTheClasspath() {
        byte[] tokenizer = ModelResources.read(loader, "classpath:all-minilm-l6-v2-tokenizer.json",
                "da0e79933b9ed51798a3ae27893d3c5fa4a201126cef75586296df9b4d2c62a0");

        assertThat(tokenizer).hasSize(711_661);
    }
}
