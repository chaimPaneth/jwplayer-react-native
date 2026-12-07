package com.jwplayer.rnjwplayer.session;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * A resume target belongs to the post it was armed for. When an item loaded with a start position
 * was left before its resume seek was applied, the target stayed armed: the next item's load was
 * then treated as a resume, its position lookup returned the left item's position, and React's own
 * start for the new item was refused because React names the post while the item is keyed by its
 * JW media id.
 *
 * The rule's method is extracted from the production helper and run in a plain-JVM harness, so the
 * fixtures exercise the shipped code. Source assertions pin where the rule is applied.
 *
 * Run from the repo root:
 *   javac -d <out> android/src/test/java/com/jwplayer/rnjwplayer/session/ResumeTargetRegressionTest.java
 *   java -cp <out> com.jwplayer.rnjwplayer.session.ResumeTargetRegressionTest .
 */
public final class ResumeTargetRegressionTest {

    private static final String HELPER =
            "android/src/main/java/com/jwplayer/rnjwplayer/session/RNJWMediaSessionHelper.java";

    private static final String HARNESS = String.join("\n",
            "final class JWLog {",
            "    static void d(String tag, String message) { }",
            "}",
            "public final class ResumeTargetHarness {",
            "    static final String TAG = \"test\";",
            "    /* PRODUCTION_MEMBERS */",
            "    static int passed = 0;",
            "    static int failed = 0;",
            "    static void check(String name, boolean ok) {",
            "        if (ok) { passed++; } else { failed++; System.out.println(\"FAIL \" + name); }",
            "    }",
            "    static void arm(Long ms, String postId) {",
            "        pendingSeekMs = ms;",
            "        pendingSeekPostId = postId;",
            "        pendingSeekApplied = false;",
            "    }",
            "    public static void main(String[] args) {",
            "        arm(613_000L, \"197113\");",
            "        dropResumeTargetOfItemLeft(\"197113\", \"62893\");",
            "        check(\"TARGET_OF_ITEM_LEFT_DROPPED\", pendingSeekMs == null && pendingSeekPostId == null",
            "                && pendingSeekApplied);",
            "        arm(345_000L, \"197113\");",
            "        dropResumeTargetOfItemLeft(\"62893\", \"197113\");",
            "        check(\"CAR_SELECTION_TARGET_KEPT\", Long.valueOf(345_000L).equals(pendingSeekMs)",
            "                && \"197113\".equals(pendingSeekPostId) && !pendingSeekApplied);",
            "        arm(613_000L, \"197113\");",
            "        dropResumeTargetOfItemLeft(\"197113\", \"197113\");",
            "        check(\"SAME_POST_RELOAD_KEPT\", Long.valueOf(613_000L).equals(pendingSeekMs));",
            "        arm(613_000L, \"197113\");",
            "        dropResumeTargetOfItemLeft(\"197113\", null);",
            "        check(\"UNKNOWN_INCOMING_KEPT\", Long.valueOf(613_000L).equals(pendingSeekMs));",
            "        dropResumeTargetOfItemLeft(null, \"62893\");",
            "        check(\"UNKNOWN_LEFT_KEPT\", Long.valueOf(613_000L).equals(pendingSeekMs));",
            "        arm(120_000L, null);",
            "        dropResumeTargetOfItemLeft(\"197113\", \"62893\");",
            "        check(\"RECOVERY_TARGET_KEPT\", Long.valueOf(120_000L).equals(pendingSeekMs));",
            "        arm(null, null);",
            "        dropResumeTargetOfItemLeft(\"197113\", \"62893\");",
            "        check(\"NOTHING_ARMED_NOTHING_CHANGED\", pendingSeekMs == null && !pendingSeekApplied);",
            "        System.out.println(\"passed=\" + passed + \"  failed=\" + failed);",
            "        if (failed > 0) { throw new AssertionError(failed + \" resume-target fixtures failed\"); }",
            "    }",
            "}");

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".");
        Path helper = root.resolve(HELPER);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("Run with a JDK, not a JRE");
        }
        Map<String, String> members = new LinkedHashMap<>();
        for (String name : Arrays.asList("pendingSeekMs", "pendingSeekPostId", "pendingSeekApplied",
                "dropResumeTargetOfItemLeft")) {
            members.put(name, null);
        }
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
            JavacTask task = (JavacTask) compiler.getTask(null, files, null,
                    Collections.singletonList("-proc:none"), null,
                    files.getJavaFileObjects(helper.toFile()));
            for (CompilationUnitTree unit : task.parse()) {
                for (Tree declaration : unit.getTypeDecls()) {
                    if (!(declaration instanceof ClassTree)) {
                        continue;
                    }
                    for (Tree member : ((ClassTree) declaration).getMembers()) {
                        if (member instanceof MethodTree) {
                            String name = ((MethodTree) member).getName().toString();
                            if (members.containsKey(name)) {
                                members.put(name, member.toString());
                            }
                        } else if (member instanceof VariableTree) {
                            String name = ((VariableTree) member).getName().toString();
                            if (members.containsKey(name)) {
                                members.put(name, member.toString() + ";");
                            }
                        }
                    }
                }
            }
        }
        for (Map.Entry<String, String> entry : members.entrySet()) {
            if (entry.getValue() == null) {
                throw new AssertionError("Production member missing: " + entry.getKey());
            }
        }

        String helperSrc = read(helper);
        int sourceFailures = 0;
        sourceFailures += source("SRC_TRACK_SWITCH_DROPS_THE_LEFT_TARGET",
                helperSrc.contains("unresumedItemPostId = null;\n"
                        + "                dropResumeTargetOfItemLeft(postIdOfItem(lastPlaylistItemMediaId), itemPostId);"));
        sourceFailures += source("SRC_REACT_LOAD_MATCHES_BY_POST",
                helperSrc.contains("|| lastLoadIntentMediaId.equals(itemPostId));"));

        Path output = Files.createTempDirectory("resume-target-test-");
        Path generated = output.resolve("ResumeTargetHarness.java");
        Files.write(generated, HARNESS.replace("/* PRODUCTION_MEMBERS */",
                String.join("\n", members.values())).getBytes(StandardCharsets.UTF_8));
        int result = compiler.run(null, null, null, "-d", output.toString(), generated.toString());
        if (result != 0) {
            throw new AssertionError("Production-member harness compilation failed: " + result);
        }
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[] {output.toUri().toURL()})) {
            Class<?> test = loader.loadClass("ResumeTargetHarness");
            test.getMethod("main", String[].class).invoke(null, (Object) new String[0]);
        }
        System.out.println("source assertions: " + (2 - sourceFailures) + "/2");
        if (sourceFailures > 0) {
            throw new AssertionError(sourceFailures + " source assertions failed");
        }
    }

    private static String read(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static int source(String name, boolean ok) {
        if (!ok) {
            System.out.println("FAIL " + name);
        }
        return ok ? 0 : 1;
    }
}
