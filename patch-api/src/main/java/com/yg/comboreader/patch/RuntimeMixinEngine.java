package com.yg.comboreader.patch;

import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.builder.BuilderInstruction;
import org.jf.dexlib2.builder.MutableMethodImplementation;
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c;
import org.jf.dexlib2.builder.instruction.BuilderInstruction3rc;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.iface.Annotation;
import org.jf.dexlib2.iface.AnnotationElement;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Field;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.MultiDexContainer;
import org.jf.dexlib2.iface.value.EncodedValue;
import org.jf.dexlib2.iface.value.StringEncodedValue;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableField;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运行时 Mixin 引擎（DEX 级）。
 *
 * 在 AppComponentFactory 阶段、最终 classloader 创建之前执行：
 *   1. 接收 PatchBoot 解析好的 mixin bundle（编译好的 dex + id/版本/哈希）；
 *   2. 在「已加载的静态补丁 dex → base APK 的各 dex」里找到目标类；
 *   3. 在设备上把 mixin 的成员合并进目标类、把回调调用插入目标方法开头、或整方法替换；
 *   4. 用 DexPool 写出一个 runtime-patch.dex，交给 PatchBoot 排到 classpath 最前面。
 *
 * 这一步发生在 DEX 真正被加载之前，所以可以改类结构（加字段/方法）和指令。
 * 局限：mixin 代码必须是预先编译好的 DEX 片段（设备上没有编译器）；@Overwrite 的代码若引用
 * mixin 类自身的成员，需要自己做 owner 重映射（当前不处理）。
 */
public final class RuntimeMixinEngine {

    private static final String TAG = "[RuntimeMixin]";
    private static final String MIXIN_ANN = "Lcom/yg/mixin/Mixin;";
    private static final String INJECT_ANN = "Lcom/yg/mixin/Inject;";
    private static final String OVERWRITE_ANN = "Lcom/yg/mixin/Overwrite;";
    private static final int ACC_STATIC = 0x0008;

    private RuntimeMixinEngine() {
    }

    /** 一个 mixin 包：由 PatchBoot 从 files/mixins/manifest.json（或遗留的 *.dex）解析出来。 */
    public static final class Bundle {
        public final String id;
        public final String pluginVersion;
        public final long pluginVersionCode;
        public final String dexPath;
        public final String sha256;
        public final int priority;

        public Bundle(String id, String pluginVersion, long pluginVersionCode,
                      String dexPath, String sha256, int priority) {
            this.id = id;
            this.pluginVersion = pluginVersion;
            this.pluginVersionCode = pluginVersionCode;
            this.dexPath = dexPath;
            this.sha256 = sha256;
            this.priority = priority;
        }
    }

    public static final class Result {
        public final File patchDex;
        /** 至少有一处真正改写的 bundle。 */
        public final Set<String> appliedIds;
        /**
         * 引擎成功读入并尝试处理过的 bundle。目标类/注入点不存在的 bundle 也会在这里；
         * 宿主据此认定它已经处理过，不再反复要求重启。
         */
        public final Set<String> processedIds;

        Result(File patchDex, Set<String> appliedIds, Set<String> processedIds) {
            this.patchDex = patchDex;
            this.appliedIds = appliedIds;
            this.processedIds = processedIds;
        }
    }

    public static Result apply(
            String dataDir,
            String sourceDir,
            String[] splitSourceDirs,
            List<File> staticPatchDexes,
            List<Bundle> bundles
    ) {
        File outDir = new File(new File(dataDir, "code_cache"), "runtime-mixin");
        File outFile = new File(outDir, "runtime-patch.dex");
        if (outFile.exists() && !outFile.delete()) {
            System.out.println(TAG + " 无法删除旧 runtime-patch.dex");
        }
        if (bundles == null || bundles.isEmpty()) {
            return null;
        }

        try {
            List<Bundle> sorted = new ArrayList<>(bundles);
            Collections.sort(sorted, (a, b) -> Integer.compare(b.priority, a.priority));

            Set<String> appliedIds = new LinkedHashSet<>();
            Set<String> processedIds = new LinkedHashSet<>();
            List<MixinDef> defs = new ArrayList<>();
            for (Bundle bundle : sorted) {
                try {
                    DexBackedDexFile dex = DexFileFactory.loadDexFile(new File(bundle.dexPath), null);
                    processedIds.add(bundle.id);
                    for (ClassDef cls : dex.getClasses()) {
                        MixinDef def = readMixin(cls);
                        if (def != null) {
                            def.sourceId = bundle.id;
                            defs.add(def);
                        }
                    }
                } catch (Throwable t) {
                    System.out.println(TAG + " 读取 mixin dex 失败 " + bundle.dexPath + ": " + t);
                }
            }
            if (defs.isEmpty()) {
                System.out.println(TAG + " mixin 里没有 @Mixin 类");
                return new Result(null, appliedIds, processedIds);
            }

            Map<String, List<MixinDef>> byTarget = new LinkedHashMap<>();
            for (MixinDef def : defs) {
                byTarget.computeIfAbsent(def.target, k -> new ArrayList<>()).add(def);
            }

            Found found = findTargets(byTarget.keySet(), staticPatchDexes, sourceDir, splitSourceDirs);
            if (found.classes.isEmpty()) {
                System.out.println(TAG + " 没有找到任何目标类");
                return new Result(null, appliedIds, processedIds);
            }

            List<ImmutableClassDef> patchedClasses = new ArrayList<>();
            for (Map.Entry<String, List<MixinDef>> entry : byTarget.entrySet()) {
                ClassDef target = found.classes.get(entry.getKey());
                if (target == null) {
                    System.out.println(TAG + " 目标类不存在，跳过: " + entry.getKey());
                    continue;
                }
                try {
                    ImmutableClassDef patched = transform(target, entry.getValue(), appliedIds);
                    if (patched != null) {
                        patchedClasses.add(patched);
                    }
                } catch (Throwable t) {
                    System.out.println(TAG + " 改写失败 " + entry.getKey() + ": " + t);
                }
            }
            if (patchedClasses.isEmpty()) {
                return new Result(null, appliedIds, processedIds);
            }

            Opcodes opcodes = found.opcodes;
            if (opcodes == null) {
                opcodes = Opcodes.getDefault();
            }
            DexPool pool = new DexPool(opcodes);
            for (ImmutableClassDef cls : patchedClasses) {
                pool.internClass(cls);
            }
            MemoryDataStore store = new MemoryDataStore(64 * 1024);
            pool.writeTo(store);
            byte[] data = store.getData();

            if (!outDir.exists() && !outDir.mkdirs()) {
                System.out.println(TAG + " 无法创建输出目录 " + outDir);
                return null;
            }
            try (FileOutputStream out = new FileOutputStream(outFile)) {
                out.write(data);
            }
            System.out.println(TAG + " runtime patch 已生成: " + patchedClasses.size()
                    + " 个类, " + data.length + " 字节, 生效 bundle=" + appliedIds
                    + ", 已处理 bundle=" + processedIds);
            return new Result(outFile, appliedIds, processedIds);
        } catch (Throwable t) {
            System.out.println(TAG + " 运行期 mixin 失败: " + t);
            t.printStackTrace();
            return null;
        }
    }

    /**
     * 把一组 mixin 应用到单个目标 APK（通常是另一个插件），输出一份独立的补丁 dex。
     *
     * 和宿主补丁不同，这里不会把结果交给启动阶段的 classloader；调用方在目标插件
     * 实例化前把 [Result.patchDex] 排到该插件自己的 `PluginClassLoader` 里即可。
     */
    public static Result applyToPlugin(
            String targetApkPath,
            List<Bundle> bundles,
            File outFile
    ) {
        if (bundles == null || bundles.isEmpty() || outFile == null) {
            return null;
        }
        try {
            List<Bundle> sorted = new ArrayList<>(bundles);
            Collections.sort(sorted, (a, b) -> Integer.compare(b.priority, a.priority));

            Set<String> appliedIds = new LinkedHashSet<>();
            Set<String> processedIds = new LinkedHashSet<>();
            List<MixinDef> defs = new ArrayList<>();
            for (Bundle bundle : sorted) {
                try {
                    DexBackedDexFile dex = DexFileFactory.loadDexFile(new File(bundle.dexPath), null);
                    processedIds.add(bundle.id);
                    for (ClassDef cls : dex.getClasses()) {
                        MixinDef def = readMixin(cls);
                        if (def != null) {
                            def.sourceId = bundle.id;
                            defs.add(def);
                        }
                    }
                } catch (Throwable t) {
                    System.out.println(TAG + " 读取插件 mixin dex 失败 " + bundle.dexPath + ": " + t);
                }
            }
            if (defs.isEmpty()) {
                return new Result(null, appliedIds, processedIds);
            }

            Map<String, List<MixinDef>> byTarget = new LinkedHashMap<>();
            for (MixinDef def : defs) {
                byTarget.computeIfAbsent(def.target, k -> new ArrayList<>()).add(def);
            }

            Found found = findTargets(byTarget.keySet(), Collections.<File>emptyList(), targetApkPath, null);
            if (found.classes.isEmpty()) {
                System.out.println(TAG + " 插件补丁没有命中目标类: " + targetApkPath);
                return new Result(null, appliedIds, processedIds);
            }

            List<ImmutableClassDef> patchedClasses = new ArrayList<>();
            for (Map.Entry<String, List<MixinDef>> entry : byTarget.entrySet()) {
                ClassDef target = found.classes.get(entry.getKey());
                if (target == null) {
                    System.out.println(TAG + " 插件目标类不存在，跳过: " + entry.getKey());
                    continue;
                }
                try {
                    ImmutableClassDef patched = transform(target, entry.getValue(), appliedIds);
                    if (patched != null) {
                        patchedClasses.add(patched);
                    }
                } catch (Throwable t) {
                    System.out.println(TAG + " 插件类改写失败 " + entry.getKey() + ": " + t);
                }
            }
            if (patchedClasses.isEmpty()) {
                System.out.println(TAG + " 插件补丁没有任何注入点命中: " + targetApkPath);
                return new Result(null, appliedIds, processedIds);
            }

            Opcodes opcodes = found.opcodes;
            if (opcodes == null) {
                opcodes = Opcodes.getDefault();
            }
            DexPool pool = new DexPool(opcodes);
            for (ImmutableClassDef cls : patchedClasses) {
                pool.internClass(cls);
            }
            MemoryDataStore store = new MemoryDataStore(64 * 1024);
            pool.writeTo(store);
            byte[] data = store.getData();

            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                System.out.println(TAG + " 无法创建插件补丁目录 " + parent);
                return null;
            }
            if (outFile.exists() && !outFile.delete()) {
                System.out.println(TAG + " 无法删除旧插件补丁 " + outFile);
                return null;
            }
            try (FileOutputStream out = new FileOutputStream(outFile)) {
                out.write(data);
            }
            System.out.println(TAG + " 插件补丁已生成: " + targetApkPath
                    + " -> " + outFile + " (" + patchedClasses.size() + " 个类, "
                    + data.length + " 字节, 生效 bundle=" + appliedIds + ")");
            return new Result(outFile, appliedIds, processedIds);
        } catch (Throwable t) {
            System.out.println(TAG + " 生成插件补丁失败: " + targetApkPath + ": " + t);
            t.printStackTrace();
            return null;
        }
    }

    // ---------------------------------------------------------------- mixin 解析

    private static MixinDef readMixin(ClassDef cls) {
        Annotation mixinAnn = findAnnotation(cls.getAnnotations(), MIXIN_ANN);
        if (mixinAnn == null) {
            return null;
        }
        String target = annotationString(mixinAnn, "target");
        if (target == null || target.isEmpty()) {
            System.out.println(TAG + " @Mixin 缺少 target: " + cls.getType());
            return null;
        }
        MixinDef def = new MixinDef();
        def.target = descriptor(target);
        for (Method method : cls.getMethods()) {
            if (method.getName().startsWith("<")) {
                continue;
            }
            Annotation inject = findAnnotation(method.getAnnotations(), INJECT_ANN);
            Annotation overwrite = findAnnotation(method.getAnnotations(), OVERWRITE_ANN);
            if (inject != null) {
                String name = annotationString(inject, "method");
                String desc = annotationString(inject, "desc");
                if (name != null && desc != null) {
                    def.injects.add(new InjectOp(method, name, desc));
                }
            } else if (overwrite != null) {
                String name = annotationString(overwrite, "method");
                String desc = annotationString(overwrite, "desc");
                if (name != null && desc != null) {
                    def.overwrites.add(new OverwriteOp(method, name, desc));
                }
            } else {
                def.extraMethods.add(method);
            }
        }
        for (Field field : cls.getFields()) {
            def.extraFields.add(field);
        }
        return def;
    }

    private static Annotation findAnnotation(Set<? extends Annotation> annotations, String type) {
        if (annotations == null) {
            return null;
        }
        for (Annotation annotation : annotations) {
            if (type.equals(annotation.getType())) {
                return annotation;
            }
        }
        return null;
    }

    private static String annotationString(Annotation annotation, String name) {
        for (AnnotationElement element : annotation.getElements()) {
            if (!name.equals(element.getName())) {
                continue;
            }
            EncodedValue value = element.getValue();
            if (value instanceof StringEncodedValue) {
                return ((StringEncodedValue) value).getValue();
            }
        }
        return null;
    }

    private static String descriptor(String binaryName) {
        return binaryName.startsWith("L") ? binaryName : "L" + binaryName.replace('.', '/') + ";";
    }

    // ---------------------------------------------------------------- 找目标类

    private static final class Found {
        final Map<String, ClassDef> classes = new HashMap<>();
        Opcodes opcodes;
    }

    private static Found findTargets(
            Set<String> needed,
            List<File> staticPatches,
            String sourceDir,
            String[] splitSourceDirs
    ) {
        Found found = new Found();
        Set<String> remaining = new HashSet<>(needed);
        // 先找已经打过静态补丁的 dex（运行时 mixin 应该叠加在它上面）。
        if (staticPatches != null) {
            for (File patch : staticPatches) {
                if (remaining.isEmpty()) {
                    break;
                }
                try {
                    DexBackedDexFile dex = DexFileFactory.loadDexFile(patch, null);
                    scanDex(dex, remaining, found);
                } catch (Throwable t) {
                    System.out.println(TAG + " 读取补丁 dex 失败 " + patch + ": " + t);
                }
            }
        }
        if (!remaining.isEmpty()) {
            scanContainer(new File(sourceDir), remaining, found);
        }
        if (!remaining.isEmpty() && splitSourceDirs != null) {
            for (String split : splitSourceDirs) {
                if (remaining.isEmpty()) {
                    break;
                }
                scanContainer(new File(split), remaining, found);
            }
        }
        return found;
    }

    private static void scanContainer(File apk, Set<String> remaining, Found found) {
        try {
            MultiDexContainer<? extends DexBackedDexFile> container =
                    DexFileFactory.loadDexContainer(apk, null);
            for (String name : container.getDexEntryNames()) {
                if (remaining.isEmpty()) {
                    break;
                }
                scanDex(container.getEntry(name).getDexFile(), remaining, found);
            }
        } catch (Throwable t) {
            System.out.println(TAG + " 读取 " + apk + " 失败: " + t);
        }
    }

    private static void scanDex(DexBackedDexFile dex, Set<String> remaining, Found found) {
        for (ClassDef cls : dex.getClasses()) {
            if (remaining.remove(cls.getType())) {
                found.classes.put(cls.getType(), cls);
                if (found.opcodes == null) {
                    found.opcodes = dex.getOpcodes();
                }
                if (remaining.isEmpty()) {
                    return;
                }
            }
        }
    }

    // ---------------------------------------------------------------- 改写目标类

    private static ImmutableClassDef transform(ClassDef target, List<MixinDef> mixins, Set<String> appliedIds) {
        String targetType = target.getType();
        Map<String, Method> originalMethods = new LinkedHashMap<>();
        for (Method method : target.getMethods()) {
            originalMethods.put(methodKey(method), method);
        }
        boolean changed = false;

        List<Field> fields = new ArrayList<>();
        Set<String> fieldNames = new HashSet<>();
        for (Field field : target.getFields()) {
            fields.add(ImmutableField.of(field));
            fieldNames.add(field.getName());
        }

        Map<String, Method> addedMethods = new LinkedHashMap<>();
        Map<String, MutableMethodImplementation> modified = new LinkedHashMap<>();

        for (MixinDef def : mixins) {
            for (Field field : def.extraFields) {
                if (fieldNames.contains(field.getName())) {
                    System.out.println(TAG + " 字段已存在，跳过: " + targetType + "." + field.getName());
                    continue;
                }
                fieldNames.add(field.getName());
                fields.add(new ImmutableField(
                        targetType,
                        field.getName(),
                        field.getType(),
                        field.getAccessFlags(),
                        field.getInitialValue(),
                        Collections.<Annotation>emptySet(),
                        field.getHiddenApiRestrictions()));
                changed = true;
                appliedIds.add(def.sourceId);
            }
            for (Method method : def.extraMethods) {
                String key = methodKey(method);
                if (originalMethods.containsKey(key) || addedMethods.containsKey(key)) {
                    System.out.println(TAG + " 方法已存在，跳过: " + targetType + "." + method.getName());
                    continue;
                }
                addedMethods.put(key, toTargetMethod(targetType, method));
                changed = true;
                appliedIds.add(def.sourceId);
            }
        }

        for (MixinDef def : mixins) {
            for (InjectOp inject : def.injects) {
                Method callback = inject.callback;
                if ((callback.getAccessFlags() & ACC_STATIC) == 0 || !"V".equals(callback.getReturnType())) {
                    System.out.println(TAG + " @Inject 回调必须是 static void: " + callback.getName());
                    continue;
                }
                String targetKey = inject.method + inject.desc;
                Method targetMethod = originalMethods.get(targetKey);
                if (targetMethod == null || targetMethod.getImplementation() == null) {
                    System.out.println(TAG + " @Inject 目标方法不存在: " + targetType + "."
                            + inject.method + inject.desc);
                    continue;
                }
                try {
                    BuilderInstruction insn = buildInvoke(
                            targetType,
                            targetMethod,
                            callback,
                            targetMethod.getImplementation().getRegisterCount());
                    String cbKey = methodKey(callback);
                    if (!originalMethods.containsKey(cbKey) && !addedMethods.containsKey(cbKey)) {
                        addedMethods.put(cbKey, toTargetMethod(targetType, callback));
                        changed = true;
                        appliedIds.add(def.sourceId);
                    }
                    MutableMethodImplementation impl = modified.get(targetKey);
                    if (impl == null) {
                        impl = new MutableMethodImplementation(targetMethod.getImplementation());
                        modified.put(targetKey, impl);
                    }
                    impl.addInstruction(0, insn);
                    changed = true;
                    appliedIds.add(def.sourceId);
                    System.out.println(TAG + " inject " + callback.getName() + " -> "
                            + targetType + "." + inject.method + inject.desc);
                } catch (Throwable t) {
                    System.out.println(TAG + " 注入失败 " + inject.method + ": " + t);
                }
            }
            for (OverwriteOp overwrite : def.overwrites) {
                String targetKey = overwrite.method + overwrite.desc;
                Method targetMethod = originalMethods.get(targetKey);
                if (targetMethod == null) {
                    System.out.println(TAG + " @Overwrite 目标方法不存在: " + targetType + "."
                            + overwrite.method + overwrite.desc);
                    continue;
                }
                if (overwrite.methodSource.getImplementation() == null) {
                    System.out.println(TAG + " @Overwrite 方法没有实现: " + overwrite.methodSource.getName());
                    continue;
                }
                try {
                    modified.put(targetKey, new MutableMethodImplementation(overwrite.methodSource.getImplementation()));
                    changed = true;
                    appliedIds.add(def.sourceId);
                    System.out.println(TAG + " overwrite " + overwrite.methodSource.getName() + " -> "
                            + targetType + "." + overwrite.method + overwrite.desc);
                } catch (Throwable t) {
                    System.out.println(TAG + " 覆盖失败 " + overwrite.method + ": " + t);
                }
            }
        }

        if (!changed) {
            System.out.println(TAG + " 目标类没有任何可用注入点，跳过: " + targetType);
            return null;
        }

        List<Method> methods = new ArrayList<>();
        for (Method method : target.getMethods()) {
            String key = methodKey(method);
            MutableMethodImplementation impl = modified.get(key);
            if (impl != null) {
                methods.add(new ImmutableMethod(
                        targetType,
                        method.getName(),
                        method.getParameters(),
                        method.getReturnType(),
                        method.getAccessFlags(),
                        method.getAnnotations(),
                        method.getHiddenApiRestrictions(),
                        impl));
            } else {
                methods.add(ImmutableMethod.of(method));
            }
        }
        methods.addAll(addedMethods.values());

        return new ImmutableClassDef(
                targetType,
                target.getAccessFlags(),
                target.getSuperclass(),
                target.getInterfaces(),
                target.getSourceFile(),
                target.getAnnotations(),
                fields,
                methods);
    }

    private static ImmutableMethod toTargetMethod(String targetType, Method method) {
        return new ImmutableMethod(
                targetType,
                method.getName(),
                method.getParameters(),
                method.getReturnType(),
                method.getAccessFlags(),
                Collections.<Annotation>emptySet(),
                method.getHiddenApiRestrictions(),
                method.getImplementation());
    }

    /**
     * 在目标方法开头插入对回调的调用。支持三种回调签名：
     *   ()V                         —— 不带参数
     *   (目标参数列表)V              —— 传入目标方法的参数
     *   (目标this类型 + 目标参数列表)V —— 实例方法，额外传入 this
     * 直接用目标方法已有的参数寄存器，不新增寄存器，因此无需寄存器重分配。
     */
    private static BuilderInstruction buildInvoke(
            String targetType,
            Method targetMethod,
            Method callback,
            int targetRegisters
    ) {
        List<? extends CharSequence> targetParams = targetMethod.getParameterTypes();
        List<? extends CharSequence> callbackParams = callback.getParameterTypes();
        ImmutableMethodReference ref = new ImmutableMethodReference(
                targetType,
                callback.getName(),
                callbackParams,
                "V");

        if (callbackParams.isEmpty()) {
            return new BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, ref);
        }

        boolean targetIsStatic = (targetMethod.getAccessFlags() & ACC_STATIC) != 0;
        boolean sameAsTarget = sameTypes(callbackParams, targetParams);
        boolean withThis = !targetIsStatic
                && callbackParams.size() == targetParams.size() + 1
                && targetType.equals(callbackParams.get(0))
                && sameTypes(callbackParams.subList(1, callbackParams.size()), targetParams);
        if (!sameAsTarget && !withThis) {
            throw new IllegalArgumentException("不支持的回调签名: " + callback.getParameterTypes());
        }

        int paramWords = words(targetParams);
        int count = withThis ? paramWords + 1 : paramWords;
        if (count <= 0 || count > 255) {
            throw new IllegalArgumentException("参数寄存器数量不支持: " + count);
        }
        int start = targetRegisters - count;
        if (start < 0) {
            throw new IllegalArgumentException("目标方法寄存器不足: " + targetRegisters + " < " + count);
        }
        return new BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, start, count, ref);
    }

    private static boolean sameTypes(List<? extends CharSequence> a, List<? extends CharSequence> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).toString().equals(b.get(i).toString())) {
                return false;
            }
        }
        return true;
    }

    private static int words(List<? extends CharSequence> types) {
        int n = 0;
        for (CharSequence type : types) {
            String t = type.toString();
            n += ("J".equals(t) || "D".equals(t)) ? 2 : 1;
        }
        return n;
    }

    private static String methodKey(Method method) {
        return method.getName() + methodDescriptor(method);
    }

    private static String methodDescriptor(Method method) {
        StringBuilder sb = new StringBuilder("(");
        for (CharSequence type : method.getParameterTypes()) {
            sb.append(type);
        }
        sb.append(')').append(method.getReturnType());
        return sb.toString();
    }

    // ---------------------------------------------------------------- 数据结构

    private static final class MixinDef {
        String target;
        String sourceId = "";
        final List<InjectOp> injects = new ArrayList<>();
        final List<OverwriteOp> overwrites = new ArrayList<>();
        final List<Method> extraMethods = new ArrayList<>();
        final List<Field> extraFields = new ArrayList<>();
    }

    private static final class InjectOp {
        final Method callback;
        final String method;
        final String desc;

        InjectOp(Method callback, String method, String desc) {
            this.callback = callback;
            this.method = method;
            this.desc = desc;
        }
    }

    private static final class OverwriteOp {
        final Method methodSource;
        final String method;
        final String desc;

        OverwriteOp(Method methodSource, String method, String desc) {
            this.methodSource = methodSource;
            this.method = method;
            this.desc = desc;
        }
    }
}
