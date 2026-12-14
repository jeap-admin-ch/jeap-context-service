package ch.admin.bit.jeap.context.web.api.repositories;

import ch.admin.bit.jeap.context.domain.indexing.IndexingJobs;
import ch.admin.bit.jeap.context.domain.indexing.RepositoryOverview;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping(RepositoriesController.PATH)
@Tag(name = "Repositories", description = "The Git repositories this instance indexes - configured or discovered - "
        + "and their indexing")
class RepositoriesController {

    static final String PATH = "/api/repositories";

    private final RepositoryOverview overview;
    private final IndexingJobs jobs;

    RepositoriesController(RepositoryOverview overview, IndexingJobs jobs) {
        this.overview = overview;
        this.jobs = jobs;
    }

    @GetMapping
    @PreAuthorize("hasRole('contextrepositories', 'read')")
    @Operation(summary = "Lists the repositories known for indexing, configured or discovered, with their source and "
            + "indexing status")
    List<RepositoryDto> repositories() {
        return overview.all(false).stream().map(RepositoryDto::from).toList();
    }

    @GetMapping("/{repositoryId}")
    @PreAuthorize("hasRole('contextrepositories', 'read')")
    @Operation(summary = "A repository known for indexing, with its source and indexing status")
    ResponseEntity<RepositoryDto> repository(@PathVariable String repositoryId) {
        return ResponseEntity.of(overview.one(repositoryId, true).map(RepositoryDto::from));
    }

    @PostMapping("/{repositoryId}/indexing")
    @PreAuthorize("hasRole('contextrepositories', 'index')")
    @Operation(summary = "Starts indexing a repository",
            description = "Answers 202 at once; the run reports through the status of the repository. A commit "
                    + "that is already indexed is not indexed again, unless force is set. A repository whose run "
                    + "still waits in the queue is not queued again (202, ALREADY_QUEUED); with force, the waiting "
                    + "run becomes a forced one. One being indexed answers 409 (ALREADY_RUNNING).")
    ResponseEntity<IndexingRequestDto> index(@PathVariable String repositoryId,
                                             @RequestParam(defaultValue = "false") boolean force) {
        IndexingJobs.Submission submission = jobs.submit(repositoryId, force);
        return ResponseEntity.status(status(submission)).body(new IndexingRequestDto(repositoryId, submission.name()));
    }

    @PostMapping("/indexing")
    @PreAuthorize("hasRole('contextrepositories', 'index')")
    @Operation(summary = "Discovers the repositories of the sources, then starts indexing all known repositories",
            description = "Answers 202 once the sources are listed and the runs are queued; a source that cannot be "
                    + "listed keeps its last listing. Repositories already queued or being indexed are skipped "
                    + "(ALREADY_QUEUED, ALREADY_RUNNING).")
    ResponseEntity<List<IndexingRequestDto>> indexAll(@RequestParam(defaultValue = "false") boolean force) {
        List<IndexingRequestDto> requests = jobs.submitAll(force, IndexingJobs.Trigger.API).entrySet().stream()
                .map(submission -> new IndexingRequestDto(submission.getKey(), submission.getValue().name()))
                .toList();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(requests);
    }

    private static HttpStatus status(IndexingJobs.Submission submission) {
        return switch (submission) {
            // the waiting run indexes the latest commit when it starts, so the request is fulfilled by it
            case ACCEPTED, ALREADY_QUEUED -> HttpStatus.ACCEPTED;
            case ALREADY_RUNNING -> HttpStatus.CONFLICT;
            case UNKNOWN_REPOSITORY -> HttpStatus.NOT_FOUND;
            case BUSY -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }
}
