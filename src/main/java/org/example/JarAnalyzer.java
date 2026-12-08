package org.example;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.example.AnalysisReport.Abc;
import org.example.AnalysisReport.ClassMetrics;
import org.example.AnalysisReport.InterfaceMetrics;
import org.example.AnalysisReport.ProjectMetrics;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

import static org.objectweb.asm.Opcodes.*;

final class JarAnalyzer {
    private JarAnalyzer() {}

    static AnalysisReport analyze(Path jar) throws IOException {
        Map<String, ClassFacts> classes = readClasses(jar);
        resolveInheritance(classes);
        return report(classes);
    }

    private static Map<String, ClassFacts> readClasses(Path jar) throws IOException {
        Map<String, ClassFacts> classes = new HashMap<>();
        try (JarFile file = new JarFile(jar.toFile(), false)) {
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String path = entry.getName();
                if (entry.isDirectory() || !path.endsWith(".class") || path.startsWith("META-INF/versions/")
                        || path.startsWith("__MACOSX/")) {
                    continue;
                }
                String basename = path.substring(path.lastIndexOf('/') + 1);
                if (basename.equals("module-info.class") || basename.equals("package-info.class")
                        || basename.startsWith("._")) {
                    continue;
                }
                ClassFacts facts = readClass(file, entry);
                if (!facts.ignored && classes.putIfAbsent(facts.name, facts) != null) {
                    throw new IOException("Duplicate class '" + facts.binaryName + "' in entry '" + path + "'");
                }
            }
        }
        return classes;
    }

    private static ClassFacts readClass(JarFile file, JarEntry entry) throws IOException {
        try (var input = file.getInputStream(entry)) {
            byte[] bytes = input.readAllBytes();
            if (bytes.length < 10 || bytes[0] != (byte) 0xca || bytes[1] != (byte) 0xfe
                    || bytes[2] != (byte) 0xba || bytes[3] != (byte) 0xbe) {
                throw new IOException("Invalid class header");
            }
            ClassFacts facts = new ClassFacts();
            new ClassReader(bytes).accept(facts, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return facts;
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException | NegativeArraySizeException
                 | UnsupportedOperationException error) {
            throw new IOException("Cannot read class entry '" + entry.getName() + "': " + errorDetail(error), error);
        }
    }

    static String errorDetail(Exception error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private static void resolveInheritance(Map<String, ClassFacts> classes) throws IOException {
        ArrayDeque<ClassFacts> ready = new ArrayDeque<>();
        for (ClassFacts facts : classes.values()) {
            if (!facts.isInterface && facts.superName != null) {
                facts.superclass = classes.get(facts.superName);
                facts.linkParent(facts.superclass);
            }
            for (String interfaceName : facts.interfaceNames) {
                facts.linkParent(classes.get(interfaceName));
            }
            facts.pendingParents = facts.parents.size();
            if (facts.pendingParents == 0) {
                ready.add(facts);
            }
        }
        int resolved = 0;
        while (!ready.isEmpty()) {
            ClassFacts facts = ready.remove();
            resolved++;
            if (facts.superclass != null) {
                facts.depth = facts.superclass.depth + 1;
            }
            for (ClassFacts child : facts.children) {
                if (--child.pendingParents == 0) {
                    ready.add(child);
                }
            }
        }
        if (resolved != classes.size()) {
            throw new IOException("Cyclic inheritance in archive");
        }
    }

    private static int countOverrides(ClassFacts type) {
        if (type.methods.isEmpty() || type.parents.isEmpty()) {
            return 0;
        }
        Set<ClassFacts> visited = new HashSet<>();
        Set<MethodKey> overrides = new HashSet<>();
        ArrayDeque<ClassFacts> work = new ArrayDeque<>(type.parents);
        while (!work.isEmpty()) {
            ClassFacts ancestor = work.removeLast();
            if (!visited.add(ancestor)) {
                continue;
            }
            boolean samePackage = type.packageEnd == ancestor.packageEnd
                    && type.name.regionMatches(0, ancestor.name, 0, type.packageEnd + 1);
            for (var method : ancestor.methods.entrySet()) {
                int access = method.getValue();
                if ((access & ACC_FINAL) != 0 || (!samePackage && (access & (ACC_PUBLIC | ACC_PROTECTED)) == 0)) {
                    continue;
                }
                MethodKey key = method.getKey();
                MethodKey target = type.methods.containsKey(key) ? key : type.bridgeTargets.get(key);
                if (target != null && overrides.add(target) && overrides.size() == type.methods.size()) {
                    return overrides.size();
                }
            }
            work.addAll(ancestor.parents);
        }
        return overrides.size();
    }

    private static AnalysisReport report(Map<String, ClassFacts> classes) {
        var ordered = new ArrayList<>(classes.values());
        ordered.sort(Comparator.comparing(facts -> facts.binaryName));
        List<ClassMetrics> classRows = new ArrayList<>();
        List<InterfaceMetrics> interfaceRows = new ArrayList<>();
        int maxDepth = 0;
        long depthSum = 0, overrideSum = 0, fieldSum = 0;
        long assignments = 0, branches = 0, conditions = 0;
        for (ClassFacts facts : ordered) {
            Abc abc = new Abc(facts.assignments, facts.branches, facts.conditions);
            assignments += abc.assignments();
            branches += abc.branches();
            conditions += abc.conditions();
            if (facts.isInterface) {
                interfaceRows.add(new InterfaceMetrics(facts.binaryName, abc));
            } else {
                int overrides = countOverrides(facts);
                classRows.add(new ClassMetrics(facts.binaryName, facts.depth, overrides, facts.fields, abc));
                maxDepth = Math.max(maxDepth, facts.depth);
                depthSum += facts.depth;
                overrideSum += overrides;
                fieldSum += facts.fields;
            }
        }
        int count = classRows.size();
        double divisor = count == 0 ? 1 : count;
        ProjectMetrics project = new ProjectMetrics(count, maxDepth, depthSum / divisor, overrideSum / divisor,
                fieldSum / divisor, new Abc(assignments, branches, conditions));
        return new AnalysisReport(project, classRows, interfaceRows);
    }

    private record MethodKey(String name, String descriptor) {}

    private static final class ClassFacts extends ClassVisitor {
        private String name;
        private String binaryName;
        private int packageEnd;
        private String superName;
        private String[] interfaceNames;
        private boolean isInterface;
        private boolean ignored;
        private int fields;
        private long assignments;
        private long branches;
        private long conditions;
        private final Map<MethodKey, Integer> methods = new HashMap<>();
        private final Map<MethodKey, MethodKey> bridgeTargets = new HashMap<>();
        private final InstructionCounter counter = new InstructionCounter();
        private ClassFacts superclass;
        private final List<ClassFacts> parents = new ArrayList<>();
        private final List<ClassFacts> children = new ArrayList<>();
        private int pendingParents;
        private int depth;

        ClassFacts() {
            super(ASM9);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                          String[] interfaces) {
            this.name = name;
            binaryName = name.replace('/', '.');
            packageEnd = name.lastIndexOf('/');
            this.superName = superName;
            interfaceNames = interfaces;
            isInterface = (access & ACC_INTERFACE) != 0;
            String basename = name.substring(packageEnd + 1);
            ignored = (access & ACC_MODULE) != 0 || basename.equals("module-info") || basename.equals("package-info");
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            fields++;
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                                         String[] exceptions) {
            if (ignored) {
                return null;
            }
            if (!name.startsWith("<") && (access & (ACC_STATIC | ACC_PRIVATE | ACC_SYNTHETIC | ACC_BRIDGE)) == 0) {
                methods.put(new MethodKey(name, descriptor), access);
            }
            if ((access & (ACC_ABSTRACT | ACC_NATIVE)) != 0) {
                return null;
            }
            return (access & ACC_BRIDGE) == 0 ? counter : new BridgeCounter(new MethodKey(name, descriptor));
        }

        @Override
        public void visitEnd() {
            bridgeTargets.values().removeIf(target -> !methods.containsKey(target));
        }

        void linkParent(ClassFacts parent) {
            if (parent != null) {
                parents.add(parent);
                parent.children.add(this);
            }
        }

        private class InstructionCounter extends MethodVisitor {
            InstructionCounter() {
                super(ASM9);
            }

            @Override
            public void visitVarInsn(int opcode, int varIndex) {
                if (opcode >= ISTORE && opcode <= ASTORE) {
                    assignments++;
                }
            }

            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean itf) {
                branches++;
            }

            @Override
            public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... args) {
                branches++;
            }

            @Override
            public void visitJumpInsn(int opcode, Label label) {
                if ((opcode >= IFEQ && opcode <= IF_ACMPNE) || opcode == IFNULL || opcode == IFNONNULL) {
                    conditions++;
                }
            }

            @Override
            public void visitTableSwitchInsn(int min, int max, Label target, Label... labels) {
                conditions++;
            }

            @Override
            public void visitLookupSwitchInsn(Label target, int[] keys, Label[] labels) {
                conditions++;
            }
        }

        private final class BridgeCounter extends InstructionCounter {
            private final MethodKey bridge;
            private String targetDescriptor;
            private boolean ambiguous;

            BridgeCounter(MethodKey bridge) {
                this.bridge = bridge;
            }

            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean itf) {
                super.visitMethodInsn(opcode, owner, name, descriptor, itf);
                if (opcode != INVOKESTATIC && ClassFacts.this.name.equals(owner) && bridge.name().equals(name)
                        && !bridge.descriptor().equals(descriptor)) {
                    if (targetDescriptor == null) {
                        targetDescriptor = descriptor;
                    } else if (!targetDescriptor.equals(descriptor)) {
                        ambiguous = true;
                    }
                }
            }

            @Override
            public void visitEnd() {
                if (!ambiguous && targetDescriptor != null) {
                    bridgeTargets.put(bridge, new MethodKey(bridge.name(), targetDescriptor));
                }
            }
        }
    }
}
