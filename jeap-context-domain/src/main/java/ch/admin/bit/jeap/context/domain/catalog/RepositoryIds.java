package ch.admin.bit.jeap.context.domain.catalog;

import ch.admin.bit.jeap.context.domain.ingest.FilePolicy;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The ids of discovered repositories, and the patterns their names are filtered by.
 * <p>
 * An id is the source's prefix followed by the repository's name as a slug: in lower case, every run of characters
 * other than {@code a-z} and {@code 0-9} replaced by one {@code -}, without a {@code -} at either end. The prefix is
 * the source's {@code id-prefix} or, if it has none, its name as a slug - the organisation {@code Example-Services} and the name
 * {@code Foo_Bar.js} give {@code example-services-foo-bar-js}. So the ids of two sources never collide unless their prefixes
 * do, and the same name always gives the same id: the id stays stable across discoveries - it is the key of the index,
 * of the status, and the {@code repository} of the tools and the API.
 */
public final class RepositoryIds {

    private static final Pattern NOT_IN_SLUG = Pattern.compile("[^a-z0-9]+");

    private RepositoryIds() {
    }

    /** The id of a repository of the given name, or none if the name has no letter or digit. */
    public static Optional<String> of(String idPrefix, String name) {
        String slug = slug(name);
        return slug.isEmpty() ? Optional.empty() : Optional.of((idPrefix == null ? "" : idPrefix) + slug);
    }

    /** A name as a lower-case slug: {@code Foo_Bar.js} becomes {@code foo-bar-js}; empty without letter or digit. */
    public static String slug(String name) {
        return NOT_IN_SLUG.matcher(name.toLowerCase(Locale.ROOT)).replaceAll("-").replaceAll("^-+|-+$", "");
    }

    /**
     * A glob pattern over a repository name, as the patterns of files are ({@link FilePolicy#glob}): {@code *} any
     * characters, {@code ?} one, {@code {a,b}} one of the alternatives - matched against the whole name, ignoring
     * case ({@code *infra*} matches {@code shop-Infra-config}).
     */
    public static Pattern namePattern(String glob) {
        return Pattern.compile(FilePolicy.glob(glob).pattern(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
