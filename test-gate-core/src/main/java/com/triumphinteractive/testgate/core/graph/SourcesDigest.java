package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;

/**
 * The files below the source and resource directories, as they are on disk: each one with the spelling of its name
 * there and what its bytes are, whatever Git knows or says about it. Their digest ties a graph to the sources that
 * it was built from, and a plan to the files that its tests ran with.
 */
public final class SourcesDigest {

    /** What marks a repository inside a source directory. No build takes it for a source. */
    private static final String GIT = ".git";

    private SourcesDigest() {
    }

    public static String of(ProjectLayout layout) throws IOException {
        return of(digests(files(layout), UnaryOperator.identity()));
    }

    /**
     * The one digest of a set of files. It is the same exactly if the paths and the digests are.
     *
     * @param digests path to a digest of the bytes of the file, as {@link #digests} returns them
     */
    public static String of(SortedMap<String, String> digests) {
        return Digests.sha256(CanonicalJson.write(digests));
    }

    /**
     * @param stored converts the SHA-256 of a file to the form in which a document may keep it
     * @return path to the digest of the bytes of each file
     */
    public static SortedMap<String, String> digests(SortedMap<String, FileContent> files,
            UnaryOperator<String> stored) {
        SortedMap<String, String> digests = new TreeMap<>();
        files.forEach((path, content) -> digests.put(path, stored.apply(content.sha256())));
        return digests;
    }

    /**
     * @return repository-relative path to the content, for every file below the source and resource
     *         directories. A file outside of the repository has a path that leads there from its top level, so that
     *         the path does not depend on where the repository lies; an absolute one if there is no such path
     */
    public static SortedMap<String, FileContent> files(ProjectLayout layout) throws IOException {
        // As on disk: where names differ only in case, a request can spell a directory in another way.
        Path root = Files.exists(layout.repoRoot(), LinkOption.NOFOLLOW_LINKS)
                ? layout.repoRoot().toRealPath(LinkOption.NOFOLLOW_LINKS) : layout.repoRoot();
        SortedMap<String, FileContent> digests = new TreeMap<>();
        for (List<Path> dirs : List.of(layout.mainSourceDirs(), layout.testSourceDirs(), layout.mainResourceDirs(),
                layout.testResourceDirs())) {
            for (Path dir : dirs) {
                if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
                    add(root, dir.toRealPath(LinkOption.NOFOLLOW_LINKS), digests);
                }
            }
        }
        return digests;
    }

    private static void add(Path root, Path dir, SortedMap<String, FileContent> digests) throws IOException {
        List<Path> files = new ArrayList<>();
        List<Boolean> regular = new ArrayList<>();
        if (Files.exists(dir)) {
            walk(dir, dir.toRealPath(), new ArrayDeque<>(), files, regular);
        } else {
            // A link that leads nowhere.
            files.add(dir);
            regular.add(false);
        }
        FileContent[] contents = new FileContent[files.size()];
        Exception[] failures = new Exception[files.size()];
        // Most of the time is spent on opening the files, which several threads do faster than one. No read throws out
        // of the loop: it would end while other threads still read, and it would be a matter of timing which failure
        // the caller sees.
        IntStream.range(0, contents.length).parallel().forEach(i -> {
            try {
                contents[i] = regular.get(i) ? FileContent.of(files.get(i)) : FileContent.notAFile();
            } catch (IOException | RuntimeException e) {
                failures[i] = e;
            }
        });
        SortedMap<String, Exception> failed = new TreeMap<>();
        for (int i = 0; i < contents.length; i++) {
            Path file = files.get(i);
            String path = (Objects.equals(file.getRoot(), root.getRoot()) ? root.relativize(file) : file).toString()
                    .replace('\\', '/');
            if (failures[i] != null) {
                failed.put(path, failures[i]);
            }
            digests.put(path, contents[i]);
        }
        if (!failed.isEmpty()) {
            // The first by path, so that the same files give the same message.
            Exception first = failed.firstEntry().getValue();
            if (first instanceof IOException e) {
                throw e;
            }
            throw (RuntimeException) first;
        }
    }

    /**
     * Collects the files of a directory under the paths with which a build reads them, which follows links.
     *
     * @param logical the path of the directory for a build
     * @param real where it is, without any link
     * @param inside for each link that led here: the directory without links that the walk started in, and the one in
     *        it that the link lies in. The directories from the first to the second are the ones that the walk is in
     */
    private static void walk(Path logical, Path real, Deque<Path[]> inside, List<Path> files, List<Boolean> regular)
            throws IOException {
        Files.walkFileTree(real, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                    throws IOException {
                if (isGit(directory)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                // A junction of Windows: a directory for Java, which would walk through it without an end.
                if (attributes.isOther() && !directory.equals(real)) {
                    follow(directory);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                if (isGit(file)) {
                    return FileVisitResult.CONTINUE;
                }
                if (attributes.isSymbolicLink() && Files.isDirectory(file)) {
                    follow(file);
                } else {
                    files.add(named(file));
                    regular.add(attributes.isRegularFile() || attributes.isSymbolicLink() && Files.isRegularFile(file));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                throw new IOException("Cannot read " + named(file) + " (" + e + ").", e);
            }

            private Path named(Path file) {
                return logical.resolve(real.relativize(file));
            }

            private void follow(Path link) throws IOException {
                Path target = link.toRealPath();
                inside.push(new Path[] {real, link.getParent()});
                for (Path[] walked : inside) {
                    if (target.startsWith(walked[0]) && walked[1].startsWith(target)) {
                        throw new IOException("The link " + named(link) + " leads to " + target
                                + ", which contains it, so the files below it have no end.");
                    }
                }
                walk(named(link), target, inside, files, regular);
                inside.pop();
            }
        });
    }

    private static boolean isGit(Path path) {
        return path.getFileName() != null && path.getFileName().toString().equals(GIT);
    }
}
