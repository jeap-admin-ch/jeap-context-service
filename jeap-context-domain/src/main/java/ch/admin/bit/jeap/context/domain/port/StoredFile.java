package ch.admin.bit.jeap.context.domain.port;

/**
 * @param parserStrategy the strategy the file was chunked by
 * @param parserFallback whether a structure-aware strategy failed on the file and it was chunked generically
 */
public record StoredFile(String path, String blobId, String language, String fileType, String contentKind,
                         int sizeBytes, int lineCount, String content, String parserStrategy,
                         boolean parserFallback) {
}
