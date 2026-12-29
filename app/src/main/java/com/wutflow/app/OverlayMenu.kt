package com.wutflow.app

/** Only one section and (optionally) one inline editor can be visible. */
internal enum class OverlayTopic(val th: String, val en: String, val icon: Int) {
    SCAN("สแกน", "Scan", R.drawable.ic_scan),
    GAME_FEATURES("ฟังก์ชันหลักเกม", "Game functions", R.drawable.ic_profiles),
    CAPTURE("จับภาพ", "Capture", R.drawable.ic_camera),
    TOOLS("เครื่องมือ", "Tools", R.drawable.ic_tools),
    AI("อัปเดต AI", "AI", R.drawable.ic_ai),
    SETTINGS("ตั้งค่า", "Settings", R.drawable.ic_settings);

    fun label(thai: Boolean) = if (thai) th else en
}

internal enum class OverlayEditor { HARVEST, WHEAT, PLOT, SHOP, PLANS, ROTATION, LIVE, TARGET, TITLE }

internal class OverlayMenu(debug: Boolean) {
    val topics = if (debug) {
        listOf(OverlayTopic.CAPTURE, OverlayTopic.TOOLS, OverlayTopic.AI, OverlayTopic.SETTINGS)
    } else {
        listOf(OverlayTopic.SCAN, OverlayTopic.GAME_FEATURES, OverlayTopic.AI, OverlayTopic.SETTINGS)
    }
    var topic = topics.first()
        private set
    var editor: OverlayEditor? = null
        private set

    fun select(next: OverlayTopic) {
        require(next in topics) { "Topic unavailable in this mode" }
        topic = next
        editor = null
    }

    fun edit(next: OverlayEditor) {
        when (next) {
            OverlayEditor.PLANS, OverlayEditor.ROTATION, OverlayEditor.LIVE,
            OverlayEditor.HARVEST, OverlayEditor.WHEAT, OverlayEditor.PLOT, OverlayEditor.SHOP -> require(topic == OverlayTopic.GAME_FEATURES)
            OverlayEditor.TARGET -> require(topic == OverlayTopic.TOOLS)
            OverlayEditor.TITLE -> require(topic == OverlayTopic.SETTINGS)
        }
        editor = next
    }

    fun dismissEditor() { editor = null }

}

internal fun overlayTitle(value: String): String =
    value.filterNot { it.isISOControl() }.trim().ifEmpty { "WutFlow" }
