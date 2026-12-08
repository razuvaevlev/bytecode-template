package org.example;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.example.AnalysisReport.Abc;
import org.example.AnalysisReport.ClassMetrics;
import org.example.AnalysisReport.InterfaceMetrics;
import org.example.AnalysisReport.ProjectMetrics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class JarAnalyzerTest {
    private static final String BASE = "org/example/fixtures/base/";
    private static final String CLIENT = "org/example/fixtures/client/";
    private static final String OBJECT = "java/lang/Object";

    @TempDir
    Path temp;

    @Test
    void countsInstructionsInAllMethodBodiesAndKeepsInterfacesOutOfClassAverages() throws IOException {
        byte[] withCode = interfaceWithCode();
        var report = JarAnalyzer.analyze(jar("opcodes.jar", Map.of(
                "demo/Opcodes.class", opcodeClass(), "demo/WithCode.class", withCode)));

        assertEquals(new ProjectMetrics(1, 0, 0, 0, 2, abc(6, 5, 5, Math.sqrt(86))), report.project());
        assertEquals(List.of(new ClassMetrics("demo.Opcodes", 0, 0, 2, abc(5, 5, 5, Math.sqrt(75)))),
                report.classes());
        assertEquals(List.of(new InterfaceMetrics("demo.WithCode", abc(1, 0, 0, 1))), report.interfaces());

        var interfaceOnly = JarAnalyzer.analyze(jar("interface-only.jar", Map.of("demo/WithCode.class", withCode)));
        assertEquals(new ProjectMetrics(0, 0, 0, 0, 0, abc(1, 0, 0, 1)), interfaceOnly.project());
        assertEquals(List.of(), interfaceOnly.classes());
        assertEquals(report.interfaces(), interfaceOnly.interfaces());
    }

    @Test
    void countsOnlyAccessibleOverridesIncludingDiamondAndCompilerBridges() throws IOException {
        byte[] base = fixture(BASE, "Base");
        byte[] child = fixture(CLIENT, "Types$Child");
        var report = JarAnalyzer.analyze(jar("hierarchy.jar", Map.of(
                BASE + "Base.class", base,
                "extra/prefix/" + BASE + "Base$Local.class", fixture(BASE, "Base$Local"),
                CLIENT + "Types$Middle.class", fixture(CLIENT, "Types$Middle"),
                CLIENT + "Types$Child.class", child,
                BASE + "Root.class", fixture(BASE, "Root"),
                BASE + "Left.class", fixture(BASE, "Left"),
                BASE + "Right.class", fixture(BASE, "Right"),
                BASE + "Converter.class", fixture(BASE, "Converter"))));

        assertEquals(List.of("org.example.fixtures.base.Base", "org.example.fixtures.base.Base$Local",
                        "org.example.fixtures.client.Types$Child", "org.example.fixtures.client.Types$Middle"),
                report.classes().stream().map(ClassMetrics::name).toList());
        assertEquals(List.of(0, 1, 2, 1), report.classes().stream().map(ClassMetrics::inheritanceDepth).toList());
        assertEquals(List.of(0, 1, 4, 0), report.classes().stream().map(ClassMetrics::overriddenMethods).toList());
        assertEquals(List.of(2, 0, 1, 0), report.classes().stream().map(ClassMetrics::declaredFields).toList());
        assertEquals(List.of("org.example.fixtures.base.Converter", "org.example.fixtures.base.Left",
                        "org.example.fixtures.base.Right", "org.example.fixtures.base.Root"),
                report.interfaces().stream().map(InterfaceMetrics::name).toList());
        assertEquals(2, report.project().maxInheritanceDepth());
        assertEquals(1.0, report.project().averageInheritanceDepth());
        assertEquals(1.25, report.project().averageOverriddenMethods());
        assertEquals(0.75, report.project().averageDeclaredFields());

        var incomplete = JarAnalyzer.analyze(jar("incomplete.jar", Map.of(
                BASE + "Base.class", base, CLIENT + "Types$Child.class", child)));
        assertEquals(List.of(0, 0), incomplete.classes().stream().map(ClassMetrics::inheritanceDepth).toList());
        assertEquals(List.of(0, 0), incomplete.classes().stream().map(ClassMetrics::overriddenMethods).toList());
    }

    @Test
    void includesEnumsAndRecordsAndTheirCompilerGeneratedFields() throws IOException {
        var report = JarAnalyzer.analyze(jar("types.jar", Map.of(
                CLIENT + "Types$StandaloneEnum.class", fixture(CLIENT, "Types$StandaloneEnum"),
                CLIENT + "Types$StandaloneRecord.class", fixture(CLIENT, "Types$StandaloneRecord"))));

        assertEquals(List.of("org.example.fixtures.client.Types$StandaloneEnum",
                        "org.example.fixtures.client.Types$StandaloneRecord"),
                report.classes().stream().map(ClassMetrics::name).toList());
        assertEquals(List.of(2, 1), report.classes().stream().map(ClassMetrics::declaredFields).toList());
    }

    @Test
    void skipsDescriptorsMetadataVersionedClassesAndNestedJars() throws IOException {
        byte[] bogus = {1, 2, 3};
        var report = JarAnalyzer.analyze(jar("empty.jar", Map.of(
                "module-info.class", bogus, "x/package-info.class", bogus,
                "META-INF/versions/21/x/A.class", bogus, "__MACOSX/._A.class", bogus,
                "x/._B.class", bogus, "some/nested.jar", bogus,
                "renamed.class", headerClass("x/package-info", OBJECT))));

        assertEquals(new ProjectMetrics(0, 0, 0, 0, 0, abc(0, 0, 0, 0)), report.project());
        assertEquals(List.of(), report.classes());
        assertEquals(List.of(), report.interfaces());
    }

    @Test
    void rejectsCyclicInheritance() throws IOException {
        Path input = jar("cycles.jar", Map.of("A.class", headerClass("A", "B"),
                "B.class", headerClass("B", "A")));
        var error = assertThrows(IOException.class, () -> JarAnalyzer.analyze(input));
        assertEquals("Cyclic inheritance in archive", error.getMessage());
    }

    @Test
    void rejectsDuplicateInternalNamesAcrossDistinctEntryPaths() throws IOException {
        byte[] type = headerClass("A", OBJECT);
        Path input = jar("duplicates.jar", Map.of("one/A.class", type, "two/A.class", type));
        var error = assertThrows(IOException.class, () -> JarAnalyzer.analyze(input));
        assertTrue(error.getMessage().startsWith("Duplicate class 'A' in entry '"), error.getMessage());
    }

    private Path jar(String filename, Map<String, byte[]> entries) throws IOException {
        Path path = temp.resolve(filename);
        try (var jar = new JarOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                jar.putNextEntry(new JarEntry(entry.getKey()));
                jar.write(entry.getValue());
                jar.closeEntry();
            }
        }
        return path;
    }

    private static byte[] fixture(String prefix, String type) throws IOException {
        String resource = "/" + prefix + type + ".class";
        try (var input = JarAnalyzerTest.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("Missing fixture: " + resource);
            }
            return input.readAllBytes();
        }
    }

    private static Abc abc(long assignments, long branches, long conditions, double magnitude) {
        return new Abc(assignments, branches, conditions, magnitude);
    }

    private static byte[] headerClass(String name, String parent) {
        var writer = new ClassWriter(0);
        writer.visit(V21, ACC_PUBLIC | ACC_SUPER, name, null, parent, null);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] interfaceWithCode() {
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(V21, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT, "demo/WithCode", null, OBJECT, null);
        writer.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "VALUE", "I", null, 2).visitEnd();
        var method = begin(writer, ACC_PUBLIC, "example", "()V");
        method.visitInsn(ICONST_2);
        method.visitVarInsn(ISTORE, 1);
        finishVoid(method);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] opcodeClass() {
        String owner = "demo/Opcodes";
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(V21, ACC_PUBLIC | ACC_SUPER, owner, null, OBJECT, new String[]{"demo/WithCode"});
        writer.visitField(0, "instance", "I", null, null).visitEnd();
        writer.visitField(ACC_STATIC | ACC_SYNTHETIC, "generated", "I", null, null).visitEnd();

        var constructor = begin(writer, ACC_PUBLIC, "<init>", "()V");
        constructor.visitVarInsn(ALOAD, 0);
        constructor.visitMethodInsn(INVOKESPECIAL, OBJECT, "<init>", "()V", false);
        finishVoid(constructor);

        var initializer = begin(writer, ACC_STATIC, "<clinit>", "()V");
        initializer.visitMethodInsn(INVOKESTATIC, "java/lang/System", "nanoTime", "()J", false);
        initializer.visitVarInsn(LSTORE, 0);
        finishVoid(initializer);

        var method = begin(writer, ACC_PUBLIC | ACC_STATIC, "measure", "(Ljava/lang/Runnable;)V");
        method.visitInsn(ICONST_0);
        method.visitVarInsn(ISTORE, 1);
        method.visitInsn(FCONST_0);
        method.visitVarInsn(FSTORE, 2);
        method.visitInsn(DCONST_0);
        method.visitVarInsn(DSTORE, 3);
        method.visitVarInsn(ALOAD, 0);
        method.visitVarInsn(ASTORE, 5);
        method.visitIincInsn(1, 3);

        method.visitVarInsn(ALOAD, 5);
        method.visitMethodInsn(INVOKEVIRTUAL, OBJECT, "toString", "()Ljava/lang/String;", false);
        method.visitInsn(POP);
        method.visitVarInsn(ALOAD, 0);
        method.visitMethodInsn(INVOKEINTERFACE, "java/lang/Runnable", "run", "()V", true);
        method.visitLdcInsn("text");
        method.visitInvokeDynamicInsn("makeConcat", "(Ljava/lang/String;)Ljava/lang/String;",
                new Handle(H_INVOKESTATIC, "java/lang/invoke/StringConcatFactory", "makeConcat",
                        "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;)"
                                + "Ljava/lang/invoke/CallSite;", false));
        method.visitInsn(POP);

        var checkNull = new Label();
        var checkNonNull = new Label();
        var table = new Label();
        method.visitVarInsn(ILOAD, 1);
        method.visitJumpInsn(IFEQ, checkNull);
        method.visitLabel(checkNull);
        method.visitVarInsn(ALOAD, 5);
        method.visitJumpInsn(IFNULL, checkNonNull);
        method.visitLabel(checkNonNull);
        method.visitVarInsn(ALOAD, 5);
        method.visitJumpInsn(IFNONNULL, table);
        method.visitLabel(table);

        var caseOne = new Label();
        var lookup = new Label();
        method.visitVarInsn(ILOAD, 1);
        method.visitTableSwitchInsn(1, 2, lookup, caseOne, lookup);
        method.visitLabel(caseOne);
        method.visitJumpInsn(GOTO, lookup);
        method.visitLabel(lookup);
        var writeField = new Label();
        var done = new Label();
        method.visitVarInsn(ILOAD, 1);
        method.visitLookupSwitchInsn(done, new int[]{5, 20}, new Label[]{writeField, done});
        method.visitLabel(writeField);
        method.visitVarInsn(ILOAD, 1);
        method.visitFieldInsn(PUTSTATIC, owner, "generated", "I");
        method.visitLabel(done);
        finishVoid(method);

        writer.visitEnd();
        return writer.toByteArray();
    }

    private static MethodVisitor begin(ClassWriter writer, int access, String name, String descriptor) {
        var method = writer.visitMethod(access, name, descriptor, null, null);
        method.visitCode();
        return method;
    }

    private static void finishVoid(MethodVisitor method) {
        method.visitInsn(RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
    }
}
