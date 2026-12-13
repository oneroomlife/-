# 蓝色星原旅谣（gamekee v3）档案适配说明

> 站点：<https://v3.gamekee.com/azur> · 数据源：gamekee v3 图鉴 JSON 接口 · 代码入口：
> `data/gamekee/v3/`、`data/repository/AzurRepository.kt`

## 1. 为什么不能用老办法抓这个站

App 原有的两条档案抓取路径：

| 档案 | 站点 | 形态 | 抓法 |
| --- | --- | --- | --- |
| 船坞（碧蓝航线） | `wiki.biligame.com/blhx` | 服务端渲染 | Jsoup 直接解析 HTML |
| 成员（蔚蓝档案） | `www.gamekee.com/ba` | Vue SPA + 局部水合 | WebView 渲染 → 注入 JS 点 tab → 抓 DOM |

`v3.gamekee.com` 是**全新一代纯客户端 SPA**（Vite/Rolldown 打包，`wiki-v2` 前端）：

- 静态 HTML 只有 `GAME WIKI` 一行启动壳，`#root` 里先放占位骨架；
- 页面所需**全部数据都通过 `/api/games/{domain}/...` 的 JSON 接口下发**，前端只负责渲染；
- 详情页的字段结构随图鉴模板变化（角色模板 `asora*/azur*`，奇波模板 `sections/media`）。

如果沿用"WebView 渲染 + 抓 DOM"：首屏要等 SPA 冷启动 + 数据请求 + 渲染（3–8 秒），
奇波图鉴的卡片还是 `<button>`（详情走弹层、没有 href），DOM 里根本拿不到 id。
因此**主路径直接走 JSON 接口**，DOM 解析只作为降级兜底保留。

## 2. 数据链路

```
刷新图鉴（列表）
  GET /api/games/azur/catalogs/navigation                 → 图鉴清单（角色图鉴 / 奇波图鉴 …）
  GET /api/games/azur/catalogs/{catalogKey}/generic/items  → 该图鉴全部条目（一次全量，无分页）
      ↓ AzurMapper.toShip
  Room `ships`（archiveType = AZUR）+ deleteStaleShips(保留收藏/生日/filterData)

打开条目（详情 / 语音 / 图集共用一次请求）
  GET /api/games/azur/catalog-entries/{businessId}?view=detail
      ↓ AzurMapper.toEntry
  CacheManager（进程内，30 分钟，按 businessId 单飞）
  Room `ship_cache`（archiveType = AZUR，detailJson / voicesJson / galleryJson 分段写）
```

关键取舍：

1. **businessId 而不是名字做主键**。条目在站内是 6 位短 id（`/azur/codex/hkkhvf`），
   改名/重名都不影响；名字只用于 UI 与本地缓存表（`ships.name` 仍是主键之一）。
2. **三个页面共用一次接口调用**。详情响应 40–200 KB，里面同时含属性、技能、资料、
   语音（含音频直链）、立绘。分别请求既慢又浪费流量，因此统一在 `loadEntry()` 取一次，
   页面按需切片。
3. **容错优先**。所有 DTO 字段有默认值，详情用 `JsonObject` 逐键容错读取：图鉴模板
   换字段、站点加 `schemaVersion`，都只影响对应那一段，不会整体反序列化失败。

## 3. 领域模型映射

### 列表 → `Ship`

| `Ship` 字段 | 来源 |
| --- | --- |
| `name` | `item.name` |
| `avatarUrl` | `item.image`（去 `?x-image-process=…`，只留 https 直链） |
| `link` | `https://v3.gamekee.com/azur/codex/{businessId}` |
| `rarity` | `directoryClassification[rarity]` → 否则 `azurStars` + “星” |
| `faction` | `directoryClassification[element]` → 否则 `azurAttributes[0].name` |
| `type` | `directoryClassification[role]` → 否则图鉴名 |
| `extra` | `businessId` |
| `filterData` | `ArchiveFacets` JSON（含固定首维「图鉴」） |

### 详情 → `ShipDetail`

在既有的 `cv/illustrator/stats/skills/equipment/acquire` 之外新增三个字段
（都带默认值，老缓存反序列化不受影响）：

- `profile: List<StatRow>` —— 资料栏（所属 / 种族 / 生日 / 武器类型 / 战斗特色 / 主属性…），
  顺序与内容完全由源站下发，客户端不写死字段名；
- `story` / `quote` —— 角色故事与台词；
- `profileTitle` —— 资料段段名（源站给的是「角色资料」/「奇波资料」）。

属性值的**单位**有个坑：`stats` 里百分比属性（暴击率/会心率）不带 `unit`，
单位只出现在 `level_stats.attributes` 上。映射器用同名属性把单位补回来，
否则详情页会出现「暴击率 5」这种看不出量纲的行。

### 语音 / 图集

- 语音：`entry.detail.asoraVoices[] { text, content, audio }` → `VoiceLine(skinName="默认",
  scene=text, dialogue=content, audioUrlCn=audio)`。奇波没有语音 → 空列表，UI 显示
  「该条目暂未收录语音」。
- 图集：`azurMedia.images` + `portrait` 按资源名分档（`hero_l/hero_get` → 立绘、
  `hero_s/head_big/hero_m` → 头像、其余 → 其他）；奇波模板递归收集 `media` 里的 https 图。
  站内开发地址（`http://10.22.11.49/…`）一律过滤——在用户设备上必然加载失败。

## 4. 筛选：从「写死 14 维」到「数据驱动的 N 维」

学生档案的 14 个维度是 wiki 固定死字段，写成 data class 最省事；星原的维度是
**服务端每张卡带一份 `directoryClassification`**，不同图鉴维度集合还不一样。
因此新增 `ArchiveFacets`（组列表 + 取值列表）序列化进 `ships.filterData`：

```json
{"groups":[
  {"key":"category","label":"图鉴","values":[{"text":"角色图鉴","value":"character"}]},
  {"key":"rarity","label":"稀有度","values":[{"text":"5星","value":"5星"}]},
  {"key":"element","label":"主属性","values":[{"text":"风属性","value":"风属性"}]}
]}
```

UI 侧把原来的 `StudentFilterBottomSheet`（写死 14 维）换成 `FacetFilterBottomSheet`
（维度来自参数），学生与星原共用一套面板：

- 学生 → `StudentFilterData.FILTER_CATEGORIES`（14 维）
- 星原 → `ArchiveFacets.categoriesOf(ships)`（图鉴 / 稀有度 / 主属性 / 定位 …）

匹配规则有两条不变量：**「全部」= 不筛选**；**条目在某维度没有数据时跳过该维度**
（数据缺失不该把条目筛没）。存量数据的完整度比较（`ShipDao.upsertShips`）也改成
`maxOf(StudentFilterData.richnessOf, ArchiveFacets.richnessOf)`，两套 JSON 互不干扰。

## 5. 降级与失败语义

| 场景 | 行为 |
| --- | --- |
| 接口 4xx/5xx（疑似改版） | 回落 WebView 渲染 `/azur/database` 解析 DOM（仅角色图鉴，奇波卡片无 href） |
| 设备连不上网 | **不**进入 WebView 兜底（省掉 20 秒白等），直接抛错，UI 显示缓存 |
| 详情/语音/图集请求失败 | 回落 `ship_cache`；连缓存都没有才向上抛错，让页面显示重试（不谎报"暂无语音"） |
| 条目本身没有该数据（奇波无语音） | 返回空列表 + **中性空态**「暂无语音资料」，不是红色报错 |
| 列表刷新失败但**有缓存** | 顶部浮一条 6 秒自动消失的胶囊提示（含「重试」），不遮挡内容、不常驻 |
| 列表刷新失败且**无缓存** | 整页错误 + 重试按钮 |
| 断网后 60 秒内再次进入 | 自动刷新退避（不重复打网络、不重复弹提示）；手动「重试」可立即再试 |

### 失败态的 UI 原则

- **有数据时用软提示**：一条胶囊（`surfaceContainerHigh` + 低饱和图标）浮在内容上方，6 秒后自动消失；
  曾经的整宽红色横幅会遮住一整行卡片，观感像"应用坏了"。
- **没数据才用硬错误**：整页错误 + 重试，避免空白页。
- **"没有内容"不是"失败"**：奇波没有语音是源站事实，重试永远修不好，因此走中性空态而不是报错。

## 5.1 同名条目

源站确实存在同名不同 id 的条目（实测：奇波图鉴里「苗鸡」「菜鸡」各两只）。
数据库主键是 `(name, archiveType)`，所以后来者会以序号后缀保存
（`苗鸡·2`），并记一条 warning —— **不丢数据**，两只都能点开各自的详情页。

## 6. 顺带修掉的存量问题

这些是接入第三份档案时暴露出来的、与「档案数量 > 2」直接相关的缺陷：

1. `PlayerSettingsDataStore` 的档案缓存时间戳只有 DOCK/STUDENT 两个常量键，
   `else` 分支把新档案的时间戳写进 DOCK 的键（刷新星原会让船坞的过期判定错乱）。
   改为按档案名动态生成键 `archive_cache_ts_<name>`，旧键名完全兼容。
2. `GalleryViewModel` 的预加载写死「另一个档案」；改为 `ArchiveType.nextForPreload` 轮转。
3. `ShipContextMenuSheet` 的 `isDock = archiveType != "STUDENT"` 会把星原当船坞，
   于是显示「誓约」与「从舰娘立绘选择」。改为 `== "DOCK"`，文案随档案切换。
4. 详情页 → 语音/图集的跳转只带名字、`studentLink` 传空串，导致学生语音/图集永远是空页。
   现在 ViewModel 在链接为空时回查数据库补齐（星原同款自愈）。
5. `GuessShipViewModel` 的出题池只在「识技能」模式收窄档案，识立绘/识语音会混入
   另一款游戏的角色。改为全部玩法都只用船坞池（池空时才退回全量）。
6. `ShipDao.getShipsByArchiveType` 的稀有度排序 CASE 只认识碧蓝/BA 的稀有度写法，
   星原的「5星/4星」落到 `ELSE 6`，图鉴里高星角色排不到前面。补上映射。

## 7. 验证

单元测试（`app/src/test`，夹具为真实接口响应的裁剪版，见
`app/src/test/resources/gamekee-v3/`）：

- `AzurMapperTest` —— 列表映射、角色/奇波两套详情模板、单位补齐、https 过滤、图集分档；
- `ArchiveFacetsTest` —— JSON 往返、完整度、面板维度顺序、缺数据不误筛；
- `AzurWebFallbackParseTest` —— 渲染态 DOM 兜底解析与脏卡片过滤。

夹具是"抓 + 裁"出来的，站点改版后重新生成即可（无需手工改代码）：

```bash
node tools/azur-fixtures/make_fixtures.mjs   # 需要能直连 v3.gamekee.com（Node 18+）
```

实机（Android 15 模拟器）验证过的链路：档案切换 → 星原列表（235 条 = 22 角色 + 215 奇波）
→ 数据驱动筛选（图鉴/稀有度/主属性）→ 角色语音（12 条，含音频）→ 图集（立绘/头像/其他）
→ 详情（属性/技能/资料/故事；奇波模板同样可用）→ 断网后列表、语音、图集均回落本地缓存。

截图（`docs/screenshots/azur/`）：

| 界面 | 截图 |
| --- | --- |
| 星原档案列表（235 条，含奇波） | [星原档案.png](screenshots/azur/星原档案.png) |
| 数据驱动筛选面板 | [星原筛选.png](screenshots/azur/星原筛选.png) |
| 切到奇波图鉴 | [奇波图鉴.png](screenshots/azur/奇波图鉴.png) |
| 角色语音页 | [星原语音.png](screenshots/azur/星原语音.png) |
| 角色图集（立绘/头像/其他） | [星原图集.png](screenshots/azur/星原图集.png) |
| 角色详情·属性 | [星原详情-属性.png](screenshots/azur/星原详情-属性.png) |
| 角色详情·故事 | [星原详情-故事.png](screenshots/azur/星原详情-故事.png) |
| 奇波详情（另一套模板） | [奇波详情.png](screenshots/azur/奇波详情.png) |
| 奇波资料栏 | [奇波资料.png](screenshots/azur/奇波资料.png) |
| 奇波无语音（中性空态） | [奇波无语音空态.png](screenshots/azur/奇波无语音空态.png) |
| 刷新失败（软提示，6 秒自动消失） | [刷新失败提示.png](screenshots/azur/刷新失败提示.png) |
| 断网时列表回退缓存 | [断网-列表回退缓存.png](screenshots/azur/断网-列表回退缓存.png) |

## 7. 2026-12-13 修复批次

### 7.1 角色卡片与缩略图不适配

**现象**：星原档案的卡片里，人物只占卡片中间一小块，上下透出卡片底色，
人像被 `ContentScale.Crop` 放大到脸部截断。

**根因**：v3 图鉴下发的 `image` 不是满幅证件照，而是带大片**透明留白**的作品图。
实测样本（`9302f12b33ee.png`）为 572×708，不透明内容只在 `x=62..475 / y=141..649`，
四边留白合计约 35%（留白是 `alpha=0`、RGB 为 255,255,255 的透明像素，不是白底）。

**修复**：`util/TransparentTrim.kt`

- `TrimTransparentEdgesTransformation`（Coil `Transformation`）在解码后按 **alpha**
  求内容包围盒并裁掉留白 —— 只认 alpha，不认白色，不会误伤角色身上的白裙子；
- 只对「星原档案 + 网络源 + 非自定义头像」生效（`ShipCard.ShipImage`），
  船坞/学生用的本地 assets 与用户自定义头像不做二次裁剪；
- 请求侧同时 `allowHardware(false)` + `size(Size.ORIGINAL)`：硬件位图读不到像素，
  而「先按卡片尺寸解码再裁留白」等于缩小又放大，会糊一次；
- 纯计算部分（`TransparentTrim.bounds/isWorthCropping`）有 JVM 单测，
  含 572×708 真实留白比例的用例。

| 修复前（图片缩在卡片中间） | 修复后（图片铺满卡片） |
| --- | --- |
| ![修复前](screenshots/azur/星原档案-修复前-图片不适配.png) | ![修复后](screenshots/azur/星原档案-修复后-图片铺满卡片.png) |

### 7.2 停留在星原档案页时闪退

**现象**：切到星原档案后停留几秒，进程被系统杀掉（崩溃报告里异常消息带着整页 HTML）。

**根因**：`util/WebViewHtmlFetcher.fetchRenderedHtml` 的收敛逻辑有竞态 ——
`onPageFinished` 在重定向/SPA 二次导航时会**多次回调**，旧实现每次都
`postDelayed { extractHtml(...) }`，而 `finished` 标志要等 `evaluateJavascript`
的回调里才置位；两次回调都通过 `!finished` 判断，随后先后 `cont.resume(html)`，
第二次抛：

```
java.lang.IllegalStateException: Already resumed, but proposed with update <html …>
    at WebViewHtmlFetcher$fetchRenderedHtml$…$onPageFinished$2$1.invoke(WebViewHtmlFetcher.kt:168)
```

**为什么在星原页炸**：这条链路被**星原网页兜底**（`AzurWebFallback`，v3 接口失败时）
和**学生档案筛选数据补齐**（`enrichStudentFilterData`）共用，两者都在 `viewModelScope`
里跑完才收敛 —— 用户已经切到星原页，后台的 WebView 才把异常抛到主线程。

**修复**：

- 收敛改为**一次性闸门**：`AtomicBoolean` CAS 保证 continuation 只 resume 一次，
  成功 / 空内容 / 加载错误 / HTTP 错误 / 超时 / 取消全部走同一个 `settle()`；
- 取 HTML 只允许调度一次（`extractScheduled`），重复的 `onPageFinished` 直接忽略；
- 轮询器带 `isCancelled` 回调，收敛后不再碰已被 `destroy()` 的 WebView。

复现与验证：旧构建在 2026-12-13 17:13:35 留下崩溃报告（栈帧同上，`WebViewHtmlFetcher.kt:168`）；
新构建在 17:29 安装后，反复进出星原/学生档案、触发多条 `WebViewHtmlFetcher` 渲染
（logcat 可见 `Injected sidebar tab click JS` / `HTML cached`），无新崩溃。
