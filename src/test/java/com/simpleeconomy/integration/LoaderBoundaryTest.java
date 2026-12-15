package com.simpleeconomy.integration;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Source scan of docs/contracts.md section 0: loader types stay in the adapter packages, and there are no mixins. */
class LoaderBoundaryTest {

    private static final Pattern LOADER = Pattern.compile("\\b(?:net\\.minecraft|net\\.neoforged|net\\.fabricmc|com\\.mojang)\\.");
    private static final Pattern MIXIN = Pattern.compile("\\borg\\.spongepowered\\.|@Mixin\\b");
    private static final Pattern DIRECTIVE = Pattern.compile("/[/*][?$~]");
    private static final Pattern COMMENT_OR_LITERAL = Pattern.compile(
            "(\"\"\"[\\s\\S]*?\"\"\"|\"(?:[^\"\\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\n]++|\\\\.)*+')"
                    + "|//[^\\n]*+|/\\*[\\s\\S]*?\\*/");

    private static final List<String> ADAPTER_PACKAGES = List.of("ui/", "command/", "migration/");
    private static final String ENTRY_POINT = "SimpleEconomy.java";

    private final Path root = projectRoot();
    private final Path sources = root.resolve("src/main/java/com/simpleeconomy");

    @Test
    void loaderTypesStayInAdapterPackages() {
        List<String> violations = new ArrayList<>();
        int pure = 0;
        for (Path file : files(sources)) {
            String name = sources.relativize(file).toString().replace('\\', '/');
            if (name.equals(ENTRY_POINT) || ADAPTER_PACKAGES.stream().anyMatch(name::startsWith)) {
                continue;
            }
            pure++;
            String source = read(file);
            violations.addAll(matches(name, source, LOADER));
            // Inactive Stonecutter branches are comments here, so pure packages may not have any.
            violations.addAll(matchingLines(name, source, DIRECTIVE));
        }
        assertTrue(pure > 0, "no pure sources found under " + sources);
        assertFalse(matches(ENTRY_POINT, read(sources.resolve(ENTRY_POINT)), LOADER).isEmpty(),
                "the scan no longer detects the entry point's loader imports");
        assertEquals(List.of(), violations,
                "loader types or Stonecutter directives outside ui, command, migration and SimpleEconomy");
    }

    @Test
    void shipsNoMixins() {
        List<String> violations = new ArrayList<>();
        for (Path file : files(root.resolve("src/main/java"))) {
            violations.addAll(matches(root.relativize(file).toString(), read(file), MIXIN));
        }
        for (Path file : files(root.resolve("src/main/resources"))) {
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.contains("mixin") || name.endsWith(".toml") && read(file).contains("[[mixins]]")
                    || name.equals("manifest.mf") && read(file).contains("MixinConfigs")) {
                violations.add(root.relativize(file).toString());
            }
        }
        for (String script : List.of("build.gradle", "fabric.gradle", "neoforge.gradle")) {
            if (read(root.resolve(script)).toLowerCase(Locale.ROOT).contains("mixin")) {
                violations.add(script);
            }
        }
        if (read(root.resolve("src/main/resources/fabric.mod.json")).contains("\"mixins\"")) {
            violations.add("src/main/resources/fabric.mod.json");
        }
        assertEquals(List.of(), violations, "mixins are not allowed");
    }

    @Test
    void scanSeesCodeButNotComments() {
        String source = """
                // import net.minecraft.A;
                /* import net.neoforged.B; */
                String url = "https://example.invalid"; net.minecraft.C c;
                import static com.mojang.D.e;
                """;
        assertEquals(List.of("x:3", "x:4"), matches("x", source, LOADER));
    }

    @Test
    void scanDetectsFabricLoaderTypes() {
        assertEquals(List.of("x:1"), matches("x", "import net.fabricmc.api.ModInitializer;", LOADER));
    }

    @Test
    void scanDetectsStonecutterDirectives() {
        String source = """
                //? if fabric {
                /*import net.fabricmc.api.ModInitializer;
                *///?}
                run(); /*?}*/
                //$ swap
                // a plain comment?
                """;
        assertEquals(List.of("x:1", "x:3", "x:4", "x:5"), matchingLines("x", source, DIRECTIVE));
    }

    private static List<String> matches(String name, String source, Pattern pattern) {
        // Comments are blanked but keep their newlines, so reported line numbers stay exact.
        String code = COMMENT_OR_LITERAL.matcher(source).replaceAll(result -> Matcher.quoteReplacement(
                result.group(1) != null ? result.group(1) : result.group().replaceAll("[^\\n]", "")));
        return matchingLines(name, code, pattern);
    }

    private static List<String> matchingLines(String name, String text, Pattern pattern) {
        List<String> found = new ArrayList<>();
        String[] lines = text.split("\n");
        for (int i = 0; i < lines.length; i++) {
            if (pattern.matcher(lines[i]).find()) {
                found.add(name + ":" + (i + 1));
            }
        }
        return found;
    }

    private static Path projectRoot() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve("settings.gradle"))
                    && Files.isDirectory(dir.resolve("src/main/java/com/simpleeconomy"))) {
                return dir;
            }
        }
        throw new IllegalStateException("project root not found above " + Path.of("").toAbsolutePath());
    }

    private static List<Path> files(Path directory) {
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
