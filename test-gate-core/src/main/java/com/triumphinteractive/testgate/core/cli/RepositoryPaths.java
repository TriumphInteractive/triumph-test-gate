package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.ProjectLayout;
import java.nio.file.Path;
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

    /** Matches the files below the given directories. The repository itself is never one of them. */
    Predicate<String> below(Collection<Path> directories) {
        List<String> prefixes = relative(directories).stream().filter(directory -> !directory.isEmpty())
                .map(directory -> directory + "/").toList();
        return path -> prefixes.stream().anyMatch(path::startsWith);
    }
}
