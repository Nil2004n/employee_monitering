import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Builds a development package for the machine it runs on, with a bundled Java
 * runtime (jpackage app image): run from the repository root with a JDK 21+:
 *
 *   java scripts/Package.java
 *
 * No installer, signing or notarization. Output: dist/keyring-agent-VERSION-OS-ARCH/
 * plus an archive of it. Nothing outside target/ and dist/ is changed.
 */
public class Package {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    static final boolean MAC = System.getProperty("os.name").startsWith("Mac");
    /** JDK modules the app uses, including those JavaFX needs. */
    static final String MODULES = "java.base,java.desktop,java.logging,java.management,"
            + "java.net.http,java.xml,jdk.httpserver,jdk.management,jdk.net,jdk.crypto.ec,"
            + "jdk.unsupported";

    /** A build that cannot run (no Maven, Maven failed) is an expected failure: one clear line and exit 1, not a stack trace. */
    public static void main(String[] args) throws Exception {
        try {
            build();
        } catch (IllegalStateException e) {
            System.err.println("package build failed: " + e.getMessage());
            System.exit(1);
        }
    }

    static void build() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        if (!Files.isRegularFile(root.resolve("pom.xml"))) {
            throw new IllegalStateException("run from the repository root");
        }
        String pom = Files.readString(root.resolve("pom.xml"));
        String version = pom.split("<artifactId>keyring-agent</artifactId>")[1]
                .split("<version>")[1].split("</version>")[0].trim();
        String os = WINDOWS ? "windows" : MAC ? "macos" : "linux";
        String arch = System.getProperty("os.arch").replace("amd64", "x86_64");
        String mvn = maven();
        run(root, mvn, "-q", "-DskipTests", "clean", "package");

        Path input = root.resolve("target/package-input");
        run(root, mvn, "-q", "dependency:copy-dependencies", "-DincludeScope=runtime",
                "-DoutputDirectory=" + input);
        Files.copy(root.resolve("target/keyring-agent-" + version + ".jar"),
                input.resolve("keyring-agent.jar"), StandardCopyOption.REPLACE_EXISTING);
        // JavaFX goes on the module path; the empty platform-neutral jars are dropped.
        Path javafx = Files.createDirectories(input.resolve("javafx"));
        try (Stream<Path> jars = Files.list(input)) {
            for (Path jar : jars.toList()) {
                String name = jar.getFileName().toString();
                if (name.startsWith("javafx-") && name.matches("javafx-\\w+-[\\d.]+-.+\\.jar")) {
                    Files.move(jar, javafx.resolve(name));
                } else if (name.startsWith("javafx-") && name.endsWith(".jar")) {
                    Files.delete(jar);
                }
            }
        }

        Path ui = root.resolve("target/keyring-ui.properties");
        Files.writeString(ui, "main-class=com.keyring.ui.MainApp\n"
                + "java-options=--enable-native-access=javafx.graphics "
                + "--module-path=$APPDIR/javafx --add-modules=javafx.controls\n"
                + (WINDOWS ? "win-console=false\n" : ""));

        String name = "keyring-agent-" + version + "-" + os + "-" + arch;
        Path dist = root.resolve("dist");
        Path staging = root.resolve("target/app-image");
        delete(staging);
        deleteOrEmpty(dist.resolve(name));
        Files.createDirectories(dist);
        List<String> jpackage = new ArrayList<>(List.of(tool("jpackage"),
                "--type", "app-image", "--name", "keyring", "--dest", staging.toString(),
                "--input", input.toString(), "--main-jar", "keyring-agent.jar",
                "--main-class", "com.keyring.cli.Main",
                "--app-version", version.replaceAll("-.*", "").replaceFirst("^0\\.", "1."),
                "--add-modules", MODULES,
                // Keeps bin/java: the agent is started with the bundled runtime.
                "--jlink-options", "--strip-debug --no-man-pages --no-header-files",
                "--add-launcher", "keyring-ui=" + ui));
        if (WINDOWS) {
            jpackage.add("--win-console");
        }
        run(root, jpackage.toArray(String[]::new));

        Path image;
        try (Stream<Path> made = Files.list(staging)) {
            image = made.findFirst().orElseThrow();
        }
        Path out = Files.createDirectories(dist.resolve(name));
        Files.move(image, out.resolve(image.getFileName()));
        Files.copy(root.resolve("config/keyring.sample.properties"),
                out.resolve("keyring.sample.properties"));
        String launcher = MAC ? "keyring.app/Contents/MacOS/keyring" : WINDOWS ? "keyring\\keyring.exe"
                : "keyring/bin/keyring";
        Files.writeString(out.resolve("README.txt"), """
                KeyRing agent %s - %s %s development package (unsigned, not an installer)
                Bundled Java runtime; no system Java needed.

                Command line : %s
                Window       : the keyring-ui launcher beside it

                Install  : move this folder to a permanent location, then
                           <launcher> agent install     (start at login)
                           <launcher> agent start       (start now)
                Stop     : <launcher> agent stop
                Upgrade  : agent stop, replace this folder at the same path, agent start.
                Uninstall: <launcher> agent stop && <launcher> agent uninstall, delete folder.

                Settings, unsent records and sign-in live in ~/.keyring-agent and the OS key
                store. Upgrade and uninstall never delete them. Do not remove either while
                records are waiting to upload; see the repository README.
                Linux needs libsecret-tools and an unlocked desktop keyring; X11 session.
                """.formatted(version, os, arch, launcher));
        if (WINDOWS) {
            run(dist, "tar", "-a", "-c", "-f", name + ".zip", name);
        } else {
            run(dist, "tar", "-czf", name + ".tar.gz", name);
        }
        System.out.println("package ready: " + out);
    }

    static String maven() {
        String name = WINDOWS ? "mvn.cmd" : "mvn";
        String override = System.getenv("MVN");
        if (override != null) {
            return override;
        }
        for (String dir : System.getenv("PATH").split(File.pathSeparator)) {
            if (Files.isRegularFile(Path.of(dir, name))) {
                return Path.of(dir, name).toString();
            }
        }
        Path wrapper = Path.of(System.getProperty("user.home"),
                ".m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin", name);
        if (Files.isRegularFile(wrapper)) {
            return wrapper.toString();
        }
        throw new IllegalStateException("Maven not found: add it to PATH or set MVN");
    }

    static String tool(String name) {
        return Path.of(System.getProperty("java.home"), "bin", name + (WINDOWS ? ".exe" : ""))
                .toString();
    }

    static void run(Path dir, String... command) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(command).directory(dir.toFile()).inheritIO();
        pb.environment().put("JAVA_HOME", System.getProperty("java.home"));
        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            throw new IllegalStateException("cannot start " + command[0] + " (" + e.getMessage() + "); is Maven installed? set MVN to its full path");
        }
        int exit = process.waitFor();
        if (exit != 0) {
            throw new IllegalStateException(command[0] + " failed with exit " + exit);
        }
    }

    /**
     * Like {@link #delete}, but a folder that cannot itself be removed (on Windows: another program's current folder, or an open Explorer window) is accepted
     * once it is empty: the new package is then created inside it.
     */
    static void deleteOrEmpty(Path path) throws IOException {
        try {
            delete(path);
        } catch (IOException e) {
            if (Files.isDirectory(path)) {
                try (Stream<Path> left = Files.list(path)) {
                    if (left.findAny().isEmpty()) {
                        return;
                    }
                }
            }
            throw e;
        }
    }

    static void delete(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                file.toFile().setWritable(true);
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
