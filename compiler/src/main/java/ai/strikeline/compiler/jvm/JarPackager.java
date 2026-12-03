package ai.strikeline.compiler.jvm;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.List;
import java.util.TreeMap;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

import ai.strikeline.runtime.StrikeLineRuntime;

/**
 * Writes an executable jar: the compiled strategy class plus the StrikeLine runtime classes copied from the
 * compiler's own class path, so the result runs with {@code java -jar Strategy.jar}.
 */
public final class JarPackager {

    /** Packages the runtime needs: the runtime itself and the {@code .slbc} reader for the embedded module. */
    private static final List<String> RUNTIME_PACKAGES = List.of("ai/strikeline/runtime/",
            "ai/strikeline/compiler/bytecode/");

    private JarPackager() {
    }

    public static void write(Path jar, String className, byte[] classBytes, String createdBy) throws IOException {
        Manifest manifest = new Manifest();
        Attributes attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.put(Attributes.Name.MAIN_CLASS, className);
        attributes.put(new Attributes.Name("Created-By"), createdBy);

        TreeMap<String, byte[]> entries = runtimeClasses();
        entries.put(className.replace('.', '/') + ".class", classBytes);

        try (OutputStream file = Files.newOutputStream(jar); JarOutputStream out = new JarOutputStream(file, manifest)) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new JarEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
    }

    private static TreeMap<String, byte[]> runtimeClasses() throws IOException {
        Path location;
        try {
            location = Path.of(StrikeLineRuntime.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | NullPointerException e) {
            throw new IOException("Cannot locate the StrikeLine runtime classes", e);
        }
        TreeMap<String, byte[]> classes = new TreeMap<>();
        if (Files.isDirectory(location)) {
            try (Stream<Path> files = Files.walk(location)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    String name = location.relativize(file).toString().replace('\\', '/');
                    if (isRuntimeClass(name)) {
                        classes.put(name, Files.readAllBytes(file));
                    }
                }
            }
        } else {
            try (JarFile jar = new JarFile(location.toFile())) {
                Enumeration<JarEntry> all = jar.entries();
                while (all.hasMoreElements()) {
                    JarEntry entry = all.nextElement();
                    if (isRuntimeClass(entry.getName())) {
                        try (InputStream in = jar.getInputStream(entry)) {
                            classes.put(entry.getName(), in.readAllBytes());
                        }
                    }
                }
            }
        }
        if (!classes.containsKey("ai/strikeline/runtime/StrikeLineRuntime.class")) {
            throw new IOException("StrikeLine runtime classes not found in " + location);
        }
        return classes;
    }

    private static boolean isRuntimeClass(String name) {
        return name.endsWith(".class") && RUNTIME_PACKAGES.stream().anyMatch(name::startsWith);
    }
}
