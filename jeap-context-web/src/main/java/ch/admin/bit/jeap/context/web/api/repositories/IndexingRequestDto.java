package ch.admin.bit.jeap.context.web.api.repositories;

/**
 * @param repositoryId the repository
 * @param submission   {@code ACCEPTED}, {@code ALREADY_QUEUED}, {@code ALREADY_RUNNING}, {@code UNKNOWN_REPOSITORY} or
 *                     {@code BUSY}
 */
record IndexingRequestDto(String repositoryId, String submission) {
}
