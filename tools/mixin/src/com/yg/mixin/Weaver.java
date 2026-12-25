package com.yg.mixin;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 极简的编译期 Mixin 织入器：
 *
 *   @Mixin(target = "com.foo.Bar")
 *   class BarMixin {
 *     @Inject(method = "onCreate", desc = "()V") static void onCreateHead() { ... }
 *     @Overwrite(method = "name", desc = "()Ljava/lang/String;") String name() { ... }
 *   }
 *
 * 用法：
 *   java -cp asm.jar:asm-tree.jar:classes com.yg.mixin.Weaver \
 *        --mixin <补丁类目录> --out <输出目录> --target <class 目录或 jar> [--target ...]
 *
 * 只产出被改写的目标 class 和补丁类自身，交给 d8 打成补丁 dex。
 */
public final class Weaver {

    private static final String ANN_MIXIN = "Lcom/yg/mixin/Mixin;";
    private static final String ANN_INJECT = "Lcom/yg/mixin/Inject;";
    private static final String ANN_OVERWRITE = "Lcom/yg/mixin/Overwrite;";

    public static void main(String[] args) throws Exception {
        File mixinDir = null;
        File outDir = null;
        List<String> targetPaths = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--mixin":
                    mixinDir = new File(args[++i]);
                    break;
                case "--out":
                    outDir = new File(args[++i]);
                    break;
                case "--target":
                    targetPaths.add(args[++i]);
                    break;
                default:
                    throw new IllegalArgumentException("未知参数: " + args[i]);
            }
        }
        if (mixinDir == null || outDir == null || targetPaths.isEmpty()) {
            throw new IllegalArgumentException("需要 --mixin、--out 和至少一个 --target");
        }
        if (!mixinDir.isDirectory()) {
            throw new IllegalArgumentException("mixin 目录不存在: " + mixinDir);
        }
        outDir.mkdirs();

        List<Path> classFiles;
        try (Stream<Path> walk = Files.walk(mixinDir.toPath())) {
            classFiles = walk.filter(p -> p.toString().endsWith(".class")).sorted().collect(Collectors.toList());
        }

        Map<String, ClassNode> targets = new LinkedHashMap<>();
        int injections = 0;
        int overwrites = 0;
        int mixinClasses = 0;

        for (Path classFile : classFiles) {
            byte[] bytes = Files.readAllBytes(classFile);
            ClassNode mixin = readNode(bytes);
            AnnotationNode mixinAnn = findAnnotation(mixin.visibleAnnotations, ANN_MIXIN);
            if (mixinAnn == null) {
                mixinAnn = findAnnotation(mixin.invisibleAnnotations, ANN_MIXIN);
            }
            if (mixinAnn == null) {
                continue;
            }
            String targetName = stringValue(mixinAnn, "target");
            if (targetName == null || targetName.isEmpty()) {
                throw new IllegalStateException("@Mixin 缺少 target: " + mixin.name);
            }
            String targetInternal = targetName.replace('.', '/');
            ClassNode target = targets.get(targetInternal);
            if (target == null) {
                target = readNode(findTargetBytes(targetInternal, targetPaths));
                targets.put(targetInternal, target);
            }

            for (MethodNode method : mixin.methods) {
                AnnotationNode inject = findAnnotation(method.visibleAnnotations, ANN_INJECT);
                if (inject == null) {
                    inject = findAnnotation(method.invisibleAnnotations, ANN_INJECT);
                }
                if (inject != null) {
                    String name = stringValue(inject, "method");
                    String desc = stringValue(inject, "desc");
                    if (name == null || desc == null) {
                        throw new IllegalStateException("@Inject 缺少 method/desc: " + mixin.name + "." + method.name);
                    }
                    if ((method.access & Opcodes.ACC_STATIC) == 0 || !"()V".equals(method.desc)) {
                        throw new IllegalStateException(
                                "@Inject 回调必须是 static ()V: " + mixin.name + "." + method.name + method.desc);
                    }
                    MethodNode targetMethod = findMethod(target, name, desc);
                    if (targetMethod == null || targetMethod.instructions == null || targetMethod.instructions.size() == 0) {
                        throw new IllegalStateException(
                                "目标方法不存在或为空: " + targetInternal + "." + name + desc);
                    }
                    targetMethod.instructions.insert(
                            new MethodInsnNode(Opcodes.INVOKESTATIC, mixin.name, method.name, method.desc, false));
                    injections++;
                    System.out.println("[weaver] inject " + mixin.name + "." + method.name
                            + " -> " + targetInternal + "." + name + desc);
                }

                AnnotationNode overwrite = findAnnotation(method.visibleAnnotations, ANN_OVERWRITE);
                if (overwrite == null) {
                    overwrite = findAnnotation(method.invisibleAnnotations, ANN_OVERWRITE);
                }
                if (overwrite != null) {
                    String name = stringValue(overwrite, "method");
                    String desc = stringValue(overwrite, "desc");
                    if (name == null || desc == null) {
                        throw new IllegalStateException("@Overwrite 缺少 method/desc: " + mixin.name + "." + method.name);
                    }
                    MethodNode targetMethod = findMethod(target, name, desc);
                    if (targetMethod == null) {
                        throw new IllegalStateException(
                                "目标方法不存在: " + targetInternal + "." + name + desc);
                    }
                    copyMethodBody(targetMethod, method);
                    overwrites++;
                    System.out.println("[weaver] overwrite " + mixin.name + "." + method.name
                            + " -> " + targetInternal + "." + name + desc);
                }
            }

            // 补丁类自身也要进补丁 dex（被注入的静态回调要能解析到）。
            Path outFile = outDir.toPath().resolve(mixin.name + ".class");
            Files.createDirectories(outFile.getParent());
            Files.write(outFile, bytes);
            mixinClasses++;
        }

        int patchedTargets = 0;
        for (Map.Entry<String, ClassNode> entry : targets.entrySet()) {
            ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            entry.getValue().accept(writer);
            Path outFile = outDir.toPath().resolve(entry.getKey() + ".class");
            Files.createDirectories(outFile.getParent());
            Files.write(outFile, writer.toByteArray());
            patchedTargets++;
        }

        System.out.println("[weaver] done: targets=" + patchedTargets
                + " mixins=" + mixinClasses
                + " injections=" + injections
                + " overwrites=" + overwrites);
    }

    private static void copyMethodBody(MethodNode target, MethodNode source) {
        InsnList insns = new InsnList();
        for (int i = 0; i < source.instructions.size(); i++) {
            insns.add(source.instructions.get(i));
        }
        target.instructions = insns;
        target.tryCatchBlocks = source.tryCatchBlocks == null
                ? new ArrayList<>() : new ArrayList<>(source.tryCatchBlocks);
        target.localVariables = source.localVariables == null
                ? null : new ArrayList<>(source.localVariables);
        target.maxStack = source.maxStack;
        target.maxLocals = source.maxLocals;
        target.exceptions = source.exceptions == null
                ? new ArrayList<>() : new ArrayList<>(source.exceptions);
    }

    private static ClassNode readNode(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    private static byte[] findTargetBytes(String internalName, List<String> targetPaths) throws IOException {
        String entryName = internalName + ".class";
        for (String rawPath : targetPaths) {
            File path = new File(rawPath);
            if (path.isDirectory()) {
                File classFile = new File(path, entryName);
                if (classFile.isFile()) {
                    return Files.readAllBytes(classFile.toPath());
                }
            } else if (path.isFile() && (rawPath.endsWith(".jar") || rawPath.endsWith(".zip")
                    || rawPath.endsWith(".aar"))) {
                try (ZipFile zip = new ZipFile(path)) {
                    ZipEntry entry = zip.getEntry(entryName);
                    if (entry == null && rawPath.endsWith(".aar")) {
                        entry = zip.getEntry("classes.jar");
                    }
                    if (entry != null && !rawPath.endsWith(".aar")) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            return readAll(in);
                        }
                    }
                }
            }
        }
        throw new IOException("找不到目标类: " + internalName);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static MethodNode findMethod(ClassNode classNode, String name, String desc) {
        for (MethodNode method : classNode.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                return method;
            }
        }
        return null;
    }

    private static AnnotationNode findAnnotation(List<AnnotationNode> annotations, String desc) {
        if (annotations == null) {
            return null;
        }
        for (AnnotationNode annotation : annotations) {
            if (desc.equals(annotation.desc)) {
                return annotation;
            }
        }
        return null;
    }

    private static String stringValue(AnnotationNode annotation, String key) {
        if (annotation == null || annotation.values == null) {
            return null;
        }
        for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
            if (key.equals(annotation.values.get(i))) {
                Object value = annotation.values.get(i + 1);
                return value instanceof String ? (String) value : null;
            }
        }
        return null;
    }
}
