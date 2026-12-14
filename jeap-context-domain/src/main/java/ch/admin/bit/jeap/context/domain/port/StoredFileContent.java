package ch.admin.bit.jeap.context.domain.port;

public record StoredFileContent(String repositoryId, String commitSha, String path, String language, String fileType,
                                String contentKind, int lineCount, String content) {
}
