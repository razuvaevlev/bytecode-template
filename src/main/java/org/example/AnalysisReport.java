package org.example;

import java.util.List;

record AnalysisReport(ProjectMetrics project, List<ClassMetrics> classes, List<InterfaceMetrics> interfaces) {
    record ProjectMetrics(int classCount, int maxInheritanceDepth, double averageInheritanceDepth,
                          double averageOverriddenMethods, double averageDeclaredFields, Abc abc) {}

    record ClassMetrics(String name, int inheritanceDepth, int overriddenMethods, int declaredFields, Abc abc) {}

    record InterfaceMetrics(String name, Abc abc) {}

    record Abc(long assignments, long branches, long conditions, double magnitude) {
        Abc(long assignments, long branches, long conditions) {
            this(assignments, branches, conditions,
                    Math.sqrt((double) assignments * assignments + (double) branches * branches
                            + (double) conditions * conditions));
        }
    }
}
