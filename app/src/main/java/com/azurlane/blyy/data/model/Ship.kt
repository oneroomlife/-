package com.azurlane.blyy.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index

@Immutable
@Entity(
    tableName = "ships",
    primaryKeys = ["name", "archiveType"],
    indices = [
        Index(value = ["isFavorite"]),
        Index(value = ["archiveType"]),
        Index(value = ["isFavorite", "archiveType"])
    ]
)
data class Ship(
    val name: String,
    val avatarUrl: String,
    val borderUrl: String?,
    val link: String,     // 用于跳转详情页的 Wiki 后缀

    // 筛选字段 (对应 param1 - param4)
    val type: String,     // 驱逐, 轻巡... / 攻击类型...
    val rarity: String,   // 超稀有... / 星级...
    val faction: String,  // 皇家, 白鹰... / 学园...
    val extra: String,    // 改造, META... / 角色定位...

    val archiveType: String = "DOCK", // DOCK / STUDENT / AZUR（见 ArchiveType）
    val isFavorite: Boolean = false, // 用户收藏状态
    // 学生档案 14 维筛选数据（JSON 格式，仅 STUDENT 有效；DOCK 为空字符串）
    val filterData: String = "",
    // 生日（"MM-DD" 零填充格式，空 = 未知）。数据源为打包的静态名单
    // assets/blhx_birthdays.json（wiki「舰船生日」聚合页离线抓取），
    // 由 BirthdaySeed 首次运行/档案刷新时回填，wiki 在线刷新不覆盖已有值
    val birthday: String = ""
)
