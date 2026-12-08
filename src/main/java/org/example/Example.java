package org.example;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.AnalysisReport.Abc;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.example.JarAnalyzer.errorDetail;

public class Example {
    private static final String USAGE = "Usage: bytecode-template <input.jar> <output.json>";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static void main(String[] args) {
        int status = run(args, System.out, System.err);
        if (status != 0) {
            System.exit(status);
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 1 && (args[0].equals("--help") || args[0].equals("-h"))) {
            out.println(USAGE);
            return 0;
        }
        if (args.length != 2) {
            err.println(USAGE);
            return 2;
        }

        Path input;
        Path output;
        try {
            input = Path.of(args[0]);
            output = Path.of(args[1]);
        } catch (InvalidPathException error) {
            err.println("Invalid path: " + errorDetail(error));
            err.println(USAGE);
            return 2;
        }

        AnalysisReport report;
        try {
            report = JarAnalyzer.analyze(input);
        } catch (IOException error) {
            err.printf("Cannot analyze JAR '%s': %s%n", args[0], errorDetail(error));
            return 1;
        }
        try {
            writeJson(input, output, report);
        } catch (IOException error) {
            err.printf("Cannot write JSON report '%s': %s%n", args[1], errorDetail(error));
            return 1;
        }
        printReport(out, report);
        return 0;
    }

    private static void writeJson(Path input, Path output, AnalysisReport report) throws IOException {
        if (Files.exists(output) && Files.isSameFile(input, output)) {
            throw new IOException("Output must not refer to the input JAR");
        }
        Path target = output.toAbsolutePath();
        Path parent = target.getParent();
        if (parent == null) {
            throw new IOException("Output must be a file");
        }
        Path temporary = Files.createTempFile(parent, ".bytecode-report-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary, UTF_8)) {
                var json = GSON.newJsonWriter(writer);
                GSON.getAdapter(AnalysisReport.class).write(json, report);
                writer.write('\n');
            }
            try {
                Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(temporary, target, REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException error) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupError) {
                error.addSuppressed(cleanupError);
            }
            throw error;
        }
    }

    private static void printReport(PrintStream out, AnalysisReport report) {
        var project = report.project();
        out.printf(Locale.ROOT, "Project: classes=%d, maxDepth=%d, avgDepth=%.3f, avgOverrides=%.3f, avgFields=%.3f, %s%n",
                project.classCount(), project.maxInheritanceDepth(), project.averageInheritanceDepth(),
                project.averageOverriddenMethods(), project.averageDeclaredFields(), formatAbc(project.abc()));
        for (var type : report.classes()) {
            out.printf(Locale.ROOT, "Class %s: depth=%d, overrides=%d, fields=%d, %s%n",
                    type.name(), type.inheritanceDepth(), type.overriddenMethods(), type.declaredFields(),
                    formatAbc(type.abc()));
        }
        for (var type : report.interfaces()) {
            out.printf(Locale.ROOT, "Interface %s: %s%n", type.name(), formatAbc(type.abc()));
        }
    }

    private static String formatAbc(Abc abc) {
        return String.format(Locale.ROOT, "ABC(A=%d, B=%d, C=%d, magnitude=%.3f)",
                abc.assignments(), abc.branches(), abc.conditions(), abc.magnitude());
    }
}
