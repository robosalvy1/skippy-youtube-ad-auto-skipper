package com.skippy.adskipper.engine

data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val isNonEmpty: Boolean get() = width > 0 && height > 0

    fun contains(x: Float, y: Float): Boolean {
        if (!isNonEmpty) return false
        return x >= left && x <= right && y >= top && y <= bottom
    }

    fun containsBounds(inner: NodeBounds): Boolean {
        if (!isNonEmpty || !inner.isNonEmpty) return false
        return inner.left >= left &&
            inner.top >= top &&
            inner.right <= right &&
            inner.bottom <= bottom
    }
}

data class NodeSnapshot(
    val id: Int,
    val viewIdResourceName: String?,
    val text: String?,
    val contentDescription: String?,
    val className: String?,
    val isClickable: Boolean,
    val isEnabled: Boolean,
    val isVisibleToUser: Boolean,
    val bounds: NodeBounds,
    val children: List<NodeSnapshot> = emptyList()
) {
    fun shortResourceId(): String? {
        val raw = viewIdResourceName ?: return null
        val idx = raw.lastIndexOf(":id/")
        return if (idx >= 0) raw.substring(idx + 4) else raw
    }
}
