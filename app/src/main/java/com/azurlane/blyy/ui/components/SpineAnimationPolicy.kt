package com.azurlane.blyy.ui.components

/**
 * Spine 动画分类（待机 / 互动 / 拖拽），3.8 与 4.x 渲染器共用同一套规则。
 *
 * **为什么必须显式列名字，而不是「取时长最长的」**：
 * 4.x 第一版用「名字带 idle，否则选时长最长」来挑待机动画，在真机数据上直接选错：
 *
 * ```
 * char/2B 的动画：attack 1.0 / dance 1.33 / move 6.0 / motou 7.4 / normal 4.67 / skill 6.0 …
 *                                   ↑ 最长的是 motou（7.4s）
 * ```
 *
 * `motou`（摸头）、`move`、`walk` 这类动画**带根位移**：循环播放时角色会走出画面再
 * 瞬移回原位，用户看到的就是「一直闪 / 一直抖」。`dead` 更糟（躺下再弹起来）。
 * 实测窗口里 `zhaohe_4` 只有 `normal`（32s）一条有效动画，说明动态皮肤的待机命名
 * 也不统一，只能靠「已知待机名优先 + 排除位移/死亡名」这套规则兜住。
 *
 * 抽成 object 是为了能对真实动画名清单做单测（[Spine4AnimationPolicyTest]），
 * 不必起 GL 线程。
 */
internal object SpineAnimationPolicy {

    /**
     * 已知待机动画名（**顺序即优先级**）。
     *
     * `stand` 系列是碧蓝 SD 小人最标准的待机；`normal` 是动态皮肤的主循环；
     * `daiji` 是日语「待機」的罗马音，部分资源直接用日文命名。
     */
    val IDLE_NAMES: List<String> = listOf(
        "stand", "stand2", "normal", "sit", "sleep", "idle", "idle2",
        "daiji", "daiji2",
        "wait", "wait2",
        "breath", "breathing"
    )

    /**
     * 拖拽动画名（长按拖动时循环播放）。
     *
     * 注意 `move` / `walk` **不在**这里：它们是带根位移的移动动画，拖动时循环会让
     * 角色持续往一个方向走、松手后瞬移回原位 —— 那正是「拖动时闪」的来源。
     * 拖拽要的是原地循环的「被抓起来」姿势（`tuozhuai`）。
     */
    val DRAG_NAMES: Set<String> = setOf("tuozhuai", "tuozhuai2", "drag", "pick", "hold")

    /**
     * 绝不能当待机/互动播放的动画名。
     *
     * - 死亡/受击：播完角色躺平，回到待机时又「弹起来」，观感就是闪
     * - 位移：`move` / `walk` / `run` / `move_left` 带根位移，循环会走出画面再瞬移回来
     */
    val EXCLUDED_NAMES: Set<String> = setOf(
        "dead", "die", "death", "broken", "break", "dmg", "damage",
        "hurt", "hit", "down", "fall", "gameover",
        "move", "move_left", "move_right", "move_up", "move_down",
        "walk", "walk_left", "walk_right", "run"
    )

    /** 候选动画（过滤掉 0 秒占位与空名） */
    private fun candidates(names: List<String>, durations: Map<String, Float>): List<String> =
        names.filter { name ->
            name.isNotBlank() && (durations[name] ?: 0f) > 0.01f
        }

    /**
     * 挑待机动画。
     *
     * 优先级：已知待机名（按 [IDLE_NAMES] 顺序）→ 名字里含 idle 的 → 未被排除的任意动画
     * → 全部（极端资源兜底，至少能出图）。
     *
     * @return null 表示骨骼里没有任何可用动画（静态骨骼），调用方应停在 setup pose
     */
    fun pickIdle(names: List<String>, durations: Map<String, Float>): String? {
        val pool = candidates(names, durations)
        if (pool.isEmpty()) return null

        // 1) 已知待机名，严格按优先级
        for (idle in IDLE_NAMES) {
            pool.firstOrNull { it.equals(idle, ignoreCase = true) }?.let { return it }
        }
        // 2) 名字里带 idle/daiji 的变体（如 idle_01、daiji_a）
        pool.firstOrNull { name ->
            val lower = name.lowercase()
            lower.contains("idle") || lower.contains("daiji") || lower.contains("stand")
        }?.let { return it }
        // 3) 排除位移/死亡后的任意一条（优先时长最长：待机通常最长）
        pool.filterNot { it.lowercase() in EXCLUDED_NAMES }
            .maxByOrNull { durations[it] ?: 0f }
            ?.let { return it }
        // 4) 兜底：全都排在排除名单里时也得能出图
        return pool.maxByOrNull { durations[it] ?: 0f }
    }

    /**
     * 点击可播的互动动画。
     *
     * 必须排除待机自身、拖拽、位移与死亡：否则点一下角色走开/躺下再回来，
     * 看起来就像画面在闪。
     */
    fun pickActions(
        names: List<String>,
        durations: Map<String, Float>,
        idle: String?
    ): List<String> = candidates(names, durations).filter { name ->
        val lower = name.lowercase()
        lower !in EXCLUDED_NAMES &&
            lower !in DRAG_NAMES &&
            !name.equals(idle, ignoreCase = true)
    }

    /** 拖拽动画（按 [DRAG_NAMES] 过滤，保持原顺序） */
    fun pickDrags(names: List<String>, durations: Map<String, Float>): List<String> =
        candidates(names, durations).filter { it.lowercase() in DRAG_NAMES }
}
