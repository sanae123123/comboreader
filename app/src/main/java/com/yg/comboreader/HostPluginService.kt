package com.yg.comboreader

import com.combo.core.component.service.BaseHostService

/**
 * 宿主端的插件 Service 代理。
 *
 * 具体干活的插件 Service（比如阅读器的朗读播放服务）由框架按 Intent 里的类名实例化，
 * 这里只是在 Manifest 里占坑的代理，前台服务类型写在 Manifest 的 service 上。
 */
class HostPluginService : BaseHostService()
