package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.ProjectLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** Converts between the absolute paths of a request and repository-relative ones. */
final class RepositoryPaths {

    private final ProjectLayout layout;

    RepositoryPaths(ProjectLayout layout) {
        this.layout = layout;
    }

    /** Empty for a path outside of the repository. */
    Optional<String> relative(Path path) {
        Path normalized = path.normalize();
        Path root = layout.repoRoot().normalize();
        return normalized.startsWith(root)
                ? Optional.of(root.relativize(normalized).toString().replace('\\', '/')) : Optional.empty();
    }

    List<String> relative(Collection<Path> paths) {
        return paths.stream().map(this::relative).flatMap(Optional::stream).distinct().sorted().toList();
    }

    String project() {
        return relative(layout.projectDir()).orElseThrow(
                () -> new IllegalArgumentException("projectDir is not inside of repoRoot"));
    }

    /** Matches exactly the given files; a similar name is not enough. */
    Predicate<String> files(Collection<Path> files) {
        return new HashSet<>(relative(files))::contains;
    }

    /** Matches the files below the given directories. A request can spell a directory in another case than Git does. */
    Predicate<String> below(Collection<Path> directories) throws IOException {
        Path root = onDisk(layout.repoRoot());
        List<String> prefixes = new ArrayList<>();
        for (Path directory : directories) {
            Path found = onDisk(directory);
            if (found.equals(root)) {
                prefixes.add("");
            } else if (found.startsWith(root)) {
                prefixes.add(root.relativize(found).toString().replace('\\', '/') + "/");
            }
        }
        return path -> prefixes.stream().anyMatch(path::startsWith);
    }

    private static Path onDisk(Path path) throws IOException {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS) ? path.toRealPath(LinkOption.NOFOLLOW_LINKS)
                : path.normalize();
    }
}
