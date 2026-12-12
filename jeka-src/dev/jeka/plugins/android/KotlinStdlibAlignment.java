package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.JkVersion;
import dev.jeka.core.api.depmanagement.resolution.JkResolveResult;
import dev.jeka.core.api.depmanagement.resolution.JkResolvedDependencyNode;
import dev.jeka.core.api.depmanagement.resolution.JkResolvedDependencyNode.JkModuleNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Removes the jars of <i>kotlin-stdlib-jdk7</i> and <i>kotlin-stdlib-jdk8</i> older than 1.8 when
 * <i>kotlin-stdlib</i> 1.8 or later is resolved: its classes include theirs since 1.8, so both on a classpath
 * define the same classes twice, which D8 rejects.
 * <p>
 * Gradle aligns these modules with the constraints of the Gradle module metadata, which JeKa does not read.
 * AndroidX libraries depend on both, e.g. <i>appcompat</i> 1.7.0.
 */
final class KotlinStdlibAlignment {

    private static final String GROUP = "org.jetbrains.kotlin";

    private static final Set<String> MERGED_MODULES = Set.of("kotlin-stdlib-jdk7", "kotlin-stdlib-jdk8");

    private static final JkVersion MERGE_VERSION = JkVersion.of("1.8.0");

    private KotlinStdlibAlignment() {
    }

    static JkResolveResult align(JkResolveResult resolveResult) {
        JkResolvedDependencyNode tree = resolveResult.getDependencyTree();
        if (!hasMergedStdlib(tree)) {
            return resolveResult;
        }
        return JkResolveResult.of(withoutMergedModules(tree), resolveResult.getErrorReport());
    }

    private static boolean hasMergedStdlib(JkResolvedDependencyNode node) {
        if (node.isModuleNode()) {
            JkModuleNodeInfo info = node.getModuleNodeInfo();
            if (isModule(info, "kotlin-stdlib") && !info.getFiles().isEmpty()
                    && !isOlderThanMerge(info.getResolvedVersion())) {
                return true;
            }
        }
        return node.getChildren().stream().anyMatch(KotlinStdlibAlignment::hasMergedStdlib);
    }

    private static JkResolvedDependencyNode withoutMergedModules(JkResolvedDependencyNode node) {
        List<JkResolvedDependencyNode> children = node.getChildren().stream()
                .map(KotlinStdlibAlignment::withoutMergedModules)
                .toList();
        if (!node.isModuleNode()) {
            return node;
        }
        JkModuleNodeInfo info = node.getModuleNodeInfo();
        JkModuleNodeInfo newInfo = info;
        if (info.getModuleId().getGroup().equals(GROUP) && MERGED_MODULES.contains(info.getModuleId().getName())
                && isOlderThanMerge(info.getResolvedVersion())) {
            newInfo = JkModuleNodeInfo.of(info.getModuleId(), info.getDeclaredVersion(),
                    info.getDeclaredConfigurations(), info.getRootConfigurations(), info.getResolvedVersion(),
                    List.of());
        }
        return JkResolvedDependencyNode.ofModuleDep(newInfo, new ArrayList<>(children));
    }

    private static boolean isModule(JkModuleNodeInfo info, String name) {
        return info.getModuleId().getGroup().equals(GROUP) && info.getModuleId().getName().equals(name);
    }

    static boolean isOlderThanMerge(JkVersion version) {
        return version != null && !version.isUnspecified() && version.compareTo(MERGE_VERSION) < 0;
    }

}
