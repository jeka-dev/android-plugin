package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.JkFileSystemDependency;
import dev.jeka.core.api.depmanagement.resolution.JkResolveResult;
import dev.jeka.core.api.depmanagement.resolution.JkResolvedDependencyNode;
import dev.jeka.core.api.depmanagement.resolution.JkResolvedDependencyNode.JkFileNodeInfo;
import dev.jeka.core.api.depmanagement.resolution.JkResolvedDependencyNode.JkModuleNodeInfo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Makes the classpaths computed by JeKa use AAR dependencies: in resolution results, <i>.aar</i> files are
 * replaced by the jars they contain.
 * <p>
 * JeKa fetches the <i>.aar</i> file of a module having the <i>aar</i> packaging, even when declared without type,
 * from JeKa 0.11.80.
 */
final class AarDependencies {

    private AarDependencies() {
    }

    /**
     * Returns the specified resolution result where each <i>.aar</i> file is replaced by the jars it contains.
     */
    static JkResolveResult withAarsExtracted(JkResolveResult resolveResult) {
        JkResolvedDependencyNode tree = resolveResult.getDependencyTree();
        if (resolveResult.getFiles().toList().stream().noneMatch(AarArchive::isAar)) {
            return resolveResult;
        }
        return JkResolveResult.of(withAarsExtracted(tree), resolveResult.getErrorReport());
    }

    private static JkResolvedDependencyNode withAarsExtracted(JkResolvedDependencyNode node) {
        List<JkResolvedDependencyNode> children = node.getChildren().stream()
                .map(AarDependencies::withAarsExtracted)
                .toList();
        if (node.getNodeInfo() == null) {
            return JkResolvedDependencyNode.ofRoot(new ArrayList<>(children));
        }
        if (!node.isModuleNode()) {
            // A file dependency, as the aar of a library module of the same project
            if (node.getNodeInfo() instanceof JkFileNodeInfo fileInfo
                    && fileInfo.getFiles().stream().anyMatch(AarArchive::isAar)) {
                List<Path> newFiles = new ArrayList<>();
                for (Path file : fileInfo.getFiles()) {
                    if (AarArchive.isAar(file) && Files.isRegularFile(file)) {
                        newFiles.addAll(AarArchive.extract(file).jars());
                    } else {
                        newFiles.add(file);
                    }
                }
                return JkResolvedDependencyNode.ofFileDep(JkFileNodeInfo.of(fileInfo.getDeclaredConfigurations(),
                        JkFileSystemDependency.of(newFiles)));
            }
            return node;
        }
        JkModuleNodeInfo info = node.getModuleNodeInfo();
        List<Path> files = info.getFiles();
        JkModuleNodeInfo newInfo = info;
        if (files.stream().anyMatch(AarArchive::isAar)) {
            List<Path> newFiles = new ArrayList<>();
            for (Path file : files) {
                if (AarArchive.isAar(file)) {
                    newFiles.addAll(AarArchive.extract(file).jars());
                } else {
                    newFiles.add(file);
                }
            }
            newInfo = JkModuleNodeInfo.of(info.getModuleId(), info.getDeclaredVersion(),
                    info.getDeclaredConfigurations(), info.getRootConfigurations(), info.getResolvedVersion(),
                    newFiles);
        }
        return JkResolvedDependencyNode.ofModuleDep(newInfo, new ArrayList<>(children));
    }

    /**
     * Returns the AARs whose jars are in the specified classpath, in classpath order.
     */
    static List<AarArchive> aarsOf(List<Path> classpath) {
        LinkedHashSet<AarArchive> result = new LinkedHashSet<>();
        for (Path path : classpath) {
            AarArchive.ofExtractedFile(path).ifPresent(result::add);
        }
        return new ArrayList<>(result);
    }

}
