package io.kestra.core.models.flows;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;

@Schema(description = "Where a revision of a flow comes from in Git. Set by Git Sync on the revisions it applies from a commit")
public record RevisionGit(
    @Schema(description = "The Git Sync that applied the revision") String syncId,
    @Nullable @Schema(description = "The branch the revision was applied from") String branch,
    @Nullable @Schema(description = "The file in the repository") String path,
    @Nullable @Schema(description = "The commit that holds the revision") String commitSha,
    @Nullable @Schema(description = "The commit on the Git provider, when it is GitHub or GitLab") String commitUrl,
    @Nullable @Schema(description = "The content of the file in Git") String blobSha,
    @Nullable String author,
    @Nullable @Schema(description = "The first line of the commit message") String message,
    @Nullable Instant committedAt,
    @Schema(description = "False when the commit is the tip of the branch at the time, because the history did not reach the file") boolean exact,
    Instant appliedAt) {
}
