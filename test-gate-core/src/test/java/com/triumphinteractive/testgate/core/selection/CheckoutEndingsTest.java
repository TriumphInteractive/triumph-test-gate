package com.triumphinteractive.testgate.core.selection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.graph.FileContent;
import com.triumphinteractive.testgate.core.graph.LineEnding;
import com.triumphinteractive.testgate.proof.ThrowawayGit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The gate says with which line ending Git checks a file out, without checking it out. Real checkouts with the
 * attributes and settings that decide it show that the answer is the one of Git.
 */
class CheckoutEndingsTest {

    /** File extension to what {@code .gitattributes} says about it; {@code null} for no line. */
    private static final Map<String, String> ATTRIBUTES = new LinkedHashMap<>();
    /** File name to the content that the commit has. */
    private static final Map<String, String> CONTENTS = Map.of("unix", "one\ntwo\n", "windows", "one\r\ntwo\r\n",
            "single", "x", "empty", "", "mixed", "one\r\ntwo\n", "binary", "a\0b\n");

    static {
        ATTRIBUTES.put("plain", null);
        ATTRIBUTES.put("text", "text");
        ATTRIBUTES.put("auto", "text=auto");
        ATTRIBUTES.put("notext", "-text");
        ATTRIBUTES.put("lf", "text eol=lf");
        ATTRIBUTES.put("crlf", "text eol=crlf");
        ATTRIBUTES.put("autolf", "text=auto eol=lf");
        ATTRIBUTES.put("autocrlf", "text=auto eol=crlf");
        ATTRIBUTES.put("eolonly", "eol=crlf");
        ATTRIBUTES.put("macro", "binary");
        ATTRIBUTES.put("ident", "text ident");
    }

    @TempDir
    Path temp;

    @Test
    void endingIsTheOneThatACheckoutWrites() throws Exception {
        TemporaryRepository repo = new TemporaryRepository(temp.resolve("repo"));
        for (String extension : ATTRIBUTES.keySet()) {
            for (Map.Entry<String, String> content : CONTENTS.entrySet()) {
                repo.write("src/" + content.getKey() + "." + extension, content.getValue());
            }
        }
        // Without attributes and conversions, so that the commit has each content as it is here.
        repo.commit();
        StringBuilder attributes = new StringBuilder();
        ATTRIBUTES.forEach((extension, rule) -> {
            if (rule != null) {
                attributes.append("*.").append(extension).append(' ').append(rule).append('\n');
            }
        });
        repo.write(".gitattributes", attributes.toString());
        repo.git("add", ".gitattributes");
        repo.git("commit", "-q", "-m", "attributes");
        String commit = ThrowawayGit.head(repo.root);
        GitRepository git = GitRepository.open(repo.root);

        int converted = 0;
        for (String autoCrlf : List.of("false", "true", "input")) {
            for (String eol : List.of("native", "lf", "crlf")) {
                if (autoCrlf.equals("input") && eol.equals("crlf")) {
                    // Git refuses to work with these two.
                    continue;
                }
                repo.git("config", "core.autocrlf", autoCrlf);
                repo.git("config", "core.eol", eol);
                try (var files = Files.list(repo.root.resolve("src"))) {
                    for (Path file : files.toList()) {
                        Files.delete(file);
                    }
                }
                repo.git("checkout", "-q", "--", "src");
                Map<String, LineEnding> endings = git.checkoutEndings(commit);
                String setting = "core.autocrlf=" + autoCrlf + " core.eol=" + eol + ": ";
                for (String extension : ATTRIBUTES.keySet()) {
                    for (String name : CONTENTS.keySet()) {
                        String path = "src/" + name + "." + extension;
                        FileContent written = FileContent.of(repo.root.resolve(path));
                        LineEnding ending = endings.get(path);
                        if (ending != null) {
                            assertEquals(written.ending(), ending, setting + path);
                        }
                        boolean text = List.of("unix", "windows", "single", "empty").contains(name);
                        assertEquals(text, ending != null, setting + path + " is text with one kind of line ending");
                        if (name.equals("unix") && ending == LineEnding.CRLF) {
                            converted++;
                        }
                    }
                }
            }
        }
        assertTrue(converted > 10, "the checkouts did convert files: " + converted);
    }

    @Test
    void commitAndAttributesOnDiskDecideAndNotTheFilesOnDisk() throws Exception {
        TemporaryRepository repo = new TemporaryRepository(temp.resolve("repo"));
        repo.write("src/a.txt", "a\n");
        repo.write("src/link-target.txt", "t\n");
        String first = repo.commit();
        repo.write("src/a.txt", "a\r\n");
        repo.write("src/b.txt", "b\r\n");
        repo.write("src/ignored.local", "x\n");
        repo.write(".gitignore", "*.local\n");
        String second = repo.commit();
        repo.write("src/a.txt", "edited\r\nwith\nmixed endings");
        repo.write("src/untracked.txt", "u\n");
        GitRepository git = GitRepository.open(repo.root);

        assertEquals(Map.of("src/a.txt", LineEnding.LF, "src/link-target.txt", LineEnding.LF),
                new TreeMap<>(git.checkoutEndings(first)));
        Map<String, LineEnding> endings = new TreeMap<>(git.checkoutEndings(second));
        assertEquals(Map.of(".gitignore", LineEnding.LF, "src/a.txt", LineEnding.CRLF, "src/b.txt", LineEnding.CRLF,
                "src/link-target.txt", LineEnding.LF), endings, "nothing about a file that the commit does not have");

        // Not committed, and it counts: a checkout reads the attributes from the working tree.
        repo.write(".gitattributes", "src/link-target.txt text eol=crlf\n");
        assertEquals(LineEnding.CRLF, git.checkoutEndings(second).get("src/link-target.txt"));
        assertEquals("", repo.git("status", "--porcelain", "--", "src/b.txt"), "the index of the user is not touched");
    }

    @Test
    void settingThatGitCannotReadGivesNoAnswer() throws Exception {
        TemporaryRepository repo = new TemporaryRepository(temp.resolve("repo"));
        repo.write("src/a.txt", "a\n");
        String commit = repo.commit();
        GitRepository git = GitRepository.open(repo.root);
        assertFalse(git.checkoutEndings(commit).isEmpty());
        Files.writeString(repo.root.resolve(".git/config"), "[core]\n\tautocrlf = sometimes\n",
                java.nio.file.StandardOpenOption.APPEND);
        assertEquals(Map.of(), git.checkoutEndings(commit));
    }

    @Test
    void unknownAttributesAndOtherContentGiveNoAnswer() {
        assertNull(GitRepository.checkoutEnding("lf", "text=auto eol=cr", true, true));
        assertNull(GitRepository.checkoutEnding("mixed", "text", true, true));
        assertNull(GitRepository.checkoutEnding("-text", "", true, true));
        assertNull(GitRepository.checkoutEnding("", "", true, true), "a link");
        assertEquals(LineEnding.CRLF, GitRepository.checkoutEnding("lf", "", true, false));
        assertEquals(LineEnding.LF, GitRepository.checkoutEnding("lf", "", false, true));
        assertEquals(LineEnding.CRLF, GitRepository.checkoutEnding("lf", "text", false, true));
        assertEquals(LineEnding.LF, GitRepository.checkoutEnding("lf", "text=auto", true, false));
        assertEquals(LineEnding.CRLF, GitRepository.checkoutEnding("crlf", "text eol=lf", false, false));
        assertEquals(LineEnding.LF, GitRepository.checkoutEnding("none", "text eol=crlf", true, true));
    }
}
