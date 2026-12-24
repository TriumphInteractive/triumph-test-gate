package com.triumphinteractive.testgate.grails;

import java.nio.file.Path;
import java.util.regex.Pattern;

/** Names of the classes that Grails creates for GSP files. */
public final class GspClassNames {

    private static final Pattern NOT_A_WORD_CHARACTER = Pattern.compile("[^\\w\\d]");

    private GspClassNames() {
    }

    /**
     * The class name that {@code GroovyPagesTemplateEngine} gives to a page that it compiles at run time. That is what
     * tests execute in a project directory, even if precompiled pages are on the class path. The name contains the
     * absolute path of the file, so a recording has to translate it before it leaves the machine.
     */
    public static String runtimeClassName(Path gspFile) {
        String path = gspFile.toAbsolutePath().toString();
        return NOT_A_WORD_CHARACTER.matcher(path.startsWith("/") ? path.substring(1) : path).replaceAll("_");
    }
}
