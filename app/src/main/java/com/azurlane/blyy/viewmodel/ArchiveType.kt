package com.azurlane.blyy.viewmodel

/**
 * 档案类型（数据源）。
 *
 * 一份 App 里并存多款游戏的档案，每条 [com.azurlane.blyy.data.model.Ship] 用
 * `archiveType` 字段标明归属，UI 上通过顶栏切换器切换：
 *
 * - [DOCK]     碧蓝航线（B 站 wiki，`wiki.biligame.com/blhx`）——“舰娘 / 船坞”
 * - [STUDENT]  蔚蓝档案（gamekee 旧版 SPA，`www.gamekee.com/ba`）——“学生 / 成员”
 * - [AZUR]     蓝色星原旅谣（gamekee v3，`v3.gamekee.com/azur`）——“角色 / 星原”
 *
 * 文案集中在枚举里而不是散落在各 UI 文件：档案数量从 2 涨到 3 之后，
 * 原先每个 `when (archiveType)` 都要各写一份的中文标签，统一从这里取，
 * 新增第四个档案时只需改这里。
 */
enum class ArchiveType(
    /** 图鉴顶栏标题，如「舰娘档案」 */
    val galleryTitle: String,
    /** 顶栏切换器上的短标签，如「舰娘」 */
    val switcherLabel: String,
    /** 底部导航标签，如「船坞」 */
    val navLabel: String,
    /** 收藏动作的文案：碧蓝航线叫「誓约」，其余档案叫「收藏」 */
    val favoriteLabel: String,
    /** 该档案下的条目通称（用于提示语，如「已收藏」） */
    val subjectLabel: String,
    /** 数据源站点，用于「去 Wiki」兜底与 Referer 判定 */
    val sourceSite: String
) {
    DOCK(
        galleryTitle = "舰娘档案",
        switcherLabel = "舰娘",
        navLabel = "船坞",
        favoriteLabel = "誓约",
        subjectLabel = "舰娘",
        sourceSite = "https://wiki.biligame.com/blhx/"
    ),
    STUDENT(
        galleryTitle = "学生档案",
        switcherLabel = "学生",
        navLabel = "成员",
        favoriteLabel = "收藏",
        subjectLabel = "学生",
        sourceSite = "https://www.gamekee.com/ba/"
    ),
    AZUR(
        galleryTitle = "星原档案",
        switcherLabel = "星原",
        navLabel = "星原",
        favoriteLabel = "收藏",
        subjectLabel = "角色",
        sourceSite = "https://v3.gamekee.com/azur/"
    );

    /** 该档案的条目标签是否允许「誓约」语义（只有碧蓝航线船坞有戒指） */
    val hasOath: Boolean get() = this == DOCK

    companion object {
        /** 顶栏切换器的顺序（与 UI 版式一致） */
        val switcherOrder: List<ArchiveType> = listOf(DOCK, STUDENT, AZUR)

        /** 顶栏默认保留全部切换按钮 */
        val defaultSwitcherTabs: Set<ArchiveType> = switcherOrder.toSet()

        /** 预加载轮转顺序：当前档案加载完成后，预热下一个档案 */
        fun nextForPreload(current: ArchiveType): ArchiveType =
            switcherOrder[(switcherOrder.indexOf(current) + 1) % switcherOrder.size]

        /** 从字符串安全解析（数据库/路由参数用的都是 name） */
        fun fromNameOrNull(name: String?): ArchiveType? =
            entries.firstOrNull { it.name == name }

        /**
         * 归一化用户保留的切换按钮：只保留已知档案类型、去重，并固定为顶栏顺序。
         * 这样 DataStore、备份恢复等来源即使带有脏值，也不会把未知按钮带进顶栏。
         */
        fun normalizeSwitcherTabs(tabs: Collection<ArchiveType>): Set<ArchiveType> =
            switcherOrder.filterTo(LinkedHashSet()) { it in tabs }

        /**
         * 解析 DataStore 中保存的按钮集合，并兼容旧版整组开关。
         *
         * - 新键存在（包括显式空集合）：以新键为准，未知枚举名忽略；
         * - 新键不存在：旧开关为 false → 全部隐藏，否则（true 或从未设置）→ 默认全部显示。
         */
        fun resolveSwitcherTabs(
            storedNames: Set<String>?,
            legacySwitcherEnabled: Boolean?
        ): Set<ArchiveType> = when {
            storedNames != null -> switcherOrder.filterTo(LinkedHashSet()) { it.name in storedNames }
            legacySwitcherEnabled == false -> emptySet()
            else -> defaultSwitcherTabs
        }
    }
}
