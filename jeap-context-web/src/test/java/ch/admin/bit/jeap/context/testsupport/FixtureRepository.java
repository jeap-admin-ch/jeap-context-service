package ch.admin.bit.jeap.context.testsupport;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A real Git repository on the local disk, cloned by the indexer through a {@code file://} URI like a remote one.
 */
public final class FixtureRepository {

    private final Path directory;
    private final Git git;

    private FixtureRepository(Path directory, Git git) {
        this.directory = directory;
        this.git = git;
    }

    public static FixtureRepository create(String name) {
        try {
            Path directory = Files.createTempDirectory("fixture-" + name);
            Git git = Git.init().setDirectory(directory.toFile()).setInitialBranch("main").call();
            return new FixtureRepository(directory, git);
        } catch (IOException | GitAPIException e) {
            throw new IllegalStateException(e);
        }
    }

    public String uri() {
        return directory.toUri().toString();
    }

    public FixtureRepository write(String path, String content) {
        return write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    public FixtureRepository write(String path, byte[] content) {
        try {
            Path file = directory.resolve(path);
            Files.createDirectories(file.getParent());
            Files.write(file, content);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public FixtureRepository delete(String path) {
        try {
            Files.delete(directory.resolve(path));
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public FixtureRepository move(String from, String to) {
        try {
            Path target = directory.resolve(to);
            Files.createDirectories(target.getParent());
            Files.move(directory.resolve(from), target);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Commits every change of the work tree and returns the commit id. */
    public String commit(String message) {
        try {
            git.add().addFilepattern(".").call();
            git.add().addFilepattern(".").setUpdate(true).call();
            PersonIdent author = new PersonIdent("Test", "test@example.ch");
            return git.commit().setMessage(message).setAuthor(author).setCommitter(author).call().getName();
        } catch (GitAPIException e) {
            throw new IllegalStateException(e);
        }
    }
}
