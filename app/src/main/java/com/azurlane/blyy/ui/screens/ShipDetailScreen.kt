package com.azurlane.blyy.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.azurlane.blyy.data.model.Ship
import com.azurlane.blyy.data.model.ShipDetail
import com.azurlane.blyy.data.model.SkillRow
import com.azurlane.blyy.data.model.StatRow
import com.azurlane.blyy.ui.components.BlyyScreenScaffold
import com.azurlane.blyy.ui.components.BlyyTabRow
import com.azurlane.blyy.ui.components.BlyyTopBar
import com.azurlane.blyy.ui.theme.AppSpacing
import com.azurlane.blyy.ui.theme.AppTypography
import com.azurlane.blyy.util.CustomAvatarManager
import com.azurlane.blyy.util.LocalAvatarResolver
import com.azurlane.blyy.viewmodel.ArchiveType
import com.azurlane.blyy.viewmodel.ShipDetailUiState
import com.azurlane.blyy.viewmodel.ShipDetailViewModel

/**
 * 舰娘详情页（站内档案）。
 *
 * 解决的老问题：以前点「Wiki」直接开外部浏览器，用户出去就回不来。
 * 现在站内先给出**三块**信息：
 * 1. 基本档案（本地 Room：阵营/舰种/稀有度/生日 + 头像，秒开、离线可用）；
 * 2. 数值与技能、装备（wiki 抓取 + `ship_cache` 缓存，可手动刷新）；
 * 3. 角色档案（性格/萌点等，来自既有 `fetchCharacterInfo` 链路）。
 *
 * 数据拿不到时不装作有：明确给"数据暂缺 → 去 Wiki"的出口。
 */
@Composable
fun ShipDetailScreen(
    shipName: String,
    archiveType: String,
    onBack: () -> Unit,
    onOpenVoice: (String, String) -> Unit,
    onOpenGallery: (String, String) -> Unit,
    /** (条目名, 详情页直链)；直链为空时由调用方按档案类型兜底（biligame wiki 等） */
    onOpenWiki: (String, String) -> Unit,
    viewModel: ShipDetailViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var tabIndex by remember { mutableIntStateOf(0) }
    // 星原档案（gamekee v3）的资料来源不同：没有"装备"这一栏，但有完整的资料与故事
    val isAzur = ArchiveType.fromNameOrNull(archiveType) == ArchiveType.AZUR

    LaunchedEffect(shipName, archiveType) {
        viewModel.load(shipName, archiveType)
    }

    BlyyScreenScaffold(
        topBar = {
            BlyyTopBar(
                title = shipName,
                subtitle = ArchiveType.fromNameOrNull(archiveType)?.galleryTitle ?: "舰娘档案",
                onBackClick = onBack,
                actions = {
                    IconButton(onClick = { viewModel.refresh() }, enabled = !state.isRefreshing) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(onClick = { onOpenWiki(shipName, state.ship?.link.orEmpty()) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "在 Wiki 打开",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // 首次加载与手动刷新都要有可见反馈：详情页的四块数据来自不同链路，
            // 没有任何指示时页面会先渲染一排"暂未解析到…"，像是坏了
            if (state.isRefreshing || state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    horizontal = AppSpacing.Screen.Horizontal,
                    vertical = AppSpacing.Sm
                ),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.Sm)
            ) {
                item(key = "hero") {
                    HeroCard(state = state, onOpenVoice = onOpenVoice, onOpenGallery = onOpenGallery)
                }
                item(key = "tabs") {
                    // 星原档案没有装备栏，改用「资料 / 故事」两栏承载 profile 与 story 字段
                    val tabs = if (isAzur) {
                        listOf("属性", "技能", "资料", "故事")
                    } else {
                        listOf("属性", "技能", "装备", "档案")
                    }
                    BlyyTabRow(
                        tabs = tabs,
                        selectedIndex = tabIndex,
                        onTabSelected = { tabIndex = it }
                    )
                }

                if (state.isLoading) {
                    item(key = "loading_hint") { EmptyHint("正在读取档案…") }
                } else {
                    when (tabIndex) {
                        0 -> statsItems(state.detail)
                        1 -> skillItems(state.detail)
                        2 -> if (isAzur) {
                            azurProfileItems(state, onOpenWiki = onOpenWiki)
                        } else {
                            equipmentItems(state.detail)
                        }
                        else -> if (isAzur) {
                            azurStoryItems(state.detail)
                        } else {
                            profileItems(state, onOpenWiki = onOpenWiki)
                        }
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(AppSpacing.Xxl))
                }
            }
        }
    }
}

// ─────────────────────────────── 头部 ───────────────────────────────

@Composable
private fun HeroCard(
    state: ShipDetailUiState,
    onOpenVoice: (String, String) -> Unit,
    onOpenGallery: (String, String) -> Unit
) {
    val ship = state.ship
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppSpacing.Corner.Md),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(modifier = Modifier.padding(AppSpacing.Md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(ship)
                Spacer(modifier = Modifier.width(AppSpacing.Md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.shipName,
                        style = AppTypography.TitleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(AppSpacing.Xxs))
                    val chips = buildList {
                        ship?.faction?.takeIf { it.isNotBlank() }?.let { add(it) }
                        ship?.type?.takeIf { it.isNotBlank() }?.let { add(it) }
                        ship?.rarity?.takeIf { it.isNotBlank() }?.let { add(it) }
                        ship?.birthday?.takeIf { it.isNotBlank() }?.let { add("生日 $it") }
                    }
                    if (chips.isEmpty()) {
                        Text(
                            text = "基础资料待联网补全",
                            style = AppTypography.LabelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Xxs)) {
                            chips.take(3).forEach { InfoChip(it) }
                        }
                        if (chips.size > 3) {
                            Spacer(modifier = Modifier.height(AppSpacing.Xxs))
                            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Xxs)) {
                                chips.drop(3).forEach { InfoChip(it) }
                            }
                        }
                    }
                    val sub = state.detail.subtitle
                    if (sub.isNotBlank()) {
                        Spacer(modifier = Modifier.height(AppSpacing.Xxs))
                        Text(
                            text = sub,
                            style = AppTypography.LabelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(AppSpacing.Md))
            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Sm)) {
                FilledTonalButton(onClick = { onOpenVoice(state.shipName, ship?.avatarUrl.orEmpty()) }) {
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(AppSpacing.Xxs))
                    Text("语音")
                }
                FilledTonalButton(onClick = { onOpenGallery(state.shipName, ship?.avatarUrl.orEmpty()) }) {
                    Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(AppSpacing.Xxs))
                    Text("立绘")
                }
            }
        }
    }
}

@Composable
private fun Avatar(ship: Ship?) {
    val context = LocalContext.current
    // 与船坞卡片同一条解析链：自定义头像 > 本地高清 assets（誓约优先 _h 婚皮）> 网络 URL。
    // 详情页以前只吃 ship.avatarUrl，于是船坞里明明是本地图，点进来又变成网页图。
    val avatarRevision by CustomAvatarManager.revision.collectAsStateWithLifecycle()
    val customFile = remember(ship?.name, ship?.archiveType, avatarRevision) {
        ship?.let { CustomAvatarManager.resolveFile(context, it.name, it.archiveType) }
    }
    val avatarModel = remember(ship?.name, ship?.avatarUrl, ship?.archiveType, ship?.isFavorite, avatarRevision) {
        ship?.let {
            val localFirst = LocalAvatarResolver.resolveOrDefault(
                context, it.name, it.archiveType, it.isFavorite, it.avatarUrl
            )
            CustomAvatarManager.resolveOrDefault(context, it.name, it.archiveType, localFirst)
        }?.takeIf { it.isNotBlank() }
    }
    // 自定义头像是同路径覆盖写：内存缓存键必须带上 lastModified，否则换图后仍显示旧图
    val request = remember(avatarModel, customFile?.lastModified()) {
        avatarModel?.let { model ->
            ImageRequest.Builder(context)
                .data(model)
                .apply {
                    customFile?.let { memoryCacheKey("${it.absolutePath}#rev${it.lastModified()}") }
                }
                .crossfade(true)
                .build()
        }
    }
    Box(
        modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = ship?.name?.take(1).orEmpty().ifBlank { "舰" },
                style = AppTypography.TitleMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun InfoChip(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(AppSpacing.Corner.Sm))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
            .padding(horizontal = AppSpacing.Xs, vertical = 2.dp)
    ) {
        Text(
            text = text,
            style = AppTypography.LabelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

// ─────────────────────────────── 各 Tab 内容 ───────────────────────────────

private fun androidx.compose.foundation.lazy.LazyListScope.statsItems(detail: ShipDetail) {
    if (detail.stats.isEmpty()) {
        item(key = "stats_empty") { EmptyHint("暂未解析到属性数据，可点右上角刷新或前往 Wiki") }
        return
    }
    item(key = "stats_header") {
        SectionLabel(text = "基础属性", trailing = "${detail.stats.size} 项")
    }
    items(detail.stats, key = { "stat_${it.label}" }) { row -> StatRowItem(row) }
}

@Composable
private fun StatRowItem(row: StatRow) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AppSpacing.Corner.Sm))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = AppSpacing.Md, vertical = AppSpacing.Sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = row.label,
            style = AppTypography.BodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = row.value,
            style = AppTypography.NumericHud,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.skillItems(detail: ShipDetail) {
    if (detail.skills.isEmpty()) {
        item(key = "skills_empty") { EmptyHint("暂未解析到技能数据，可点右上角刷新或前往 Wiki") }
        return
    }
    item(key = "skills_header") {
        SectionLabel(text = "技能", trailing = "${detail.skills.size} 个")
    }
    items(detail.skills, key = { "skill_${it.name}" }) { skill -> SkillItem(skill) }
}

@Composable
private fun SkillItem(skill: SkillRow) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppSpacing.Corner.Md),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(AppSpacing.Md)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.Md)
            ) {
                // 技能图标（与「技能识舰娘」共用同一份解析结果：wiki 直链、原图 128px）
                if (skill.iconUrl.isNotBlank()) {
                    AsyncImage(
                        model = skill.iconUrl,
                        contentDescription = null,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(AppSpacing.Corner.Sm)),
                        contentScale = ContentScale.Fit
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = skill.name,
                        style = AppTypography.TitleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (skill.badge.isNotBlank()) {
                        Text(
                            text = "技能标记：${skill.badge}",
                            style = AppTypography.LabelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (skill.description.isNotBlank()) {
                Spacer(modifier = Modifier.height(AppSpacing.Xxs))
                Text(
                    text = skill.description,
                    style = AppTypography.BodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // wiki 有些技能描述带整段数值表；限行避免单张卡占满一屏
                    maxLines = 12,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * 装备页。
 *
 * 之前的实现把每个"装备名"渲染成一条带 `·` 的全宽卡片，wiki 解析噪声
 * （1 / - / 2 / 3 / 装备说明 / 技能名）会原样漏到界面上（见用户反馈截图）。
 * 现在：解析层已做严格过滤，界面也改成"槽位徽标 + 名称"的列表，并在末尾标注数据来源。
 */
private fun androidx.compose.foundation.lazy.LazyListScope.equipmentItems(detail: ShipDetail) {
    if (detail.equipment.isEmpty() && detail.acquire.isBlank()) {
        item(key = "equip_empty") { EmptyHint("暂未解析到装备数据，可点右上角刷新或前往 Wiki") }
        return
    }

    if (detail.equipment.isNotEmpty()) {
        item(key = "equip_header") {
            SectionLabel(text = "初始装备", trailing = "${detail.equipment.size} 件")
        }
        itemsIndexed(
            items = detail.equipment,
            key = { index, name -> "equip_${index}_$name" }
        ) { index, name -> EquipmentRow(index = index + 1, name = name) }
    }

    if (detail.acquire.isNotBlank()) {
        item(key = "acquire") {
            Column {
                SectionLabel(text = "获取方式")
                Spacer(modifier = Modifier.height(AppSpacing.Xs))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(AppSpacing.Corner.Md),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    )
                ) {
                    Text(
                        text = detail.acquire,
                        style = AppTypography.BodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(AppSpacing.Md)
                    )
                }
            }
        }
    }

    item(key = "equip_source") {
        Text(
            text = "数据来自 wiki 舰船页，可能滞后于游戏版本",
            style = AppTypography.LabelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.padding(top = AppSpacing.Xs)
        )
    }
}

/** 装备行：槽位徽标 + 名称（两行以内，长名截断） */
@Composable
private fun EquipmentRow(index: Int, name: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AppSpacing.Corner.Sm))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = AppSpacing.Md, vertical = AppSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "$index",
                style = AppTypography.LabelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.width(AppSpacing.Sm))
        Text(
            text = name,
            style = AppTypography.BodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 分区小标题（左标题 + 右侧计数） */
@Composable
private fun SectionLabel(text: String, trailing: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            style = AppTypography.LabelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                style = AppTypography.LabelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.profileItems(
    state: ShipDetailUiState,
    onOpenWiki: (String, String) -> Unit
) {
    val profile = state.profile
    val rows = buildList {
        if (profile.identity.isNotBlank()) add("身份" to profile.identity)
        if (profile.personality.isNotBlank()) add("性格" to profile.personality)
        if (profile.keywords.isNotBlank()) add("关键词" to profile.keywords)
        if (profile.possessions.isNotBlank()) add("持有物" to profile.possessions)
        if (profile.hairColor.isNotBlank()) add("发色" to profile.hairColor)
        if (profile.eyeColor.isNotBlank()) add("瞳色" to profile.eyeColor)
        if (profile.moePoints.isNotBlank()) add("萌点" to profile.moePoints)
        if (state.detail.cv.isNotBlank()) add("声优" to state.detail.cv)
        if (state.detail.illustrator.isNotBlank()) add("画师" to state.detail.illustrator)
    }
    if (rows.isEmpty()) {
        item(key = "profile_empty") {
            EmptyHint("角色档案暂缺，可前往 Wiki 查看完整设定")
        }
    } else {
        items(rows, key = { "profile_${it.first}" }) { (label, value) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(AppSpacing.Corner.Sm))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = AppSpacing.Md, vertical = AppSpacing.Sm),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = label,
                    style = AppTypography.BodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(64.dp)
                )
                Text(
                    text = value,
                    style = AppTypography.BodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
    item(key = "profile_wiki") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            FilledTonalButton(onClick = { onOpenWiki(state.shipName, state.ship?.link.orEmpty()) }) {
                Icon(
                    Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(AppSpacing.Xxs))
                Text("在 Wiki 查看完整资料")
            }
        }
    }
}

/**
 * 星原档案「资料」栏：所属 / 种族 / 生日 / 武器类型 / 战斗特色 / 主属性 …
 *
 * 维度与顺序都由源站下发（`asoraProfile` + `traits`），这里只做渲染，
 * 不写死任何字段名 —— 源站加一栏（例如「时装日期」）不需要改客户端。
 */
private fun androidx.compose.foundation.lazy.LazyListScope.azurProfileItems(
    state: ShipDetailUiState,
    onOpenWiki: (String, String) -> Unit
) {
    val rows = state.detail.profile
    if (rows.isEmpty()) {
        item(key = "azur_profile_empty") {
            EmptyHint("资料暂缺，可前往 Wiki 查看完整设定")
        }
    } else {
        item(key = "azur_profile_header") {
            // 段名跟随源站：角色是「角色资料」、奇波是「奇波资料」
            SectionLabel(
                text = state.detail.profileTitle.ifBlank { "角色资料" },
                trailing = "${rows.size} 项"
            )
        }
        items(rows, key = { "azur_profile_${it.label}" }) { row -> StatRowItem(row) }
    }
    item(key = "azur_profile_wiki") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            FilledTonalButton(onClick = { onOpenWiki(state.shipName, state.ship?.link.orEmpty()) }) {
                Icon(
                    Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(AppSpacing.Xxs))
                Text("在 Wiki 查看完整资料")
            }
        }
    }
}

/**
 * 星原档案「故事」栏：角色介绍正文 + 台词。
 *
 * 源站把这两段放在「角色资料」段落里（`text` / `quote`），也有的条目只有 `story`，
 * 映射层已经统一进了 [ShipDetail.story] 与 [ShipDetail.quote]。
 */
private fun androidx.compose.foundation.lazy.LazyListScope.azurStoryItems(detail: ShipDetail) {
    if (detail.story.isBlank() && detail.quote.isBlank()) {
        item(key = "azur_story_empty") { EmptyHint("暂无故事文本") }
        return
    }
    if (detail.story.isNotBlank()) {
        item(key = "azur_story_header") {
            SectionLabel(text = if (detail.profileTitle.contains("奇波")) "奇波故事" else "角色故事")
        }
        item(key = "azur_story_body") {
            Text(
                text = detail.story,
                style = AppTypography.BodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(AppSpacing.Corner.Sm))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(AppSpacing.Md)
            )
        }
    }
    if (detail.quote.isNotBlank()) {
        item(key = "azur_quote_header") { SectionLabel(text = "台词") }
        item(key = "azur_quote_body") {
            Text(
                text = detail.quote,
                style = AppTypography.BodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(AppSpacing.Corner.Sm))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                    .padding(AppSpacing.Md)
            )
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AppSpacing.Corner.Md))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
            .padding(AppSpacing.Lg),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = AppTypography.BodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
