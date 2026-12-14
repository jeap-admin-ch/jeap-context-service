package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositorySnapshots;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.LsRemoteCommand;
import org.eclipse.jgit.api.TransportConfigCallback;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.TagOpt;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

/**
 * Reads the files of the head commit of a configured branch with JGit.
 * <p>
 * The head commit is fetched shallow (one commit) into a bare repository: no work tree is written. Files are read from Git's object
 * database one at a time, and their size is known before they are loaded, so an oversize file never reaches the
 * memory or the disk, and nothing of the repository lies on disk as a file a tool could execute. The clone is
 * deleted when the snapshot is closed.
 * <p>
 * A repository without any commit - created, nothing pushed yet - cannot be fetched: the remote has no {@code HEAD}
 * and no branch. When a fetch fails, the remote's refs are listed; if it has none, the repository is empty, which is
 * reported as such ({@link EmptyRepositoryException}) instead of as a failure.
 */
public class JGitRepositorySnapshots implements RepositorySnapshots {

    private final GitProperties properties;
    private final GitCredentials credentials;

    /**
     * @throws IllegalStateException if a configured repository refers to credentials that are not configured - at
     *                               startup. The credentials of the sources are checked by the discovery.
     */
    public JGitRepositorySnapshots(GitProperties properties, GitCredentials credentials, IndexingProperties indexing) {
        this.properties = properties;
        this.credentials = credentials;
        for (IndexingProperties.Repository repository : indexing.repositories()) {
            credentials.requireConfigured(repository.credentials(),
                    "The repository '%s'".formatted(repository.id()));
        }
    }

    /** The local ref the fetched commit is stored under. */
    private static final String INDEXED_REF = Constants.R_HEADS + "indexed";

    @Override
    public Snapshot open(IndexingProperties.Repository repository) {
        Path workDirectory = properties.workDirectory();
        Path directory = workDirectory.resolve(repository.id() + "-" + UUID.randomUUID());
        Git git = null;
        boolean fetched = false;
        credentials.requireConfigured(repository.credentials(), "The repository '%s'".formatted(repository.id()));
        Remote remote = new Remote(repository.uri(), credentials.provider(repository.credentials(), repository.uri()),
                credentials.transportConfig(repository.credentials()));
        try {
            Files.createDirectories(workDirectory);
            // Not CloneCommand: a clone runs JGit's automatic gc in the background right after fetching, which
            // writes and removes files in the clone while it is being read. A bare repository initialised here, with
            // gc switched off, and one shallow fetch of the head commit.
            git = Git.init().setBare(true).setDirectory(directory.toFile()).call();
            StoredConfig config = git.getRepository().getConfig();
            config.setInt(ConfigConstants.CONFIG_GC_SECTION, null, ConfigConstants.CONFIG_KEY_AUTO, 0);
            config.setInt(ConfigConstants.CONFIG_GC_SECTION, null, ConfigConstants.CONFIG_KEY_AUTOPACKLIMIT, 0);
            config.save();
            boolean configuredBranch = repository.branch() != null && !repository.branch().isBlank();
            String source = configuredBranch ? Constants.R_HEADS + repository.branch() : Constants.HEAD;
            git.fetch()
                    .setRemote(repository.uri())
                    .setRefSpecs(new RefSpec("+" + source + ":" + INDEXED_REF))
                    .setDepth(1)
                    .setTagOpt(TagOpt.NO_TAGS)
                    .setCredentialsProvider(remote.provider())
                    .setTransportConfigCallback(remote.transportConfig())
                    .setTimeout(timeoutSeconds())
                    .call();
            fetched = true;
            String branch = configuredBranch ? repository.branch() : defaultBranch(remote);
            return new JGitSnapshot(git, directory, branch);
        } catch (GitAPIException | IOException | RuntimeException e) {
            if (git != null) {
                git.close();
            }
            delete(directory);
            if (!fetched && git != null && hasNoRefs(remote)) {
                throw new EmptyRepositoryException("The repository '%s' has no commit".formatted(repository.id()));
            }
            throw new GitSnapshotException("Cloning the repository '%s' failed: %s"
                    .formatted(repository.id(), e.getMessage()), e);
        }
    }

    /**
     * A remote with how to authenticate to it: a credentials provider (GitHub App, token), or an HTTP header set on
     * each connection (Bitbucket token) - or neither.
     */
    private record Remote(String uri, CredentialsProvider provider, TransportConfigCallback transportConfig) {
    }

    /** Whether the remote has no ref at all - an empty repository. False if the remote cannot be asked either. */
    private boolean hasNoRefs(Remote remote) {
        try {
            return lsRemote(remote).call().isEmpty();
        } catch (GitAPIException | RuntimeException e) {
            return false;
        }
    }

    /** The branch the remote's HEAD points to, if the remote says. */
    private String defaultBranch(Remote remote) throws GitAPIException {
        Ref head = lsRemote(remote).callAsMap().get(Constants.HEAD);
        return head != null && head.isSymbolic() ? Repository.shortenRefName(head.getTarget().getName()) : null;
    }

    private LsRemoteCommand lsRemote(Remote remote) {
        return Git.lsRemoteRepository()
                .setRemote(remote.uri())
                .setCredentialsProvider(remote.provider())
                .setTransportConfigCallback(remote.transportConfig())
                .setTimeout(timeoutSeconds());
    }

    private int timeoutSeconds() {
        return (int) Math.max(1, properties.timeout().toSeconds());
    }

    private static final class JGitSnapshot implements Snapshot {

        private final Git git;
        private final Path directory;
        private final RevCommit commit;
        private final String branch;

        private JGitSnapshot(Git git, Path directory, String branch) throws IOException {
            this.git = git;
            this.directory = directory;
            this.branch = branch;
            Repository repository = git.getRepository();
            Ref indexed = repository.exactRef(INDEXED_REF);
            if (indexed == null || indexed.getObjectId() == null) {
                throw new IOException("the repository has no commit on the requested branch");
            }
            try (RevWalk walk = new RevWalk(repository)) {
                this.commit = walk.parseCommit(indexed.getObjectId());
            }
        }

        @Override
        public String commitSha() {
            return commit.getName();
        }

        @Override
        public String branch() {
            return branch;
        }

        @Override
        public long sizeOnDisk() {
            long[] size = {0};
            try {
                Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        size[0] += attributes.size();
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) {
                        // a lock or temporary file removed while walking: it does not count
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return size[0];
        }

        @Override
        public void forEachEntry(EntryVisitor visitor) {
            Repository repository = git.getRepository();
            try (ObjectReader reader = repository.newObjectReader(); TreeWalk walk = new TreeWalk(repository, reader)) {
                walk.addTree(commit.getTree());
                walk.setRecursive(true);
                while (walk.next()) {
                    FileMode mode = walk.getFileMode(0);
                    ObjectId id = walk.getObjectId(0);
                    boolean regularFile = mode == FileMode.REGULAR_FILE || mode == FileMode.EXECUTABLE_FILE;
                    long size = regularFile ? reader.getObjectSize(id, Constants.OBJ_BLOB) : 0;
                    visitor.visit(new Entry(walk.getPathString(), id.getName(), regularFile, size,
                            () -> load(reader, id)));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private static byte[] load(ObjectReader reader, ObjectId id) {
            try {
                return reader.open(id, Constants.OBJ_BLOB).getBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void close() {
            git.close();
            delete(directory);
        }
    }

    private static void delete(Path directory) {
        try {
            FileSystemUtils.deleteRecursively(directory);
        } catch (IOException e) {
            // the work directory is temporary; a leftover is removed with the instance
        }
    }
}
