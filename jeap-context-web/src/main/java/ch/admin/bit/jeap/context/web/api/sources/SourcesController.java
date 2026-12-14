package ch.admin.bit.jeap.context.web.api.sources;

import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping(SourcesController.PATH)
@Tag(name = "Sources", description = "The sources repositories are discovered from: GitHub organisations and "
        + "Bitbucket projects")
class SourcesController {

    static final String PATH = "/api/sources";

    private final RepositoryCatalog catalog;

    SourcesController(RepositoryCatalog catalog) {
        this.catalog = catalog;
    }

    @GetMapping
    @PreAuthorize("hasRole('contextrepositories', 'read')")
    @Operation(summary = "Lists the configured sources with their last discovery and what became of their repositories")
    List<SourceDto> sources() {
        return catalog.sources().stream().map(SourceDto::from).toList();
    }

    @PostMapping("/discovery")
    @PreAuthorize("hasRole('contextrepositories', 'index')")
    @Operation(summary = "Discovers the repositories of every source now",
            description = "Answers when every source has been listed. A source that cannot be listed - or lists no "
                    + "repository while its last listing had some - keeps its last listing; repositories missing for "
                    + "longer than the removal grace period are removed from the index. Indexes nothing: new "
                    + "repositories are indexed by the next run over all repositories.")
    List<SourceDto> discover() {
        return catalog.discover().stream().map(SourceDto::from).toList();
    }
}
