package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.api.file.FileCollection;

/**
 * Turns the class path of a test task into the list that a gate run compares with the baseline, and with itself before
 * and after the tests. The one place that decides what an entry of a class path is:
 *
 * <ul>
 * <li>A class or resource directory that the graph knows. Its content is the business of the graph, so the entry is
 * only a name that is the same on every machine. It keeps its place, because the order decides which of two files
 * with one name the tests see.</li>
 * <li>The jar of a source set of the project. Its classes must be the compiled classes, or the task fails: the graph
 * and the recorder know the code of the project by its class directories. Whatever else the jar has, apart from
 * copies of files in the directories, is listed by name and digest.</li>
 * <li>The jar of another project whose code the graph knows. The same, with the path of that project in the name.
 * But if its classes are not the compiled ones, it is a library like any other.</li>
 * <li>A jar of the recorder, which only a recording has. It is left out.</li>
 * <li>Anything else is a library: its name and the digest of its content.</li>
 * </ul>
 *
 * <p>The manifest of a jar can add files to the class path ({@code Class-Path}). Each such file that exists is an entry
 * of its own after its jar, by the same rules, and so are the files that it names in turn.
 */
public final class TestClassPaths {

    private static final String CLASS = ".class";
    // Classes for one Java version are not in the class directories, and the JVM would prefer them.
    private static final String VERSIONS = "META-INF/versions/";
    private static final int SHOWN_DIFFERENCES = 5;
    /** In the place of a digest. The engine shows an entry without its last word. */
    private static final String OWN = " (project)";
    private static final String ABSENT = " absent";
    private static final String DUPLICATE = " duplicate";
    /** Between a jar and a file that its manifest adds to the class path. */
    private static final String REFERENCE = " -> ";

    private final Map<File, String> directories;
    private final Map<File, List<File>> jars;
    private final Map<File, String> dependencies;
    private final FileCollection recorder;

    /**
     * @param directories class and resource directories that the graph knows, each with a name that does not depend
     *                    on the machine
     * @param jars        jar of a source set to those of the directories that it is built from, in their order
     * @param dependencies those of the jars that are of another project, each with a name that has the path of that
     *                    project
     * @param recorder    jars of the recorder; empty in a gate run, which does not need them
     */
    public TestClassPaths(Map<File, String> directories, Map<File, List<File>> jars, Map<File, String> dependencies,
            FileCollection recorder) {
        // Plain collections: the configuration cache stores this object with the actions of the test tasks.
        this.directories = new HashMap<>(directories);
        this.jars = new HashMap<>(jars);
        this.dependencies = new HashMap<>(dependencies);
        this.recorder = recorder;
    }

    /** A file that the tests load from, and the jars whose manifests led to it, as the start of its name. */
    private record Element(File file, String owner) {
    }

    /**
     * The files that the tests of a task load from, in the order of the JVM: the class path of the task without the
     * recorder, and after each jar the files that its manifest adds to the class path and that exist, each jar once.
     * This one list is what the entries are made of, what the engine searches, and what a skipped task must not have
     * left a file in.
     */
    public List<File> files(Iterable<File> classpath, Digests digests) {
        return resolved(classpath, digests).stream().map(Element::file).toList();
    }

    /**
     * @param classpath the class path of the task, in order
     * @param task      path of the task, for messages
     * @throws GradleException if a jar of the project is missing or has other classes than the project
     */
    public List<String> entries(Iterable<File> classpath, String task, Digests digests) {
        List<String> result = new ArrayList<>();
        for (Element element : resolved(classpath, digests)) {
            File file = element.file();
            if (directories.containsKey(file)) {
                // Also if it does not exist yet: the first resource of a source set does not change the class path.
                result.add(element.owner() + directories.get(file) + OWN);
            } else if (jars.containsKey(file)) {
                jar(file, task, digests).forEach(entry -> result.add(element.owner() + entry));
            } else if (file.exists()) {
                result.add(element.owner() + file.getName() + " " + digests.of(file));
            }
        }
        return result;
    }

    private List<Element> resolved(Iterable<File> classpath, Digests digests) {
        Set<File> recorderJars = new HashSet<>(recorder.getFiles());
        Set<File> followed = new HashSet<>();
        List<Element> result = new ArrayList<>();
        for (File file : classpath) {
            if (!recorderJars.contains(file)) {
                resolve(file, null, "", digests, followed, result);
            }
        }
        return result;
    }

    /**
     * @param url      what the JVM resolves the references of the file against, or null for a file of the class path
     * @param owner    the jars that led here with the {@code Class-Path} of their manifests, as the start of the name
     * @param followed jars whose manifest was read, so that each is read once and a circle ends
     */
    private void resolve(File file, URL url, String owner, Digests digests, Set<File> followed, List<Element> result) {
        result.add(new Element(file, owner));
        // The JVM also loads from the files that the manifest of a jar names. Most libraries name none, or files
        // that are not there, which the JVM ignores: such a file counts as soon as it exists.
        if (file.isFile() && followed.add(file)) {
            List<String> references = digests.classPath(file);
            if (!references.isEmpty()) {
                URL base = url == null ? ManifestClassPath.url(file) : url;
                for (ManifestClassPath.Target target : ManifestClassPath.targets(file, base, references)) {
                    resolve(target.file(), target.url(), owner + file.getName() + REFERENCE, digests, followed, result);
                }
            }
        }
    }

    /** The names of the jars of source sets, sorted. An entry for something in such a jar starts with one and "!". */
    public SortedSet<String> jarNames() {
        SortedSet<String> result = new TreeSet<>();
        jars.keySet().forEach(jar -> result.add(nameOf(jar)));
        return result;
    }

    private String nameOf(File jar) {
        return dependencies.getOrDefault(jar, jar.getName());
    }

    /** What an entry is called in a message. */
    static String name(String entry) {
        return entry.substring(0, entry.lastIndexOf(' '));
    }

    private List<String> jar(File jar, String task, Digests digests) {
        boolean dependency = dependencies.containsKey(jar);
        String jarName = nameOf(jar);
        if (!jar.isFile()) {
            if (dependency) {
                return List.of();
            }
            throw new GradleException("The test gate cannot follow " + task + ": its class path has " + jar.getName()
                    + " of this project, but there is no such file. Did the task that builds it do its work?");
        }
        // The first directory wins, as on a class path.
        SortedMap<String, Path> built = new TreeMap<>();
        for (File directory : jars.get(jar)) {
            TestSetup.files(directory.toPath()).forEach(built::putIfAbsent);
        }
        Digests.Archive archive = digests.ofArchive(jar);
        List<String> problems = new ArrayList<>();
        SortedMap<String, List<String>> others = new TreeMap<>();
        archive.entries().forEach((name, digest) -> {
            Path file = built.get(name);
            boolean same = file != null && digest.equals(digests.ofFile(file));
            boolean duplicate = archive.duplicates().contains(name);
            if (!name.endsWith(CLASS)) {
                // A copy of a file in the directories is their business. So an edit of a resource does not show here.
                if (!same || duplicate) {
                    others.put(name, duplicate ? List.of(" " + digest, DUPLICATE) : List.of(" " + digest));
                }
            } else if (name.startsWith(VERSIONS)) {
                problems.add(name + " is a class for one version of Java");
            } else if (file == null) {
                problems.add(name + " is only in the jar");
            } else if (!same) {
                problems.add(name + " has other code in the jar");
            } else if (duplicate) {
                problems.add(name + " is in the jar more than once");
            }
        });
        built.keySet().stream().filter(name -> !archive.entries().containsKey(name)).forEach(name -> {
            // The tests of this project do not run a class of another one that its jar leaves out.
            if (name.endsWith(CLASS) && !dependency) {
                problems.add(name + " is not in the jar");
            } else {
                others.put(name, List.of(ABSENT));
            }
        });
        if (!problems.isEmpty() && dependency) {
            return List.of(jarName + " " + digests.of(jar));
        }
        if (!problems.isEmpty()) {
            problems.sort(null);
            int more = problems.size() - SHOWN_DIFFERENCES;
            throw new GradleException("The test gate cannot follow " + task + ": its class path has " + jar.getName()
                    + " of this project, and the classes in that jar are not the compiled classes of the project: "
                    + String.join(", ", problems.subList(0, Math.min(problems.size(), SHOWN_DIFFERENCES)))
                    + (more > 0 ? ", and " + more + " more" : "") + ". The test gate knows the code of the project by "
                    + "its class directories, so the tests would run other code than it reasons about. Build the jar "
                    + "with exactly the classes of its source set, or give the task the directories in place of the "
                    + "jar (sourceSets.main.output for the main source set). Other files in the jar, such as a "
                    + "license or a filtered resource, are fine.");
        }
        List<String> result = new ArrayList<>(List.of(jarName + OWN));
        others.forEach((name, values) -> values.forEach(value -> result.add(jarName + "!" + name + value)));
        return result;
    }
}
