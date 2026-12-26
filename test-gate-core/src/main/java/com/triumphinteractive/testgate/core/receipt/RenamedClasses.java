package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Classes of the baseline that have another name now. The baseline knows a test by the name of its class, so without
 * this a renamed class would have no history.
 *
 * <p>A rename is certain enough if a class of the baseline is gone, exactly one new class of a changed file, apart from
 * its subclasses, has every test method that the baseline names of it, and no other class that is gone has its methods
 * there too. Everything else is a deleted class and a new one.
 */
final class RenamedClasses {

    private final HeadTests head;
    private final SortedMap<String, SortedMap<String, TestCounts>> inventory;

    private RenamedClasses(HeadTests head, SortedMap<String, SortedMap<String, TestCounts>> inventory) {
        this.head = head;
        this.inventory = inventory;
    }

    /** @return the old name to the new name, of top-level classes */
    static SortedMap<String, String> find(SortedMap<String, SortedMap<String, TestCounts>> inventory, HeadTests head,
            Collection<ClassInfo> classes, Collection<String> changedFiles) {
        return new RenamedClasses(head, inventory).find(classes, Set.copyOf(changedFiles));
    }

    private SortedMap<String, String> find(Collection<ClassInfo> classes, Set<String> changedFiles) {
        SortedSet<String> recorded = new TreeSet<>();
        inventory.values().forEach(tests -> tests.forEach((test, counts) -> {
            recorded.add(test);
            counts.methods().keySet().forEach(reported -> recorded.add(topLevel(reported)));
            counts.skippedMethods().keySet().forEach(reported -> recorded.add(topLevel(reported)));
        }));
        List<String> gone = recorded.stream().filter(name -> !head.hasClass(name)).toList();
        if (gone.isEmpty()) {
            return new TreeMap<>();
        }
        List<String> added = classes.stream()
                .filter(type -> type.sourceFile() != null && changedFiles.contains(type.sourceFile()))
                .map(type -> type.name().replace('/', '.'))
                .filter(name -> name.indexOf('$') < 0 && !recorded.contains(name)).toList();
        SortedMap<String, String> renamed = new TreeMap<>();
        SortedSet<String> taken = new TreeSet<>();
        SortedSet<String> contested = new TreeSet<>();
        for (String old : gone) {
            List<String> matches = added.stream().filter(name -> hasTheTestsOf(old, name)).toList();
            matches.stream().filter(name -> !taken.add(name)).forEach(contested::add);
            // A subclass has the tests of the renamed class too.
            matches.stream().filter(name -> matches.stream()
                    .allMatch(other -> other.equals(name) || head.inherits(other, name)))
                    .findFirst().ifPresent(name -> renamed.put(old, name));
        }
        renamed.values().removeAll(contested);
        return renamed;
    }

    private boolean hasTheTestsOf(String old, String name) {
        int found = 0;
        for (SortedMap<String, TestCounts> tests : inventory.values()) {
            for (var ran : tests.entrySet()) {
                for (var methods : List.of(ran.getValue().methods(), ran.getValue().skippedMethods())) {
                    for (var ofClass : methods.entrySet()) {
                        boolean own = topLevel(ofClass.getKey()).equals(old);
                        if (!own && (!ran.getKey().equals(old) || !head.hasClass(ofClass.getKey()))) {
                            continue;
                        }
                        String reported = rename(ofClass.getKey(), old, name);
                        for (String method : ofClass.getValue().keySet()) {
                            // A test class that does not inherit the reported class any more is not the same.
                            boolean there = head.declares(reported, method)
                                    && (own || head.family(name).containsKey(reported.replace('.', '/')));
                            if (there) {
                                found++;
                            } else if (method.endsWith("()")) {
                                return false;
                            }
                        }
                    }
                }
            }
        }
        return found > 0;
    }

    /** The same results under the new names. */
    static SortedMap<String, SortedMap<String, TestCounts>> apply(SortedMap<String, String> renamed,
            SortedMap<String, SortedMap<String, TestCounts>> inventory) {
        if (renamed.isEmpty()) {
            return inventory;
        }
        SortedMap<String, SortedMap<String, TestCounts>> result = new TreeMap<>();
        inventory.forEach((task, tests) -> {
            SortedMap<String, TestCounts> ofTask = new TreeMap<>();
            tests.forEach((test, counts) -> ofTask.put(renamed.getOrDefault(test, test), new TestCounts(counts.tests(),
                    counts.skipped(), counts.failed(), rename(renamed, counts.methods()),
                    rename(renamed, counts.skippedMethods()))));
            result.put(task, ofTask);
        });
        return result;
    }

    private static SortedMap<String, SortedMap<String, Integer>> rename(SortedMap<String, String> renamed,
            SortedMap<String, SortedMap<String, Integer>> methods) {
        SortedMap<String, SortedMap<String, Integer>> result = new TreeMap<>();
        methods.forEach((reported, names) -> {
            String old = topLevel(reported);
            result.put(rename(reported, old, renamed.getOrDefault(old, old)), names);
        });
        return result;
    }

    private static String rename(String reported, String old, String name) {
        return topLevel(reported).equals(old) ? name + reported.substring(old.length()) : reported;
    }

    private static String topLevel(String name) {
        int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }
}
