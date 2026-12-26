package com.yg.comboreader.capability.api

import android.content.Context
import android.util.Log
import com.combo.core.model.PluginInfo
import com.combo.core.runtime.PluginManager
import com.yg.comboreader.patch.api.PluginMixinIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * 插件能力运行时：读取声明、解析依赖、按顺序装载插件，并提供给插件管理页/其他插件查询。
 *
 * 装载顺序由 [CapabilityResolver] 算出来，再由这里按顺序调用
 * `PluginManager.launchPlugin`。框架原本的 `loadEnabledPlugins()` 是一把并发加载，
 * 没有能力/依赖概念；宿主现在统一走这里。
 */
object PluginCapabilityManager {

    private const val TAG = "PluginCapability"

    private val _state = MutableStateFlow(CapabilityState())
    val state: StateFlow<CapabilityState> = _state.asStateFlow()

    /** 当前已加载插件里，提供某个能力的插件 ID。 */
    fun providersOf(capabilityId: String): List<String> = _state.value.providers[capabilityId].orEmpty()

    fun has(capabilityId: String): Boolean = providersOf(capabilityId).isNotEmpty()

    fun declarationOf(pluginId: String): PluginCapabilityDeclaration? =
        _state.value.declarations[pluginId]

    /**
     * 重新读取当前插件列表/加载状态并发布快照，不触发任何加载或卸载。
     * 适合在插件管理页打开、或外部改过插件状态之后调用。
     */
    fun refresh(context: Context) {
        val installed = installedPlugins()
        val declarations = readDeclarations(context, installed)
        val loaded = loadedPluginIds()
        val plan = CapabilityResolver.resolve(declarations, enabledIds(installed))
        _state.value = CapabilityState(
            declarations = declarations,
            loadedPlugins = loaded,
            providers = loadedProviders(declarations, loaded),
            blocked = plan.blocked.filterKeys { it !in loaded },
        )
    }

    /**
     * 装载所有已启用但还没运行的插件：先解析依赖，再按提供者先于消费者的顺序逐个
     * `launchPlugin`。硬依赖满足、但运行时提供者启动失败的消费者会被跳过并记入报告。
     */
    suspend fun loadEnabled(context: Context): CapabilityLoadReport {
        PluginManager.awaitInitialization()
        val installed = installedPlugins()
        val declarations = readDeclarations(context, installed)
        val enabled = enabledIds(installed)
        val plan = CapabilityResolver.resolve(declarations, enabled)

        val loaded = loadedPluginIds().toMutableSet()
        val available = mutableLoadedProviders(declarations, loaded)
        val blocked = LinkedHashMap(plan.blocked)
        val newlyLoaded = ArrayList<String>()

        for (id in plan.order) {
            if (id in loaded) continue
            val declaration = declarations[id] ?: PluginCapabilityDeclaration(id)
            val missing = declaration.requires.filter { capability ->
                available[capability].orEmpty().none { it != id }
            }
            if (missing.isNotEmpty()) {
                blocked[id] = "缺少能力：" + missing.joinToString("、")
                continue
            }
            val started = try {
                PluginManager.launchPlugin(id)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "启动插件 $id 失败", t)
                false
            }
            if (!started) {
                blocked[id] = "启动失败"
                continue
            }
            loaded.add(id)
            newlyLoaded.add(id)
            for (capability in declaration.provides) {
                available.getOrPut(capability) { LinkedHashSet() }.add(id)
            }
        }

        val state = CapabilityState(
            declarations = declarations,
            loadedPlugins = loaded,
            providers = available.mapValues { it.value.toList() },
            blocked = blocked.filterKeys { it !in loaded },
        )
        _state.value = state
        Log.i(
            TAG,
            "能力加载完成：新载入 ${newlyLoaded.size} 个 ${newlyLoaded.joinToString(",")}；" +
                "已加载 ${loaded.size} 个；未加载 ${state.blocked}",
        )
        return CapabilityLoadReport(newlyLoaded, state.blocked, state)
    }

    /**
     * 手动启动一个插件（设置页「启动」）：硬依赖必须先有正在运行的提供者，否则不启用、
     * 不启动，直接返回缺少哪些能力。依赖满足时调用框架的启用 + 启动接口。
     */
    suspend fun startPlugin(context: Context, pluginId: String): PluginActionResult {
        PluginManager.awaitInitialization()
        val installed = installedPlugins()
        if (installed.none { it.id == pluginId }) {
            return PluginActionResult.Failed(pluginId, "插件未安装")
        }
        val declarations = readDeclarations(context, installed)
        val loaded = loadedPluginIds()
        if (pluginId in loaded) {
            refresh(context)
            return PluginActionResult.Success(pluginId)
        }

        val declaration = declarations[pluginId] ?: PluginCapabilityDeclaration(pluginId)
        // 插件间 mixin 的源插件必须先加载；否则目标插件会在没有补丁的情况下先实例化。
        val enabledMixinSources = enabledIds(installed)
        val missingMixinSources = declarations.values
            .filter { source ->
                source.pluginId in enabledMixinSources &&
                    source.pluginId != pluginId &&
                    pluginId in source.mixinTargets &&
                    source.loadPriority > declaration.loadPriority
            }
            .map { it.pluginId }
            .filter { it !in loaded }
        if (missingMixinSources.isNotEmpty()) {
            val reason = "先启动 mixin 源插件：" + missingMixinSources.joinToString("、")
            Log.i(TAG, "启动 $pluginId 被阻止：$reason")
            return PluginActionResult.Blocked(pluginId, reason)
        }
        val available = loadedProviders(declarations, loaded)
        val missing = declaration.requires.filter { capability ->
            available[capability].orEmpty().none { it != pluginId }
        }
        if (missing.isNotEmpty()) {
            val reason = "缺少能力：" + missing.joinToString("、")
            Log.i(TAG, "启动 $pluginId 被阻止：$reason")
            return PluginActionResult.Blocked(pluginId, reason)
        }

        val enabled = try {
            PluginManager.setPluginEnabled(pluginId, true)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "启用插件 $pluginId 失败", t)
            false
        }
        if (!enabled) return PluginActionResult.Failed(pluginId, "启用插件失败")

        val started = try {
            PluginManager.launchPlugin(pluginId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "启动插件 $pluginId 失败", t)
            false
        }
        if (!started) {
            try {
                PluginManager.setPluginEnabled(pluginId, false)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "回滚插件 $pluginId 启用状态失败", t)
            }
            return PluginActionResult.Failed(pluginId, "启动插件失败")
        }

        refresh(context)
        return PluginActionResult.Success(pluginId)
    }

    /**
     * 手动停止一个插件：如果还有已加载插件硬依赖它当前唯一提供的能力，则拒绝停止，
     * 返回依赖方列表；否则卸载并停用，再刷新快照。
     */
    suspend fun stopPlugin(context: Context, pluginId: String): PluginActionResult {
        val dependents = hardDependentsOf(pluginId)
        if (dependents.isNotEmpty()) {
            val reason = "这些插件依赖它提供的能力，先停止它们：" + dependents.joinToString("、")
            Log.i(TAG, "停止 $pluginId 被阻止：$reason")
            return PluginActionResult.Blocked(pluginId, reason, dependents)
        }

        try {
            PluginManager.unloadPlugin(pluginId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "停止插件 $pluginId 失败", t)
            return PluginActionResult.Failed(pluginId, "停止插件失败：${t.message ?: t.javaClass.simpleName}")
        }
        try {
            PluginManager.setPluginEnabled(pluginId, false)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "停用插件 $pluginId 失败", t)
            return PluginActionResult.Failed(pluginId, "停用插件失败：${t.message ?: t.javaClass.simpleName}")
        }

        refresh(context)
        return PluginActionResult.Success(pluginId)
    }

    /**
     * 如果现在停掉 [pluginId]，哪些已加载插件会失去唯一的硬依赖提供者？
     * 只看硬依赖；可选依赖不阻止停止。
     */
    fun hardDependentsOf(pluginId: String): List<String> {
        val snapshot = _state.value
        val result = LinkedHashSet<String>()
        for (id in snapshot.loadedPlugins) {
            if (id == pluginId) continue
            val declaration = snapshot.declarations[id] ?: continue
            val losesCapability = declaration.requires.any { capability ->
                val providers = snapshot.providers[capability].orEmpty()
                providers.isNotEmpty() && providers.all { it == pluginId }
            }
            if (losesCapability) result.add(id)
        }
        return result.sorted()
    }

    // ---------------------------------------------------------------- 内部数据读取

    private fun installedPlugins(): List<PluginInfo> =
        try {
            PluginManager.getAllInstallPlugins()
        } catch (t: Throwable) {
            Log.w(TAG, "读取已安装插件失败", t)
            emptyList()
        }

    private fun loadedPluginIds(): Set<String> =
        try {
            PluginManager.getAllPluginInstances().keys
        } catch (t: Throwable) {
            Log.w(TAG, "读取已加载插件失败", t)
            emptySet()
        }

    private fun enabledIds(installed: List<PluginInfo>): Set<String> =
        installed.asSequence().filter { it.enabled }.map { it.id }.toCollection(LinkedHashSet())

    private fun readDeclarations(
        context: Context,
        installed: List<PluginInfo>,
    ): Map<String, PluginCapabilityDeclaration> {
        val app = context.applicationContext
        val out = LinkedHashMap<String, PluginCapabilityDeclaration>()
        val mixinTargets = readMixinTargets(installed)
        for (info in installed) {
            val declaration = PluginCapabilityReader.read(app, info.id, info.path)
            out[info.id] = declaration.copy(mixinTargets = mixinTargets[info.id].orEmpty())
            Log.i(
                TAG,
                "声明 ${info.id}(priority=${declaration.loadPriority}): provides=${declaration.provides} " +
                    "requires=${declaration.requires} optional=${declaration.optionalRequires} " +
                    "mixinTargets=${out[info.id]?.mixinTargets.orEmpty()}",
            )
        }
        return out
    }

    /**
     * 扫描插件 APK 里的 @Mixin，找出「本插件的 mixin 目标类属于哪个插件」。
     * 目标是宿主类的 mixin 不在这个索引里，仍走宿主补丁流程。
     */
    private fun readMixinTargets(installed: List<PluginInfo>): Map<String, Set<String>> {
        if (installed.isEmpty()) return emptyMap()
        return try {
            val apks = LinkedHashMap<String, File>()
            for (info in installed) {
                apks[info.id] = File(info.path)
            }
            PluginMixinIndex.scan(apks).targetsBySource()
        } catch (t: Throwable) {
            Log.w(TAG, "扫描插件 mixin 目标失败", t)
            emptyMap()
        }
    }

    private fun loadedProviders(
        declarations: Map<String, PluginCapabilityDeclaration>,
        loaded: Set<String>,
    ): Map<String, List<String>> =
        mutableLoadedProviders(declarations, loaded).mapValues { it.value.toList() }

    private fun mutableLoadedProviders(
        declarations: Map<String, PluginCapabilityDeclaration>,
        loaded: Set<String>,
    ): LinkedHashMap<String, MutableSet<String>> {
        val out = LinkedHashMap<String, MutableSet<String>>()
        for (id in loaded) {
            val declaration = declarations[id] ?: continue
            for (capability in declaration.provides) {
                out.getOrPut(capability) { LinkedHashSet() }.add(id)
            }
        }
        return out
    }
}
