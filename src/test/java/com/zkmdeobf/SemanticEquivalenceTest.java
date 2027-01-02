package com.zkmdeobf;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deobfuscates every corpus set and runs the result: {@code verify: OK} only
 * says the jar is well formed, so the program output has to be compared with
 * the original's. Covers the default static mode as well as {@code --dyn};
 * the corpus is first-party code, so executing it is safe.
 */
class SemanticEquivalenceTest {

    /**
     * Static mode cannot resolve this set's reflective call sites, so it must
     * leave names alone; its entry point therefore keeps the obfuscated name.
     */
    private static final Map<String, String> STATIC_KEEPS_NAMES = Map.of("demo2-zkm27", "a.a.a");

    static Stream<Arguments> corpusSets() {
        return Stream.of(
                Arguments.of("demo1-zkm13", "com.demo.Main"),
                Arguments.of("demo1-zkm27", "com.demo.Main"),
                Arguments.of("demo2-zkm13", "com.demo2.Main"),
                Arguments.of("demo2-zkm27", "com.demo2.Main"),
                Arguments.of("demo3-zkm13", "com.demo3.App"),
                Arguments.of("demo3-zkm27", "com.demo3.App"));
    }

    @ParameterizedTest(name = "{0} static")
    @MethodSource("corpusSets")
    void staticOutputBehavesLikeOriginal(String set, String main, @TempDir Path tmp) throws Exception {
        assertSameBehaviour(set, main, tmp, false);
    }

    @ParameterizedTest(name = "{0} --dyn")
    @MethodSource("corpusSets")
    void dynamicOutputBehavesLikeOriginal(String set, String main, @TempDir Path tmp) throws Exception {
        assertSameBehaviour(set, main, tmp, true);
    }

    private static void assertSameBehaviour(String set, String main, Path tmp, boolean dyn)
            throws Exception {
        Path dir = Path.of("corpus", "jars", set);
        Path out = tmp.resolve("out.jar");
        List<String> args = new ArrayList<>(List.of(
                "-cp", TestSupport.testClasspath(), "com.zkmdeobf.Main",
                dir.resolve("obf.jar").toString(), "-o", out.toString(),
                "--map", Path.of("corpus", "changelogs", set + ".txt").toString()));
        if (dyn) args.add("--dyn");
        String log = java(tmp, args);
        assertTrue(Files.exists(out), () -> "no output jar:\n" + log);

        String expected = java(tmp, List.of("-cp", dir.resolve("original.jar").toString(), main));
        String keptName = dyn ? null : STATIC_KEEPS_NAMES.get(set);
        assertEquals(keptName != null, log.contains("ref_unresolved="), log);
        String actual = java(tmp, List.of("-cp", out.toString(), keptName != null ? keptName : main));
        assertEquals(expected, actual, () -> "deobfuscator log:\n" + log);
    }

    /** Runs a child JVM and returns its exit code followed by its console output. */
    private static String java(Path tmp, List<String> args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.addAll(args);
        Path console = Files.createTempFile(tmp, "console", ".txt");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true)
                .redirectOutput(console.toFile()).start();
        if (!p.waitFor(3, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new AssertionError("timed out: " + cmd);
        }
        try (InputStream in = Files.newInputStream(console)) {
            return "exit " + p.exitValue() + "\n"
                    + new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
