package com.yg.comboreader.patch.api;

import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 扫描所有已安装插件的 APK，得到：
 *  - 每个类是哪个插件提供的；
 *  - 哪些插件里的 @Mixin 目标类属于另一个插件。
 *
 * 只关心「插件 → 另一个插件」的 mixin；目标是宿主类的 mixin 不会出现在 refs 里，
 * 仍然走原来的宿主补丁流程。
 */
public final class PluginMixinIndex {

    private static final String TAG = "PluginMixinIndex";

    private PluginMixinIndex() {
    }

    public static final class Ref {
        public final String sourcePluginId;
        public final String targetPluginId;
        /** 目标类点分名，例如 com.yg.comboreader.plugin.reader.ReaderPluginEntry */
        public final String targetClass;

        Ref(String sourcePluginId, String targetPluginId, String targetClass) {
            this.sourcePluginId = sourcePluginId;
            this.targetPluginId = targetPluginId;
            this.targetClass = targetClass;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Ref)) return false;
            Ref ref = (Ref) other;
            return sourcePluginId.equals(ref.sourcePluginId)
                    && targetPluginId.equals(ref.targetPluginId)
                    && targetClass.equals(ref.targetClass);
        }

        @Override
        public int hashCode() {
            int result = sourcePluginId.hashCode();
            result = 31 * result + targetPluginId.hashCode();
            result = 31 * result + targetClass.hashCode();
            return result;
        }

        @Override
        public String toString() {
            return sourcePluginId + " -> " + targetPluginId + " (" + targetClass + ")";
        }
    }

    public static final class Index {
        private final List<Ref> refs;
        private final Set<String> pluginClasses;

        Index(List<Ref> refs, Set<String> pluginClasses) {
            this.refs = Collections.unmodifiableList(refs);
            this.pluginClasses = Collections.unmodifiableSet(pluginClasses);
        }

        public List<Ref> refs() {
            return refs;
        }

        /** 所有属于某个插件的类名；宿主补丁提取时用它排除插件目标。 */
        public Set<String> pluginClasses() {
            return pluginClasses;
        }

        public List<Ref> refsForTarget(String targetPluginId) {
            List<Ref> out = new ArrayList<>();
            for (Ref ref : refs) {
                if (ref.targetPluginId.equals(targetPluginId)) {
                    out.add(ref);
                }
            }
            return out;
        }

        public List<String> sourcesOf(String targetPluginId) {
            Set<String> sources = new LinkedHashSet<>();
            for (Ref ref : refs) {
                if (ref.targetPluginId.equals(targetPluginId)) {
                    sources.add(ref.sourcePluginId);
                }
            }
            return new ArrayList<>(sources);
        }

        /** source 插件 id -> 它要打补丁的目标插件 id 集合。 */
        public Map<String, Set<String>> targetsBySource() {
            Map<String, Set<String>> out = new LinkedHashMap<>();
            for (Ref ref : refs) {
                out.computeIfAbsent(ref.sourcePluginId, k -> new LinkedHashSet<>())
                        .add(ref.targetPluginId);
            }
            return out;
        }
    }

    /**
     * @param pluginApks 插件 id -> 插件 APK 文件
     */
    public static Index scan(Map<String, File> pluginApks) {
        List<String> pluginIds = new ArrayList<>(pluginApks.keySet());
        Collections.sort(pluginIds);
        Map<String, String> classOwner = new LinkedHashMap<>();
        List<Ref> raw = new ArrayList<>();
        for (String pluginId : pluginIds) {
            File apk = pluginApks.get(pluginId);
            if (apk == null || !apk.isFile()) {
                continue;
            }
            for (String className : MixinDexExtractor.classNames(apk)) {
                classOwner.putIfAbsent(className, pluginId);
            }
            for (MixinDexExtractor.MixinClass mixin : MixinDexExtractor.scan(apk)) {
                if (mixin.target != null) {
                    raw.add(new Ref(pluginId, "", mixin.target));
                }
            }
        }

        Set<Ref> refs = new LinkedHashSet<>();
        for (Ref ref : raw) {
            String owner = classOwner.get(ref.targetClass);
            if (owner != null) {
                refs.add(new Ref(ref.sourcePluginId, owner, ref.targetClass));
            }
        }
        List<Ref> sorted = new ArrayList<>(refs);
        Collections.sort(sorted, (a, b) -> {
            int c = a.sourcePluginId.compareTo(b.sourcePluginId);
            if (c != 0) return c;
            c = a.targetPluginId.compareTo(b.targetPluginId);
            if (c != 0) return c;
            return a.targetClass.compareTo(b.targetClass);
        });
        Log.i(TAG, "插件 mixin 索引：" + sorted.size() + " 条 " + sorted);
        return new Index(sorted, classOwner.keySet());
    }
}
