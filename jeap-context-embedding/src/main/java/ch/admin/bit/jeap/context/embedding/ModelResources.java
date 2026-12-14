package ch.admin.bit.jeap.context.embedding;

import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Loads packaged or local model resources and verifies their optional checksums. */
final class ModelResources {

    private ModelResources() {
    }

    static byte[] read(ResourceLoader resourceLoader, String location, String expectedSha256) {
        if (!location.startsWith("classpath:") && !location.startsWith("file:/")) {
            throw new IllegalArgumentException("Model resources must use classpath: or a local file: URI");
        }
        if (location.startsWith("file:") && java.net.URI.create(location).getAuthority() != null) {
            throw new IllegalArgumentException("A model file must be local");
        }
        Resource resource = resourceLoader.getResource(location);
        try (InputStream input = resource.getInputStream()) {
            byte[] content = input.readAllBytes();
            verify(location, content, expectedSha256);
            return content;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read model resource " + location, e);
        }
    }

    private static void verify(String location, byte[] content, String expectedSha256) {
        if (expectedSha256 == null || expectedSha256.isBlank()) {
            return;
        }
        String actual = hash(content);
        if (!actual.equalsIgnoreCase(expectedSha256.strip())) {
            throw new IllegalStateException("The model file %s has the SHA-256 %s, not the configured %s"
                    .formatted(location, actual, expectedSha256.strip()));
        }
    }

    static String hash(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
