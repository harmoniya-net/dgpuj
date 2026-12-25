import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Real launches through dgpuj, of the JDK this runs on.
 *
 * <pre>java Tests &lt;dgpuj&gt; &lt;directory of the compiled tests&gt;</pre>
 *
 * `OTHER_JAVA_HOME` is a second JDK, to put on PATH. Java 8 compatible.
 */
public class Tests {
    static final String OS = System.getProperty("os.name").toLowerCase();
    static final boolean WINDOWS = OS.startsWith("windows");
    static final boolean MAC = OS.startsWith("mac");
    static final boolean LINUX = OS.startsWith("linux");
    static final boolean CI = System.getenv("CI") != null;
    static final String E_ACUTE = "café";

    /** On Java 8, `java.home` is the JDK's `jre`. */
    static final File JAVA_HOME = jdk();
    static final boolean JAVA_8 = System.getProperty("java.version").startsWith("1.");
    /** Java 8 on Windows needs dgpuj in its `bin`. */
    static final boolean BESIDE = WINDOWS && JAVA_8;

    static File dgpuj;
    /** dgpuj's `<java>`: a path, or `java` when BESIDE. */
    static String java;
    /** `Probe.class`, in a directory with a non-ASCII name. */
    static File classes;
    static File agentJar;
    /** A jar with `Probe` as its main class, alone in its directory. */
    static File probeJar;

    interface Test {
        void run() throws Exception;
    }

    static int failed;

    static void test(String name, boolean applies, Test test) {
        if (!applies) {
            System.out.println("skip  " + name);
            return;
        }
        try {
            test.run();
            System.out.println("ok    " + name);
        } catch (Throwable e) {
            failed++;
            System.out.println("FAIL  " + name);
            System.out.println("      " + String.valueOf(e.getMessage()).replace("\n", "\n      "));
        }
    }

    public static void main(String[] args) throws Exception {
        File built = new File(args[1]).getAbsoluteFile();
        // `dgpuj` for `dgpuj.exe`, as a Windows shell takes it.
        String binary = WINDOWS && !args[0].endsWith(".exe") ? args[0] + ".exe" : args[0];
        setUp(new File(binary).getCanonicalFile(), built);

        test("hands main its arguments", true, () -> {
            String out = probe(none(), "echo", "two words", E_ACUTE, "--flag").stdout();
            same(hex("two words") + "\n" + hex(E_ACUTE) + "\n" + hex("--flag"), out);
        });

        test("exits as the program does", true, () -> {
            same(7, probe(none(), "exit", "7").run().code);
            Result thrown = probe(none(), "throw").run();
            same(1, thrown.code);
            check(thrown.err.contains("boom"), thrown.toString());
        });

        test("passes a property outside ASCII", true, () -> {
            String out = probe(list("-Ddgpuj.test=" + E_ACUTE), "prop", "dgpuj.test").stdout();
            same(hex(E_ACUTE), out);
        });

        test("says what was launched", true, () -> {
            String out = probe(none(), "prop", "sun.java.command").stdout();
            same(hex("Probe prop sun.java.command"), out);
        });

        // Java 9 and later.
        test("takes module options as two words", !JAVA_8, () -> {
            List<String> vm = list(
                "--add-opens", "java.base/java.lang=ALL-UNNAMED", "--add-modules", "java.logging");
            same(hex("x"), probe(vm, "echo", "x").stdout());
        });

        // An agent loads `instrument`, which loads java.dll and jli.dll by bare
        // name. They once came from the other JDK on PATH, and lookups failed.
        test("resolves a name under an agent with another java on PATH", true, () -> {
            String other = System.getenv("OTHER_JAVA_HOME");
            check(other != null || !CI, "no second JDK: set OTHER_JAVA_HOME");
            List<String> vm = list("-javaagent:" + agentJar);
            Launch lookup = probe(vm, "lookup");
            if (other != null) {
                lookup.pathFirst(new File(other, "bin"));
            }
            same("true", lookup.stdout());
            same(hex("ran"), probe(vm, "prop", "dgpuj.agent").stdout());
        });

        test("gives main the stack -Xss asks for", true, () -> {
            same("200000", probe(list("-Xss128m"), "recurse", "200000").stdout());
            same("main", probe(none(), "thread").stdout());
        });

        test("launches a jar and a wildcard class path", true, () -> {
            same(hex("x"), dgpuj(java, "-jar", probeJar.getPath(), "echo", "x").stdout());
            String jars = new File(probeJar.getParentFile(), "*").getPath();
            same(hex("y"), dgpuj(java, "-cp", jars, "Probe", "echo", "y").stdout());
        });

        // A launcher option, which the VM would refuse.
        test("starts on the first thread when asked", MAC, () -> {
            same("1", probe(list("-XstartOnFirstThread"), "first-thread").stdout());
        });

        // Not for Java 8 on Windows, which has to be BESIDE.
        test("is the java on PATH when given the bare word", !BESIDE, () -> {
            Launch launch = dgpuj("java", "-cp", classes.getPath(), "Probe", "prop", "java.home");
            launch.pathFirst(new File(JAVA_HOME, "bin"));
            samePath(hex(System.getProperty("java.home")), launch.stdout());
        });

        // In a JDK's `bin`, dgpuj uses that JDK, whatever is on PATH.
        test("is the java it is installed beside", WINDOWS, () -> {
            File copy = new File(new File(JAVA_HOME, "bin"), "dgpuj-installed.exe");
            Files.copy(dgpuj.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            try {
                Launch launch = new Launch(list(
                    copy.getPath(), "java", "-cp", classes.getPath(), "Probe", "prop", "java.home"));
                String other = System.getenv("OTHER_JAVA_HOME");
                if (other != null) {
                    launch.pathFirst(new File(other, "bin"));
                }
                samePath(hex(System.getProperty("java.home")), launch.stdout());
            } finally {
                copy.delete();
            }
        });

        test("takes a path to java however it is written", WINDOWS && !BESIDE, () -> {
            String slashed = JAVA_HOME.getPath().replace('\\', '/') + "/bin/java";
            same(hex("w"), dgpuj(slashed, "-cp", classes.getPath(), "Probe", "echo", "w").stdout());
        });

        // The exports GPU drivers look for, and no C runtime.
        test("exports the GPU symbols and needs no runtime", WINDOWS, () -> {
            String exe = new String(Files.readAllBytes(dgpuj.toPath()), StandardCharsets.ISO_8859_1);
            check(exe.contains("NvOptimusEnablement"), "no NvOptimusEnablement");
            check(exe.contains("AmdPowerXpressRequestHighPerformance"), "no Amd symbol");
            check(!exe.toLowerCase().contains("vcruntime"), "needs a C runtime");
        });

        // A console program gets a console window, so dgpuj is a GUI one, as
        // javaw.exe is. The subsystem is 68 bytes into the optional header.
        test("opens no console window", WINDOWS, () -> {
            byte[] exe = Files.readAllBytes(dgpuj.toPath());
            int pe = (exe[0x3c] & 0xff) | (exe[0x3d] & 0xff) << 8;
            int subsystem = (exe[pe + 24 + 68] & 0xff) | (exe[pe + 24 + 69] & 0xff) << 8;
            same(2, subsystem); // IMAGE_SUBSYSTEM_WINDOWS_GUI; a console's is 3
        });

        // An antivirus is wary of a section both writable and executable, and
        // of an image at a fixed address.
        test("is laid out as an ordinary exe", WINDOWS, () -> {
            ByteBuffer exe = ByteBuffer.wrap(Files.readAllBytes(dgpuj.toPath()))
                    .order(ByteOrder.LITTLE_ENDIAN);
            int pe = exe.getInt(0x3c);
            check((exe.getShort(pe + 24 + 70) & 0x40) != 0, "no DYNAMIC_BASE");
            int sections = pe + 24 + exe.getShort(pe + 20);
            for (int i = 0; i < exe.getShort(pe + 6); i++) {
                int flags = exe.getInt(sections + 40 * i + 36);
                check((flags & 0xa0000000) != 0xa0000000, "section " + i + " is writable and executable");
            }
        });

        // Only with the NVIDIA driver loaded, and never over the caller's value.
        test("leaves a GPU variable the caller set", LINUX, () -> {
            Launch launch = probe(none(), "env", "__NV_PRIME_RENDER_OFFLOAD");
            launch.env("__NV_PRIME_RENDER_OFFLOAD", "0");
            same(hex("0"), launch.stdout());
            boolean nvidia = new File("/proc/driver/nvidia/version").exists();
            String set = probe(none(), "env", "__GLX_VENDOR_LIBRARY_NAME").stdout();
            same(hex(nvidia ? "nvidia" : "null"), set);
        });

        test("says how it is used when given nothing", !WINDOWS, () -> {
            Result nothing = new Launch(list(dgpuj.getPath())).run();
            check(nothing.code != 0 && nothing.err.contains("usage"), nothing.toString());
        });

        if (failed > 0) {
            System.out.println(failed + " failed");
            System.exit(1);
        }
    }

    static File jdk() {
        File home = new File(System.getProperty("java.home"));
        return new File(home, "bin/javac").isFile() || new File(home, "bin/javac.exe").isFile()
            ? home
            : home.getParentFile();
    }

    static void setUp(File binary, File built) throws IOException {
        File root = new File(built, "launch");
        classes = new File(root, E_ACUTE + " classes");
        File jars = new File(root, "jars");
        check(classes.mkdirs() && jars.mkdirs(), "cannot make " + root);
        Files.copy(new File(built, "Probe.class").toPath(), new File(classes, "Probe.class").toPath());

        agentJar = new File(root, "agent.jar");
        jar(agentJar, new Attributes.Name("Premain-Class"), "Agent", new File(built, "Agent.class"));
        probeJar = new File(jars, "probe.jar");
        jar(probeJar, Attributes.Name.MAIN_CLASS, "Probe", new File(built, "Probe.class"));

        String exe = WINDOWS ? ".exe" : "";
        if (BESIDE) {
            dgpuj = new File(new File(JAVA_HOME, "bin"), "dgpuj-under-test.exe");
            Files.copy(binary.toPath(), dgpuj.toPath(), StandardCopyOption.REPLACE_EXISTING);
            dgpuj.deleteOnExit();
            java = "java";
        } else {
            dgpuj = binary;
            java = new File(JAVA_HOME, "bin/java" + exe).getPath();
        }
    }

    static void jar(File to, Attributes.Name key, String value, File classFile) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(key, value);
        try (JarOutputStream out = new JarOutputStream(new FileOutputStream(to), manifest)) {
            out.putNextEntry(new JarEntry(classFile.getName()));
            out.write(Files.readAllBytes(classFile.toPath()));
            out.closeEntry();
        }
    }

    /** `dgpuj <java> [vm options] -cp <classes> Probe [args]`. */
    static Launch probe(List<String> vm, String... args) {
        List<String> command = list(dgpuj.getPath(), java);
        command.addAll(vm);
        command.addAll(list("-cp", classes.getPath(), "Probe"));
        command.addAll(Arrays.asList(args));
        return new Launch(command);
    }

    static Launch dgpuj(String... args) {
        List<String> command = list(dgpuj.getPath());
        command.addAll(Arrays.asList(args));
        return new Launch(command);
    }

    static class Launch {
        final ProcessBuilder builder;

        Launch(List<String> command) {
            builder = new ProcessBuilder(command);
            // No fallback: a launch finds Java as the test says, or fails.
            builder.environment().remove("JAVA_HOME");
        }

        void env(String key, String value) {
            builder.environment().put(key, value);
        }

        /** Puts a directory first on PATH, whatever its case on Windows. */
        void pathFirst(File dir) {
            Map<String, String> env = builder.environment();
            String key = "PATH";
            for (String name : env.keySet()) {
                if (name.equalsIgnoreCase("PATH")) {
                    key = name;
                }
            }
            String rest = env.get(key);
            env.put(key, dir.getPath() + (rest == null ? "" : File.pathSeparator + rest));
        }

        Result run() throws Exception {
            // Files, not pipes, which could fill and block.
            File out = File.createTempFile("dgpuj", ".out");
            File err = File.createTempFile("dgpuj", ".err");
            try {
                builder.redirectOutput(out).redirectError(err);
                int code = builder.start().waitFor();
                return new Result(code, read(out), read(err), builder.command());
            } finally {
                out.delete();
                err.delete();
            }
        }

        /** What it printed, having exited with 0. */
        String stdout() throws Exception {
            Result result = run();
            check(result.code == 0, result.toString());
            return result.out.trim().replace("\r\n", "\n");
        }
    }

    static class Result {
        final int code;
        final String out;
        final String err;
        final List<String> command;

        Result(int code, String out, String err, List<String> command) {
            this.code = code;
            this.out = out;
            this.err = err;
            this.command = command;
        }

        @Override
        public String toString() {
            return command + "\nexit code " + code + " (0x" + Integer.toHexString(code) + ")"
                + "\n--- stdout\n" + out + "\n--- stderr\n" + err;
        }
    }

    static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
    }

    static String hex(String s) {
        StringBuilder out = new StringBuilder();
        s.codePoints().forEach(c -> out.append(Integer.toHexString(c)).append(' '));
        return out.toString().trim();
    }

    static List<String> list(String... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    static List<String> none() {
        return new ArrayList<>();
    }

    static void check(boolean holds, String otherwise) {
        if (!holds) {
            throw new AssertionError(otherwise);
        }
    }

    static void same(Object expected, Object actual) {
        check(expected.equals(actual), "expected " + expected + "\n but got " + actual);
    }

    /** `same` for paths in hex, ignoring case on Windows. */
    static void samePath(String expected, String actual) {
        if (WINDOWS) {
            same(unhex(expected).toLowerCase(), unhex(actual).toLowerCase());
        } else {
            same(expected, actual);
        }
    }

    static String unhex(String hex) {
        StringBuilder out = new StringBuilder();
        for (String point : hex.split(" ")) {
            out.appendCodePoint(Integer.parseInt(point, 16));
        }
        return out.toString();
    }
}
