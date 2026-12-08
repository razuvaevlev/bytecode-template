package org.example;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ExampleTest {
    private static final Path SAMPLE = Path.of("src/main/resources/sample.jar");
    private static final String USAGE = "Usage: bytecode-template <input.jar> <output.json>";

    @TempDir
    Path temp;

    @Test
    void replacesExistingReportWithSampleMetricsAndPrintsMatchingConsoleSummary() throws IOException {
        Path input = Files.copy(SAMPLE, temp.resolve("archive-without-extension"));
        Path output = Files.writeString(temp.resolve("report.json"), "previous report");
        Result result = run(input.toString(), output.toString());

        assertEquals(0, result.status(), result.err());
        assertEquals("", result.err());
        assertTrue(result.out().startsWith("Project: classes=8, maxDepth=1, avgDepth=0.625, avgOverrides=0.750, "
                + "avgFields=0.875, ABC(A=6, B=35, C=7, magnitude=36.194)"), result.out());
        assertTrue(result.out().contains("Class P1: depth=1, overrides=1, fields=1, "), result.out());
        assertEquals(11, result.out().lines().count());

        var json = JsonParser.parseString(Files.readString(output)).getAsJsonObject();
        assertEquals(Set.of("project", "classes", "interfaces"), json.keySet());
        var project = json.getAsJsonObject("project");
        assertEquals(8, project.get("classCount").getAsInt());
        assertEquals(1, project.get("maxInheritanceDepth").getAsInt());
        assertEquals(0.625, project.get("averageInheritanceDepth").getAsDouble());
        assertEquals(0.75, project.get("averageOverriddenMethods").getAsDouble());
        assertEquals(0.875, project.get("averageDeclaredFields").getAsDouble());
        var abc = project.getAsJsonObject("abc");
        assertEquals(6, abc.get("assignments").getAsLong());
        assertEquals(35, abc.get("branches").getAsLong());
        assertEquals(7, abc.get("conditions").getAsLong());
        assertEquals(Math.sqrt(1310), abc.get("magnitude").getAsDouble());
        var p1 = json.getAsJsonArray("classes").asList().stream().map(value -> value.getAsJsonObject())
                .filter(row -> row.get("name").getAsString().equals("P1")).findFirst().orElseThrow();
        assertEquals(1, p1.get("inheritanceDepth").getAsInt());
        assertEquals(1, p1.get("overriddenMethods").getAsInt());
        assertEquals(1, p1.get("declaredFields").getAsInt());
    }

    @Test
    void distinguishesHelpFromInvalidArguments() {
        for (String flag : List.of("--help", "-h")) {
            assertEquals(new Result(0, USAGE + System.lineSeparator(), ""), run(flag));
        }
        for (Result result : List.of(run(), run("a", "b", "c"), run("bad\0path", "out.json"))) {
            assertEquals(2, result.status());
            assertEquals("", result.out());
            assertTrue(result.err().endsWith(USAGE + System.lineSeparator()), result.err());
        }
        assertTrue(run("bad\0path", "out.json").err().startsWith("Invalid path: "));
    }

    @Test
    void leavesPreviousReportIntactWhenInputIsMissingOrInvalid() throws IOException {
        Path output = Files.writeString(temp.resolve("report.json"), "previous report");
        Path nonZip = Files.writeString(temp.resolve("not-a-zip.jar"), "not a zip");
        Path truncated = temp.resolve("broken-class.jar");
        try (var zip = new JarOutputStream(Files.newOutputStream(truncated))) {
            zip.putNextEntry(new JarEntry("bad/Bad.class"));
            zip.write(new byte[]{(byte) 0xca, (byte) 0xfe, (byte) 0xba, (byte) 0xbe, 0, 0, 0, 65, 0, 1});
            zip.closeEntry();
        }
        for (Path input : List.of(temp.resolve("missing.jar"), nonZip, truncated)) {
            Result result = run(input.toString(), output.toString());
            assertFailure(result, "Cannot analyze JAR '" + input + "': ");
            if (input.equals(truncated)) {
                assertTrue(result.err().contains("Cannot read class entry 'bad/Bad.class'"), result.err());
            }
            assertEquals("previous report", Files.readString(output));
        }
    }

    @Test
    void rejectsUnwritableDestinationsAndDoesNotLeavePartialReports() throws IOException {
        Path input = Files.copy(SAMPLE, temp.resolve("input.jar"));
        byte[] original = Files.readAllBytes(input);
        Path directory = Files.createDirectory(temp.resolve("directory"));
        Path missingParent = temp.resolve("missing/out.json");
        for (Path output : List.of(missingParent, directory, input.getRoot(), input)) {
            Result result = run(input.toString(), output.toString());
            assertFailure(result, "Cannot write JSON report '" + output + "': ");
            if (output.equals(input)) {
                assertTrue(result.err().contains("Output must not refer to the input JAR"), result.err());
            }
        }
        assertArrayEquals(original, Files.readAllBytes(input));
        try (var paths = Files.list(temp)) {
            assertEquals(Set.of(input, directory), paths.collect(Collectors.toSet()));
        }
    }

    private static void assertFailure(Result result, String prefix) {
        assertEquals(1, result.status(), result.err());
        assertEquals("", result.out());
        assertTrue(result.err().startsWith(prefix), result.err());
    }

    private static Result run(String... args) {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        try (var stdout = new PrintStream(out, false, UTF_8); var stderr = new PrintStream(err, false, UTF_8)) {
            int status = Example.run(args, stdout, stderr);
            return new Result(status, out.toString(UTF_8), err.toString(UTF_8));
        }
    }

    private record Result(int status, String out, String err) {}
}
