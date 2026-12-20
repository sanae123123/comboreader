package com.yg.comboreader.book.api

/**
 * 一本书。字段刻意保持扁平，方便直接落盘成 json。
 */
data class Book(
    val id: String,
    val title: String,
    val author: String = "",
    /** epub / txt / pdf，小写不带点 */
    val format: String,
    val filePath: String,
    val coverPath: String? = null,
    val sizeBytes: Long = 0L,
    val addedAt: Long = 0L,
    /** 阅读进度 0f..1f */
    val progress: Float = 0f,
    val favorite: Boolean = false,
    val lastOpenedAt: Long = 0L,
) {
    val readableSize: String
        get() = when {
            sizeBytes >= 1024L * 1024L -> "%.1f MB".format(sizeBytes / 1024f / 1024f)
            sizeBytes >= 1024L -> "%.0f KB".format(sizeBytes / 1024f)
            else -> "$sizeBytes B"
        }
}