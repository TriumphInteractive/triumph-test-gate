package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.ProjectLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** Converts between the absolute paths of a request and repository-relative ones. */
final class RepositoryPaths {

    private static final Set<String> LOG_TYPES = Set.of("json", "jsonl", "log", "txt");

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

    List<String> sourceDirs() {
        List<Path> dirs = new ArrayList<>(layout.mainSourceDirs());
        dirs.addAll(layout.testSourceDirs());
        dirs.addAll(layout.mainResourceDirs());
        dirs.addAll(layout.testResourceDirs());
        return relative(dirs);
    }

    String project() {
        return relative(layout.projectDir()).orElseThrow(
                () -> new IllegalArgumentException("projectDir is not inside of repoRoot"));
    }

    /** Matches the kill-switch and its audit log: a text file next to it whose name starts the same way. */
    Predicate<String> killSwitch(Path killSwitch) {
        String file = relative(killSwitch).orElse(null);
        if (file == null) {
            return path -> false;
        }
        String name = file.substring(file.lastIndexOf('/') + 1);
        String dir = file.substring(0, file.length() - name.length());
        String stem = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
        return path -> path.equals(file) || !stem.isEmpty() && path.startsWith(dir + stem)
                && path.indexOf('/', dir.length()) < 0
                && LOG_TYPES.contains(path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
    }

    Predicate<String> files(Collection<Path> files) {
        return new HashSet<>(relative(files))::contains;
    }

    /** Default locations, for commands whose request does not name the files of the gate. */
    Predicate<String> defaultGateFiles() {
        String dir = project().isEmpty() ? ".test-gate/" : project() + "/.test-gate/";
        return killSwitch(layout.repoRoot().resolve(dir + "killswitch.json"))
                .or(path -> path.startsWith(dir + "baseline/"));
    }
}
