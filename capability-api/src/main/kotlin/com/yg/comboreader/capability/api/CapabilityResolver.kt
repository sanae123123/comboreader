package com.yg.comboreader.capability.api

import java.util.PriorityQueue

/**
 * 纯函数的插件能力依赖解析。
 *
 * 语义：
 *  - `requires` 是硬依赖：必须至少有一个已启用且未被阻止的插件提供该能力，否则本插件被阻止；
 *  - `optionalRequires` 是软依赖：只用于尽量把提供者排在前面，缺了不影响加载；
 *  - 一个能力可以多个插件提供，消费者会排在所有可用提供者之后；
 *  - 同时就绪的插件按 `plugin.loadPriority` 从大到小启动（同优先级按插件 id），
 *    用来让补丁管理这类基础设施插件先于普通插件加载；
 *  - 声明了 `provides = patch.manager` 的插件固定在所有其他插件之前加载；
 *  - 有插件间 mixin 的源插件必须比目标插件优先级高，否则源插件被阻止；
 *    合法的源插件会排在目标插件之前，保证目标实例化时补丁已经准备好；
 *  - 先尽量连软依赖一起排序；软依赖成环时退回只按硬依赖排；硬依赖成环则环上的插件都被阻止；
 *  - 被阻止的插件不再提供自己的能力，因此依赖它的插件会在下一轮被连锁阻止。
 */
object CapabilityResolver {

    fun resolve(
        declarations: Map<String, PluginCapabilityDeclaration>,
        enabledPluginIds: Set<String>,
    ): CapabilityPlan {
        val enabled = LinkedHashMap<String, PluginCapabilityDeclaration>()
        for (id in enabledPluginIds) {
            enabled[id] = declarations[id] ?: PluginCapabilityDeclaration(id)
        }

        val blocked = LinkedHashMap<String, String>()
        while (true) {
            // 硬依赖缺失会连锁：提供者被阻止后，依赖它的插件也要被阻止。
            var changed = true
            while (changed) {
                changed = false
                val available = providersByCapability(enabled.values, blocked.keys)
                for (plugin in enabled.values) {
                    if (plugin.pluginId in blocked) continue
                    val missing = plugin.requires.filter { capability ->
                        available[capability].orEmpty().none { it != plugin.pluginId }
                    }
                    if (missing.isNotEmpty()) {
                        blocked[plugin.pluginId] = "缺少能力：" + missing.joinToString("、")
                        changed = true
                    }
                }
                for (plugin in enabled.values) {
                    if (plugin.pluginId in blocked) continue
                    val invalidTarget = plugin.mixinTargets.firstOrNull { targetId ->
                        val target = enabled[targetId] ?: return@firstOrNull false
                        targetId == plugin.pluginId || plugin.loadPriority <= target.loadPriority
                    } ?: continue
                    blocked[plugin.pluginId] = if (invalidTarget == plugin.pluginId) {
                        "插件 mixin 不能以自身为目标"
                    } else {
                        val targetPriority = enabled[invalidTarget]?.loadPriority ?: 0
                        "插件 mixin 源优先级 ${plugin.loadPriority} 必须高于目标 $invalidTarget 的 $targetPriority"
                    }
                    changed = true
                }
            }

            val remaining = enabled.values.filter { it.pluginId !in blocked }
            if (remaining.isEmpty()) break

            var sorted = topoSort(remaining, includeOptional = true)
            if (sorted.cyclic.isNotEmpty()) {
                // 软依赖只是“尽量排在前面”，它成环不应该让插件加载不了。
                sorted = topoSort(remaining, includeOptional = false)
                if (sorted.cyclic.isNotEmpty()) {
                    for (id in sorted.cyclic) blocked[id] = "能力或 mixin 加载顺序成环"
                    continue
                }
            }
            return CapabilityPlan(order = sorted.order, blocked = blocked.toMap())
        }
        return CapabilityPlan(order = emptyList(), blocked = blocked.toMap())
    }

    private fun providersByCapability(
        plugins: Collection<PluginCapabilityDeclaration>,
        blockedIds: Set<String>,
    ): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        for (plugin in plugins) {
            if (plugin.pluginId in blockedIds) continue
            for (capability in plugin.provides) {
                out.getOrPut(capability) { mutableListOf() }.add(plugin.pluginId)
            }
        }
        return out
    }

    private data class TopoResult(
        val order: List<String>,
        val cyclic: Set<String>,
    )

    private fun topoSort(
        plugins: List<PluginCapabilityDeclaration>,
        includeOptional: Boolean,
    ): TopoResult {
        val byId = plugins.associateBy { it.pluginId }
        val ids = byId.keys.sorted()
        val providers = LinkedHashMap<String, MutableList<String>>()
        for (plugin in plugins) {
            for (capability in plugin.provides) {
                providers.getOrPut(capability) { mutableListOf() }.add(plugin.pluginId)
            }
        }
        val mixinSourcesByTarget = HashMap<String, MutableSet<String>>()
        for (plugin in plugins) {
            for (target in plugin.mixinTargets) {
                if (target != plugin.pluginId && target in byId) {
                    mixinSourcesByTarget.getOrPut(target) { LinkedHashSet() }.add(plugin.pluginId)
                }
            }
        }
        val patchManagerIds = plugins
            .filter { PluginCapabilityIds.PATCH_MANAGER in it.provides }
            .map { it.pluginId }
            .toSet()

        val prerequisites = HashMap<String, Set<String>>()
        for (plugin in plugins) {
            val requirements = if (includeOptional) {
                plugin.requires + plugin.optionalRequires
            } else {
                plugin.requires
            }
            val before = LinkedHashSet<String>()
            for (capability in requirements) {
                for (provider in providers[capability].orEmpty()) {
                    if (provider != plugin.pluginId && provider in byId) {
                        before.add(provider)
                    }
                }
            }
            // 有插件间 mixin 的源插件先于目标插件加载。
            before.addAll(mixinSourcesByTarget[plugin.pluginId].orEmpty())
            // 补丁管理器先装好监听；否则目标插件实例化时没人能替它换 ClassLoader。
            if (plugin.pluginId !in patchManagerIds) {
                before.addAll(patchManagerIds)
            }
            prerequisites[plugin.pluginId] = before
        }

        val indegree = ids.associateWith { prerequisites[it].orEmpty().size }.toMutableMap()
        val dependents = HashMap<String, MutableList<String>>()
        for ((id, before) in prerequisites) {
            for (provider in before) {
                dependents.getOrPut(provider) { mutableListOf() }.add(id)
            }
        }

        val queue = PriorityQueue<String>(
            compareByDescending<String> { byId[it]?.loadPriority ?: 0 }.thenBy { it },
        )
        for (id in ids) {
            if (indegree[id] == 0) queue.add(id)
        }
        val order = ArrayList<String>(ids.size)
        while (queue.isNotEmpty()) {
            val id = queue.poll()
            order.add(id)
            for (dependent in dependents[id].orEmpty()) {
                val left = (indegree[dependent] ?: 0) - 1
                indegree[dependent] = left
                if (left == 0) queue.add(dependent)
            }
        }
        val cyclic = ids.filterTo(LinkedHashSet()) { it !in order }
        return TopoResult(order = order, cyclic = cyclic)
    }
}
