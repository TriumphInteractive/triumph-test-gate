package com.triumphinteractive.testgate.core.graph;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds classes that can start another process. The recorder sees only the JVM of the tests, so the recording of a test
 * that ran such a class does not show everything that the test depends on.
 */
final class ProcessStarters {

    /** Internal names of types with their nested types, or of packages if they end with a slash. */
    private static final List<String> TYPES = List.of(
            "java/lang/ProcessBuilder",
            // Whoever starts a process in a way that is not known here often gets one of these.
            "java/lang/Process",
            "org/codehaus/groovy/runtime/ProcessGroovyMethods",
            "org/apache/commons/exec/",
            "org/zeroturnaround/exec/",
            "com/zaxxer/nuprocess/",
            "com/pty4j/",
            "org/codehaus/plexus/util/cli/",
            "org/apache/tools/ant/taskdefs/ExecTask",
            "org/apache/tools/ant/taskdefs/Execute",
            "org/apache/tools/ant/taskdefs/Java",
            "org/apache/maven/shared/invoker/",
            "org/apache/maven/shared/verifier/",
            "org/apache/maven/it/Verifier",
            "org/gradle/testkit/runner/",
            "org/gradle/tooling/");

    private static final String RUNTIME = "java/lang/Runtime";
    private static final String EXEC = "exec";

    /** What Groovy adds to strings, arrays, and lists. The last two exist since Groovy 6. */
    private static final Set<String> GROOVY_METHODS = Set.of("execute", "toProcessBuilder", "pipeline");

    /**
     * Types of a dynamic call, as far as the code shows them, that can be one of these: a receiver that is a command or
     * a type that a command also has, or a closure, which passes the call on to its delegate, then no argument, a map of
     * options, or the environment and the directory. An array of objects is a list that the call spreads.
     */
    private static final Pattern GROOVY_CALL = Pattern.compile(
            "\\((Ljava/lang/(Object|String|CharSequence|Comparable|Cloneable|Iterable);|Ljava/io/Serializable;"
                    + "|Lgroovy/lang/(GString|Closure);|L[^;]+[$]_[^;]*closure\\d+;|Ljava/util/(\\w*Collection|(concurrent/)?\\w*List|RandomAccess|Vector|Stack);"
                    + "|\\[+(L[^;]+;|[A-Z]))"
                    + "(|\\[?Ljava/lang/Object;|Ljava/util/\\w*Map;|(\\[*L[^;]+;){2})\\).*");

    /** Receivers of a dynamic call that can be the runtime. A closure passes the call on to its delegate. */
    private static final Pattern EXEC_CALL = Pattern.compile(
            "\\((Ljava/lang/(Object|Runtime);|Lgroovy/lang/Closure;|L[^;]+[$]_[^;]*closure\\d+;).*");

    private ProcessStarters() {
    }

    /** @param named the types that the class names, see {@link ClassReaders#namedBy} */
    static boolean usedBy(ScannedClass type, Set<String> named) {
        return type.startsProcess || named.stream().anyMatch(ProcessStarters::isLauncher)
                || type.processNames.contains(EXEC) && named.contains(RUNTIME)
                || !type.processNames.isEmpty() && named.stream()
                        .anyMatch(name -> name.startsWith("groovy/") || name.startsWith("org/codehaus/groovy/"));
    }

    /** A call or a method reference with a static type. */
    static boolean isStart(String owner, String method) {
        return owner.equals(RUNTIME) && method.equals(EXEC);
    }

    /** A dynamic call of Groovy that has the types of its operands. */
    static boolean isDynamicStart(String method, String descriptor) {
        return GROOVY_METHODS.contains(method) && GROOVY_CALL.matcher(descriptor).matches()
                || method.equals(EXEC) && EXEC_CALL.matcher(descriptor).matches();
    }

    /** A name without the receiver: a string, or an entry of a call site table of Groovy. */
    static boolean mayBeStart(String method) {
        return method.equals(EXEC) || GROOVY_METHODS.contains(method);
    }

    private static boolean isLauncher(String name) {
        return TYPES.stream().anyMatch(type -> name.startsWith(type) && (type.endsWith("/")
                || name.length() == type.length() || name.charAt(type.length()) == '$'));
    }
}
