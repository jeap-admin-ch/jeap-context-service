package ch.admin.bit.jeap.context.domain.port;

import java.util.UUID;

/**
 * A chunk found by one retrieval path, or by the fusion of all.
 *
 * @param headingPath  where the chunk is in its file's structure, if known
 * @param symbolName   the declaration, heading, key or block the chunk is, if any
 * @param score        the score of the path that found it (cosine similarity, text rank) or the fused RRF score
 * @param vectorScore  cosine similarity, if the semantic path found it
 * @param keywordScore text rank, if the lexical path found it
 */
public record SearchHit(UUID chunkId, String repositoryId, String commitSha, String path, int startLine, int endLine,
                        String language, String fileType, String contentKind, String parserStrategy,
                        String headingPath, String symbolName, String content, double score, Double vectorScore,
                        Double keywordScore) {

    public SearchHit withScores(double fused, Double vector, Double keyword) {
        return new SearchHit(chunkId, repositoryId, commitSha, path, startLine, endLine, language, fileType,
                contentKind, parserStrategy, headingPath, symbolName, content, fused, vector, keyword);
    }
}
