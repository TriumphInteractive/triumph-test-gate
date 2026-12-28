package com.triumphinteractive.testgate.core.graph;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;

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
            // Makes the task for a call such as ant.exec or ant.java itself, so nothing else shows it.
            "groovy/ant/AntBuilder",
            "groovy/util/AntBuilder",
            "org/apache/maven/shared/invoker/",
            "org/apache/maven/shared/verifier/",
            "org/apache/maven/it/Verifier",
            "org/gradle/testkit/runner/",
            "org/gradle/tooling/");

    private static final String RUNTIME = "java/lang/Runtime";
    private static final String EXEC = "exec";

    /** What Groovy adds to strings, arrays, and lists. The last two exist since Groovy 6. */
    private static final Set<String> GROOVY_METHODS = Set.of("execute", "toProcessBuilder", "pipeline");

    /** A list, also one of a library, or a type that a list also has. */
    private static final String LIST = "(Ljava/lang/(Object|Iterable|Cloneable);|Ljava/io/Serializable;|Ljava/util/[^;]+;"
            + "|L[^;]+List;|Lgroovy/lang/Tuple\\d*;)";

    /**
     * Types of a dynamic call, as far as the code shows them, that can be one of these: a receiver that is a command or
     * a type that a command also has, or a closure, which passes the call on to its delegate, then no argument, a map of
     * options, or the environment and the directory. A single list, or an array of objects, can hold both of these,
     * because Groovy spreads it.
     */
    private static final Pattern GROOVY_CALL = Pattern.compile(
            "\\((Ljava/lang/(Object|String|CharSequence|Comparable|Cloneable|Iterable);|Ljava/io/Serializable;"
                    + "|Lgroovy/lang/(GString|Closure);|L[^;]+[$]_[^;]*closure\\d+;|Ljava/util/(\\w+|concurrent/\\w*(List|Queue|Deque)\\w*);"
                    + "|L[^;]+List;|Lgroovy/lang/Tuple\\d*;|\\[+(L[^;]+;|[A-Z]))"
                    + "(|\\[Ljava/lang/Object;|L[^;]+Map;|Lgroovy/util/ConfigObject;|" + LIST
                    + "|(\\[+L[^;]+;|" + LIST + ")"
                    + "(Ljava/lang/(Object|Comparable);|Ljava/io/(File|Serializable);))\\).*");

    /**
     * Names of a variable or a property of unknown type that say that it is no command and no runtime: a connection to a
     * database, a text or a statement for one, and the browser of Geb.
     */
    private static final Pattern DATABASE = Pattern.compile("(?i).*(sql|statement|stmt)");
    private static final String BROWSER = "js";

    /**
     * Receivers of a dynamic call that can be the runtime, with at least one argument. A closure passes the call on to
     * its delegate.
     */
    private static final Pattern EXEC_CALL = Pattern.compile(
            "\\((Ljava/lang/(Object|Runtime);|Lgroovy/lang/Closure;|L[^;]+[$]_[^;]*closure\\d+;).+\\).*");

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

    /** Whether a call through {@code invokedynamic} in the class starts a process. */
    static boolean hasDynamicStart(ClassNode node) {
        for (MethodNode method : node.methods) {
            Operands operands = null;
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof InvokeDynamicInsnNode call
                        && call.bsm.getOwner().startsWith("org/codehaus/groovy/")
                        && Stream.of(call.bsmArgs).anyMatch(name -> name instanceof String text && mayBeStart(text))) {
                    try {
                        operands = operands == null ? new Operands(node, method, Map.of()) : operands;
                    } catch (AnalyzerException e) {
                        return true;
                    }
                    List<Operands.Operand> of = operands.of(call);
                    if (!of.isEmpty() && isDynamicStart((String) call.bsmArgs[0], of)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** @param operands the receiver and the arguments of a dynamic call of Groovy */
    static boolean isDynamicStart(String method, List<Operands.Operand> operands) {
        Operands.Operand receiver = operands.getFirst();
        if (receiver.name() != null && receiver.type().equals(Operands.OBJECT)
                && (method.equals(EXEC) ? receiver.name().equals(BROWSER)
                        : method.equals("execute") && DATABASE.matcher(receiver.name()).matches())) {
            return false;
        }
        return isDynamicStart(method, operands.stream().map(Operands.Operand::type)
                .collect(Collectors.joining("", "(", ")")));
    }

    /** The descriptor has {@code Object} for what is not known. */
    private static boolean isDynamicStart(String method, String descriptor) {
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
