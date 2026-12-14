package ch.admin.bit.jeap.context.domain.port;

import java.util.UUID;

/**
 * @param headingPath where the chunk is in its file's structure, if the file was chunked by structure
 * @param symbolName  the declaration, heading, key or block the chunk is, if any
 * @param symbolKind  what kind of thing {@code symbolName} is
 */
public record StoredChunk(UUID id, String path, int chunkIndex, int startLine, int endLine, String language,
                          String fileType, String contentKind, String parserStrategy, String content,
                          String contentHash, String identifierTerms, float[] embedding, String headingPath,
                          String symbolName, String symbolKind) {
}
