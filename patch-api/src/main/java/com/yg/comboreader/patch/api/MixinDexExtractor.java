package com.yg.comboreader.patch.api;

import android.util.Log;

import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.iface.Annotation;
import org.jf.dexlib2.iface.AnnotationElement;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.MultiDexContainer;
import org.jf.dexlib2.iface.value.EncodedValue;
import org.jf.dexlib2.iface.value.StringEncodedValue;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 从插件 APK 的 classes*.dex 里读取/提取带 @Mixin 的类。
 *
 * 插件源码直接把 mixin 类编进自己的 classes.dex；PatchHost 在注册时调用这里，把
 * 「补丁定义」从插件主代码里拆出来，写到 files/mixins，交给启动阶段的
 * RuntimeMixinEngine。真正的插件实现类不会进入补丁 dex。
 *
 * 同一个 APK 里的 mixin 可能一部分打宿主、一部分打另一个插件，所以提取时支持按
 * target 类名包含/排除过滤：
 *  - 宿主补丁：排除所有属于插件的目标类；
 *  - 插件补丁：只包含目标插件拥有的那些目标类。
 *
 * 输出必须保持确定性：manifest 以提取结果的 sha256 判断补丁是否变化，如果每次
 * 提取的字节不同，会导致每轮启动都重新注册并重启。所以这里固定按类名排序后再
 * 交给 DexPool。
 */
public final class MixinDexExtractor {

    private static final String TAG = "MixinDexExtractor";
    private static final String MIXIN_ANNOTATION = "Lcom/yg/mixin/Mixin;";
    private static final String TARGET_ELEMENT = "target";

    private MixinDexExtractor() {
    }

    /** 一个 @Mixin 类及其目标类名（点分形式，如 com.foo.Bar）。 */
    public static final class MixinClass {
        public final ClassDef classDef;
        public final String target;

        MixinClass(ClassDef classDef, String target) {
            this.classDef = classDef;
            this.target = target;
        }
    }

    /** 扫描 APK 里的所有 @Mixin 类。读取失败时返回空列表。 */
    public static List<MixinClass> scan(File apk) {
        List<MixinClass> mixins = new ArrayList<>();
        try {
            MultiDexContainer<? extends DexBackedDexFile> container =
                    DexFileFactory.loadDexContainer(apk, null);
            List<String> orderedNames = new ArrayList<>(container.getDexEntryNames());
            Collections.sort(orderedNames);
            for (String dexName : orderedNames) {
                MultiDexContainer.DexEntry<? extends DexBackedDexFile> entry = container.getEntry(dexName);
                if (entry == null) {
                    continue;
                }
                DexBackedDexFile dex = entry.getDexFile();
                for (ClassDef cls : dex.getClasses()) {
                    Annotation annotation = findMixinAnnotation(cls);
                    if (annotation != null) {
                        mixins.add(new MixinClass(cls, mixinTarget(annotation)));
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "扫描插件 dex 失败: " + apk.getAbsolutePath(), t);
            return Collections.emptyList();
        }
        return mixins;
    }

    /** 扫描 APK 里所有类的点分类名，用于建立「类属于哪个插件」的索引。 */
    public static Set<String> classNames(File apk) {
        Set<String> names = new LinkedHashSet<>();
        try {
            MultiDexContainer<? extends DexBackedDexFile> container =
                    DexFileFactory.loadDexContainer(apk, null);
            List<String> orderedNames = new ArrayList<>(container.getDexEntryNames());
            Collections.sort(orderedNames);
            for (String dexName : orderedNames) {
                MultiDexContainer.DexEntry<? extends DexBackedDexFile> entry = container.getEntry(dexName);
                if (entry == null) {
                    continue;
                }
                for (ClassDef cls : entry.getDexFile().getClasses()) {
                    names.add(normalizeClassName(cls.getType()));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "扫描插件类名失败: " + apk.getAbsolutePath(), t);
        }
        return names;
    }

    /** 提取 APK 里的全部 @Mixin 类。 */
    public static byte[] extract(File apk) {
        return extract(apk, null, Collections.<String>emptySet());
    }

    /**
     * 按目标类名过滤后提取 @Mixin 类。
     *
     * @param includedTargets 只保留目标类名在这个集合里的 mixin；null 表示不过滤
     * @param excludedTargets 目标类名在这个集合里的 mixin 不保留
     * @return 补丁 dex 字节；没有剩余 mixin 或读取失败时返回 null
     */
    public static byte[] extract(File apk, Set<String> includedTargets, Set<String> excludedTargets) {
        List<MixinClass> mixins = scan(apk);
        List<ClassDef> selected = new ArrayList<>();
        for (MixinClass mixin : mixins) {
            if (includedTargets != null && !includedTargets.contains(mixin.target)) {
                continue;
            }
            if (excludedTargets != null && mixin.target != null && excludedTargets.contains(mixin.target)) {
                continue;
            }
            selected.add(mixin.classDef);
        }
        if (selected.isEmpty()) {
            Log.d(TAG, "插件没有符合条件的 @Mixin 类: " + apk.getName());
            return null;
        }

        Collections.sort(selected, new Comparator<ClassDef>() {
            @Override
            public int compare(ClassDef a, ClassDef b) {
                return a.getType().compareTo(b.getType());
            }
        });

        List<String> types = new ArrayList<>();
        try {
            DexPool pool = new DexPool(Opcodes.getDefault());
            for (ClassDef cls : selected) {
                pool.internClass(ImmutableClassDef.of(cls));
                types.add(cls.getType());
            }
            MemoryDataStore store = new MemoryDataStore(64 * 1024);
            pool.writeTo(store);
            byte[] data = store.getData();
            Log.i(TAG, "从 " + apk.getName() + " 提取 " + selected.size()
                    + " 个 mixin 类 " + types + " -> " + data.length + " 字节");
            return data;
        } catch (Throwable t) {
            Log.w(TAG, "生成 mixin dex 失败: " + apk.getAbsolutePath(), t);
            return null;
        }
    }

    /** 读取 @Mixin.target 并归一化成点分类名；没有 @Mixin 或 target 时返回 null。 */
    public static String mixinTarget(ClassDef cls) {
        Annotation annotation = findMixinAnnotation(cls);
        return annotation == null ? null : mixinTarget(annotation);
    }

    private static Annotation findMixinAnnotation(ClassDef cls) {
        for (Annotation annotation : cls.getAnnotations()) {
            if (MIXIN_ANNOTATION.equals(annotation.getType())) {
                return annotation;
            }
        }
        return null;
    }

    private static String mixinTarget(Annotation annotation) {
        for (AnnotationElement element : annotation.getElements()) {
            if (!TARGET_ELEMENT.equals(element.getName())) {
                continue;
            }
            EncodedValue value = element.getValue();
            if (value instanceof StringEncodedValue) {
                return normalizeClassName(((StringEncodedValue) value).getValue());
            }
        }
        return null;
    }

    /** "Lcom/foo/Bar;" 或 "com.foo.Bar" -> "com.foo.Bar"。 */
    public static String normalizeClassName(String raw) {
        if (raw == null) {
            return null;
        }
        String name = raw.trim();
        if (name.startsWith("L") && name.endsWith(";")) {
            name = name.substring(1, name.length() - 1);
        }
        return name.replace('/', '.');
    }
}
