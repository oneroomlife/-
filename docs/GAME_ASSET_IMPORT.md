# 游戏资源导入（独立功能 · 技术说明）

> 目标：把碧蓝航线 `AssetBundles/` 下的四类资源包（Live2D / SD 小人 / 动态皮肤 / 静态立绘）
> 在手机上直接解析成**可渲染**的本地资源，并提供独立的扫描、导入、库管理与查看界面。
>
> 本文记录实现结构、格式结论、边界与已知限制。Live2D 的逆向细节见
> [LIVE2D_BUNDLE_IMPORT.md](LIVE2D_BUNDLE_IMPORT.md)。

---

## 1. 为什么要独立成模块

原先「游戏资源包导入」是 Live2D 皮肤库里的一个子页面（`live2d/bundles`），
扫描器、索引、UI 都与 Live2D 强耦合，只能处理 `live2d/` 目录、只能产出 Cubism 模型。
新增 SD 小人 / 动态皮肤 / 静态立绘后，这套耦合会带来三个问题：

1. **状态互相污染**：三类资源的「已导入」状态与 Live2D 共用一份索引，判断条件不同；
2. **入口歧义**：用户从「Live2D 皮肤库」进入后，看到的却是四类资源的混合列表；
3. **产物目录混放**：非 Cubism 产物塞进 Live2D 模型库会让皮肤库扫描报「无法识别」。

因此把导入链路整体抽到独立功能（`util/gameimport` + `ui/screens/gameimport`）：

- Live2D 皮肤库**只保留**本地文件夹 / zip 导入（`Live2dImporter`）；
- 游戏资源包（四类）统一走新模块，从侧栏「游戏资源导入」进入；
- 皮肤库里的「从游戏资源包导入」入口只是**跳转**到新模块并预选 Live2D 类型。

---

## 2. 资源形态与判定

| 类型 | 游戏目录 | 包内结构 | 产物 | 渲染 |
|------|----------|----------|------|------|
| [LIVE2D] | `live2d/` | MonoBehaviour 内嵌 moc3 + 贴图 + Mecanim 动作 | `<id>.model3.json` / `model.moc3` / `textures/*.png` / `motions/*` | pixi-live2d-display（WebView） |
| [SD_CHAR] | `char/`（含 `metaship/`） | `*.skel` + `*.atlas` TextAsset + 贴图 | `<name>.skel` / `<name>.atlas` / `<page>.png` / `spine.json` | libgdx Spine 3.8 |
| [DYNAMIC_SKIN] | `spinepainting/` 的 `*_res` | 同上（骨骼包在 `_res` 内） | 同上（多骨骼时同一目录多套） | libgdx Spine 3.8 |
| [PAINTING] | `painting/` 的 `*_tex`（+ 同名 prefab） | **碎片图集** + 拼装 Mesh；prefab 里是 MeshImage 图层树 | `painting.png` / `painting.json` | Compose 图片 + 双指缩放 |
| [LOADING_BG] | `loadingbg/`（+ `loadingbg_hx/`） | 1~2 张 1920×1080 贴图（同名多尺寸） | 同上（RAW 模式） | Compose 图片 + 导出 |

### 判定顺序（以包内容为准，路径只作兜底）

1. MonoBehaviour 里出现 `MOC3` 魔数 → **Live2D**
2. 有 `*.skel` TextAsset（配 `*.atlas`）→ **Spine**（类型取包内 `AssetBundle.m_Name` 前缀，
   如 `char/xxx` / `spinepainting/xxx`）
3. 有 ≥512×512 的 Texture2D → **静态立绘**（`_tex` 包内的网格/图层信息决定能否还原成整图）
4. 其余（GameObject / CanvasRenderer / 材质）→ **预制体空壳**，提示用户改选同名的
   `_tex` / `_res` 包

扫描阶段按目录 + 后缀先做粗筛，避免把几百个预制体都列出来：

- `painting` 只列 `_tex`
- `spinepainting` 只列 `_res`
- `char` / `live2d` 目录本身即资源
- 统一跳过 `<128KB`、`shader` / `dependencies` / `manifest` / `hashes` 等文件

---

## 3. 提取链路

```
游戏私有目录 .ys/.unity3d
   │ Shizuku: listFilesPage（分页）/ copyTo（唯一导入来源，避免 SAF 目录树带来的半成品与权限问题）
   ▼
cacheDir/game_bundles/<id>_<size>.src
   │ GameBundleImporter.importLocal
   ├── UnityBundleSession.open → BundleProbe.probe          （一次解压，镜像复用）
   ├── 分流：
   │     Live2D  → AlLive2dExtractor.extract
   │     Spine   → SpineBundleExtractor.extract
   │     Painting→ PaintingBundleExtractor.extract（+ 同名 prefab / _rw 图层 / UI 图集）
   ├── 产物写入 <base>/.game_assets_staging/<kind>/<id>/
   └── rename 落库到 <externalFilesDir>/game_assets/<kind>/<id>/
   ▼
索引 filesDir/game_import_index.json（记录管線版本 / 大小 / mtime）
```

关键点：

1. **一次解压**：`UnityBundleSession` 与 `AlLive2dExtractor` 共用同一份镜像缓存
   （`cacheDir/al_live2d/<name>-<len>-<mtime>.img`），探测完再提取不会重复解压 30MB+ 的包。
2. **原子落库**：暂存目录与资源根同分区，`rename` 即原子切换；失败时暂存整体删除，
   目标目录保持原样，不会留下打不开的空目录。
3. **索引防重复**：`pipelineVersion` 按类型比较，产物结构升级后旧记录自动判为「有更新」。
   首次启动会把旧 `live2d_bundle_index.json` 迁移过来，老用户不会掉「已导入」状态。
4. **id 分配**：同一来源重新导入复用原 id；id 被别的来源占用时追加路径哈希后缀，
   避免两个包互相覆盖。
5. **立绘要多复制几个文件**：扫描阶段按名字挑出 `painting/<名字>`（prefab）、
   图层包与共享 UI 图集（官方客户端叫 `ui/commonui_atlas`，部分客户端带 `.ys`），
   随主包一起复制到 `cacheDir/game_bundles/`
   （导入结束即删）。没有 prefab 就只能还原单层，没有 `_rw` 就只剩背景。
   图层包的命名是**变体夹在中间**的：`2b_hx` 的人物层叫 `2b_rw_hx_tex`，
   所以判定规则是「去掉变体标记后比较基础名 + 图层关键字」，并要求图层包的
   变体集合是主包变体集合的子集（见 `PaintingCompanionRules`）。
   判定必须**一次遍历建索引**：`painting` 有 1 万+ 文件、候选立绘 6000+，
   逐个候选扫全目录是 O(N²)（实测 6900 万次字符串解析，扫描卡 4 分钟）。

---

## 4. Spine 提取的三个坑（都会导致「导入成功但黑屏/撕裂」）

### 4.1 贴图必须按图集页名命名

`.atlas` 第一段是页文件名（`zhezhi_2.png`），`TextureAtlas` 按这个相对路径找图片。
落盘时必须以页名（含子目录）为准，不能沿用 Texture2D 的 `m_Name`。

### 4.2 多页图集

动态皮肤常见 3~4 页（`zhezhi_2` 3 页、`zhuzi_2_DOA` 4 页）。
每页单独解码落盘，贴图与页按「去扩展名、忽略大小写」匹配；页缺失或尺寸不符直接报错，
而不是静默产出黑块。

### 4.3 `rotate: 90/180/270`（Spine 4 写法）

实测 13 个测试包里有 35 个区域使用角度写法：

```
body_shadow2
  rotate: 270
  xy: 2005, 513
  size: 2202, 1501
```

libgdx 1.13 的 `TextureAtlas` 只认 `true/false`（`Boolean.parseBoolean("270") == false`），
会把它们当作**未旋转**，渲染成方向错误、边缘撕裂的图。导入时按几何等价关系归一化：

| 原值 | 改写为 | 像素处理 | 页上包围盒 |
|------|--------|----------|------------|
| 0 / `false` | `false` | 无 | `(w, h)` |
| 90 / `true` | `true` | 无 | `(h, w)` |
| 180 | `false` | 区域旋转 180° | `(w, h)` |
| 270 | `true` | 区域旋转 180° | `(h, w)` |

像素处理在 `IntArray` 阶段完成（`BitmapPixelOps.rotate180`），
避免「不可变 Bitmap 无法 setPixels」与「多占一张 4096² 位图」两个问题。

### 4.4 图集过大时同步缩放

贴图页最长边上限默认 4096（`SpineBundleExtractor.DEFAULT_MAX_PAGE_SIDE`）。
超过时**同时**缩放页尺寸与区域 `xy/size/orig/offset`，并让贴图按缩放后的页尺寸解码，
否则 UV 与像素对不上。

---

## 5. 静态立绘：把碎片图集还原成整图

这是 v3 管线重写的部分。原先的实现（v1/v2）把 `_tex` 包里的**图集本身**当成成品：
一张 1024×556 的横图里散落着几十块人物碎片、舰装、背景，用户看到的就是
「拼不起来、人物错位」——不是缩放问题，是**画面根本没拼**。

### 5.1 游戏是怎么画的

| 文件 | 内容 | 作用 |
|------|------|------|
| `painting/<名字>_tex` | 1 张 Texture2D + 1 个 `<名字>-mesh` + Sprite | 图层贴图 + **拼装网格**（顶点 = 画面坐标，UV = 图集坐标） |
| `painting/<名字>`（无后缀） | MeshImage 图层树 + RectTransform | 决定各图层（背景/人物/舰装/前景）**摆在哪里、多大** |
| `ui/commonui_atlas` | 共享 UI 图集 | 少数立绘的装饰层 |

游戏运行时：每个 `MeshImage` 用 `mMesh` 把图集拼成一张图，再按 RectTransform
（锚点/尺寸/轴心/位置/缩放）叠到画布上。**离线还原 = 这两步都做**。

### 5.2 三级还原策略（`PaintingComposer`）

| 模式 | 触发条件 | 结果 |
|------|----------|------|
| `layout` | 有 prefab（导入时随主包一起复制） | 逐图层还原 + 按布局叠放，与游戏内一致 |
| `mesh` | 只有 `_tex` 包 | 用包内网格把碎片拼成整图（经典立绘只有一层） |
| `raw` | 既无 prefab 也无网格 | 贴图本身就是成品（老资源），原样导出 |

侧车 `painting.json` 记录 `mode / layers / skippedLayers / atlas`，查看器与卡片
据此显示「N 层合成 / 网格还原」，不再是含糊的「分层素材」。

### 5.3 五个坑（都会导致「拼不起来 / 错位」）

1. **图集不是成品**：必须按网格三角形从图集采样；直接展示 PNG 必然是碎片拼贴。
2. **方向**：网格 y 向上、位图行号向下；UV 的 v 也向上。顶点按 `py = maxY - y`、
   采样行按 `(1 - v) * texHeight` 映射，翻错一处就是整图镜像。
3. **UV 越界串色**：图集碎片紧挨着打包，双线性采样跨出碎片边界会吸到隔壁碎片的
   颜色（人物边缘出现彩色描边）。采样坐标要**夹紧到三角形自身的 UV 包围盒**，
   这样尺度 1:1 时采样点正好落在纹素中心，既不模糊也不串色。
4. **浮点被截断**：RectTransform 的锚点/轴心全是 `0..1` 的小数，
   类型树读取器如果走 `toLong()` 就会把 `0.5` 读成 `0`——布局全零，图层挤到原点。
   `UnityValues.float()` 专供这类字段（`0.5→0` 这个坑实测让整张立绘错位到左上角）。
5. **prefab 根节点的缩放不参与布局**：碧蓝的立绘根节点普遍带 `0.53` 的缩放
   （用于适配屏幕），按常规矩阵乘进去会让所有图层整体缩掉一半。ALPA 的
   `ExtendedTransform` 明确忽略根节点自身缩放，本实现照搬。

### 5.4 内存与尺寸

- 图集按 `maxSide`（默认 4096）解码，取完像素立即 `recycle()`，峰值只有
  「一张图集 + 光栅化结果」；
- 输出画布 = 主图层声明的贴图尺寸（`mRawSpriteSize`，`2b_2` 即 2048×1206），
  与布局换算差 ≤2px 时吸附，避免整层被重采样；
- 只有真正需要缩放的图层（`_rw` 人物层 1730→770）才走 `drawBitmap(src→dstRect)`。

## 5.5 过场图（loadingbg）与资源导出

### 5.5.1 过场图

`AssetBundles/loadingbg/` 下是加载/过场插画，结构与立绘完全不同：**没有网格、没有 prefab**，
每个包只有 1~2 张同名贴图（`bg_1` 的 1920×1080 与 1024×576 都叫 `bg_1`），和谐版单独放在
`loadingbg_hx/`。

因此过场图直接复用立绘提取器的 **RAW 模式**：

- 扫描：`GameAssetKind.LOADING_BG` 声明 `siblingDirs = ["loadingbg_hx"]`，四类目录并发列举时
  把兄弟目录一起列，资源 id 带目录后缀（`bg_1` / `bg_1_hx`）避免撞名；
- 选图：同名多尺寸时**取面积最大的那份**（旧策略取「第一个匹配」，会随机拿到 1024 预览图）；
- 产物：`painting.png` + `painting.json`（`mode=raw`），查看器与立绘共用同一套 UI。

### 5.5.2 导出

查看器顶栏的下载按钮把当前图片写到用户可见目录（与语音/相册的下载共用 `Downloads/BLYY/`）：

```
Downloads/BLYY/Painting/<显示名>_<资源id>.png     静态立绘
Downloads/BLYY/LoadingBg/<显示名>_<资源id>.png    过场图
```

- 文件名同时带**可读名**与**稳定 id**：`2B · 须臾的休憩_2b_2.png`，
  显示名方便人找，id 保证不同皮肤不重名；
- 非法字符（`/ \ : * ? " < > |`）替换成 `_`，超长截断到 80 字符；
- API 29+ 走 MediaStore（免存储权限），同名由系统追加 ` (1)`。

### 5.5.3 设备能力：ASTC 6x6 与 CPU 软件解码兜底

过场图与 **SD 小人**的贴图都是 **ASTC 6x6**（Unity `TextureFormat=50`），而部分 GPU
（模拟器、低端机）只实现 ASTC 4x4：`glCompressedTexImage2D` 直接返回 `GL_INVALID_VALUE`，
旧版本表现为「导入成功但解码失败 / 黑屏」。

现在分成两步：能上硬件就上硬件，上不去就**在 CPU 上解**。

| 环节 | 实现 |
|------|------|
| 能力探测 | `CompressedTextureDecoder.astcBlockSupport()` 用 1x1 离屏上下文对每种块尺寸上传**一个块**，看 GL 是否报错；成功结果缓存，失败最多重试 3 次。返回 `Set<Int>?`：`null` = **探测本身不可用**（拿不到 GLES3 上下文），与「探测成功但只支持 4x4」是两回事 |
| 路由 | `decode()`：ASTC 且硬件不支持该块尺寸 → 直接走 `decodeAstcSoftware()`；硬件支持但 GL 抛异常（驱动报错 / 上下文被回收 / 后台线程拿不到 GLES3）→ **同样回退软件解码**。注意：**ETC1/ETC2 没有软件兜底**，ETC 一律走 GL |
| 软件解码 | `AstcDecoder`：纯 Kotlin，无 EGL / GL 依赖，覆盖 2D 全部块尺寸（4x4…12x12、8x5、10x6）、1~4 分区、双平面权重、16 种 CEM（含 HDR 7/11/14/15）、void-extent 与保留块 |
| 结果 | ASTC 两条路径都输出 `ARGB_8888`（自上而下），`maxSize` 都用 `round` 计算目标尺寸。旁路的 RGBA32 / 未压缩纹理仍在 `UnityTextureExtractor` 里用截断取整，同一边界下可能差 1px |

**行序（最容易踩、也最难自查的坑）**：Unity 的压缩纹理是**自下而上**（OpenGL 约定）存的，
参考实现原样返回，而 Android 位图要求自上而下。GL 路径靠「上传 → 读回 → 按行倒序」隐式翻转，
CPU 路径必须在写像素时显式翻转（`AstcDecoder.decode(flipVertical = true)`）。
漏了这一步的表现不是「图坏了」，而是：
- 过场图整张上下颠倒（文字倒着读）；
- Spine 图集每个区域都采到镜像位置 → **SD 小人「混乱错位」**。

正确性用**块级黄金样本**兜住：`app/src/test/resources/astc/` 有 8 种块尺寸 × 240 个随机块
+ 32 个特殊块（共 1952 条），以及 7 张整图样本（含 37×41、13×7 这类非块整数倍尺寸），
由「参考实现 + 权重夹紧补丁」（`tools/astc_fixture/`）生成，`AstcDecoderFixtureTest`
逐块比对像素 SHA-256。规范外的越界块标成 `unsafe`，只校验「不崩 + 输出确定」。

代价与提示：CPU 解码一张 1920×1080 的 ASTC 6x6（5.76 万块）在桌面 JVM 实测 **140ms/张**，
手机端约数百毫秒；且只在**导入时**发生一次（产物是 PNG），不影响浏览性能。
CPU 路径对超过 4M 像素的大图会「边解边降采样」直接按目标尺寸输出，避免「全尺寸 int[] + 位图 +
缩放位图」三份内存同时在峰值；GL 路径没有这层保护（仍按全尺寸上传 + 读回）。

界面提示因此分成两句（文案由 `DeviceCapabilityNotice.of()` 按探测结果三态生成）：

| 探测结果 | 提示 code | 文案 |
|---|---|---|
| 支持 6x6 | — | 不显示 |
| 不支持 6x6 | `astc6_software` | 「当前 GPU 未硬件支持 ASTC 6x6：SD 小人与过场图会自动改用 CPU 解码（画质一致，单张大图解码会慢一些）」 |
| 探测不可用 | `astc_probe_unavailable` | 「暂时读不到本机 GPU 的 ASTC 能力：…（画质一致，单张大图解码会慢一些）；重启应用后会重新探测」 |

提示卡右下角有 **「不再提示」**：点击后按 code 记入 DataStore
（`game_import_dismissed_notices`，`Set<String>`），此后该条提示不再显示；同时弹出
「已隐藏设备解码提示 · 撤销」横幅，8 秒内可点撤销恢复。按 code 而不是一个布尔值，
是为了将来新增别的设备提示时不会连带被静默掉。

### 5.5.4 立绘完整性自检（「个别舰娘少素材」）

有些皮肤的画面并不是「一张图」，而是 **`_tex` 图集 + MeshImage 声明的矩形**共同决定：
`mRawSpriteSize` 给出画布尺寸，`mMesh` 给出真正有几何体的区域。两者不一致时，
画面上就会出现「少了上半身/头部」。

实测 `painting/beiqi_tex`（贝奇默认皮肤，客户端 2026-10 版本）：

| 项 | 数值 |
|----|------|
| 图集 | 1024×418（ASTC 4x4） |
| prefab 声明的画布 | 606×979 |
| `beiqi-mesh` 顶点/三角形 | 120 / 60 |
| mesh 实际覆盖高度 | 754（**77%**，顶部 23% 无几何体） |

也就是说这个包里的图集**本身就没有头部/上半身像素**（左右两半都核对过），
网格也只覆盖到胸口以上一点点 —— 属于「游戏内资源没下全 / 该皮肤为分层资源」，
不是解码问题。因此导入时会做一次覆盖率自检并如实记录：

```json
"warning": "顶部约 23% 没有几何体覆盖（该立绘可能还有未下载的图层包，建议先在游戏内打开一次再重新导入）"
```

- 判据：`mesh.height / layer.height < 0.85` 记为缺层（低于 15% 的空白多是正常留白，不报警）；
- 查看器副标题直接显示这条提示，避免用户以为是导入坏了；
- 对照组：`22_tex`（1024×524 → 858×1024）、`beiqi_2_tex` 都是 `warning: null`，不误报。

### 5.6 游戏导入的 SD 小人如何进入秘书舰

`game_assets/char/<id>/` 里解出来的小人（`<name>.skel` + `.atlas` + 页 PNG + `spine.json`）
和秘书舰原先的 SD 资源库（`blhx_sd/`）是两套目录。打通方式不是复制文件，而是**让资源库多扫一个根**：

| 环节 | 做法 |
|------|------|
| 索引 | `SDResourceManager.buildIndex()` 额外扫描 `game_assets/char/*`，资源 id 加 `game/` 前缀（`game/boge`），来源标记 `GAME_IMPORT` |
| 皮肤 | 同一目录多套骨骼按 `.skel` 名后缀区分（`boge` → 默认、`boge_g` → 改造…），与 `blhx_sd` 一致 |
| 预览 | 优先用 `spine.json` 里主骨骼的第一页，其次同名 PNG（避免拿到别的皮肤的页） |
| 舰名 | `Live2dNameResolver` 启动时注册 `shipNameProvider`，把拼音目录名反查成中文舰名，秘书舰据此联动语音/立绘 |
| 按舰名回退 | `blhx_sd` 里没有该舰娘时，自动回退到游戏导入的小人（先比中文名，再比拼音前缀） |
| 选择 | SD 资源管理页列出全部资源，游戏导入的标「游戏导入」徽章；**只读**（重命名/删除仍归游戏资源导入模块） |
| 刷新 | 每次导入 / 删除 / 重命名 SD 资源后调用 `SDResourceManager.onGameImportChanged()`，选择器立刻可见 |

### 5.6.1 「游戏资源导入 → 今日秘书舰」的完整链路（2026-10 打通）

两条功能共用同一份产物目录（`game_assets/char/<id>/`），但历史上只「看起来」连通，
实际有三处断点，全部已修：

| 断点 | 现象 | 根因 | 修复 |
|------|------|------|------|
| ①索引早退 | SD 资源库里**一个游戏导入的小人都看不到** | `SDResourceManager.buildIndex()` 在 `blhx_sd/` 不存在时 `return emptyMap()`，后面扫 `game_assets/char` 的代码根本没执行；新用户往往从没手工放过 SD 资源，正好命中 | 本地目录不存在只记日志、继续扫游戏导入资源；日志会写明「本地 0，游戏导入 N」 |
| ②只能单向 | 在导入页看到小人，却要回秘书舰设置里翻资源库 | 导入页卡片只有「查看 / 重新导入」 | 已导入的 SD 卡片新增**「设为今日秘书舰」**：`GameImportIntent.SetAsSecretary` → `SecretaryManager.setSdResourceId("game/<id>")`，一次点击完成 |
| ③按舰名匹配走不到 | 没 pin、也没有网络立绘时小人整块不显示；皮肤选择器显示「未找到 SD 资源」 | 渲染门槛与皮肤列表都只看 `figureUrl / webChibiUrl / sdResourceId`，`SDResourceManager.resolve(…, shipName)` 这条「按舰名回退到游戏导入资源」的路径被绕过 | ① 状态新增 `sdAvailable`（IO 线程算「当前秘书舰能不能解析出 SD」），悬浮窗/主界面/Service 三处门槛统一带上它；② `SdSkinSelector` 未 pin 时先走统一 `resolve`（含游戏导入），再退回 `LocalSdResolver`；③ 监听 `LocalSdResolver.revision`，导入/删除后立刻重算 |

另外补了**悬空 pin 自愈**：游戏导入页删除/改名后，`sdResourceId` 会指向不存在的资源，
过去表现为「设置里显示已选择、画面却什么都没有」。现在 `SecretaryManager` 检出后自动清除
pin 并回退到舰名匹配（不动舰名/语音）。

验证（模拟器实测，pin 与不 pin 两条路都走通）：

```
SDResourceManager: buildIndex: 本地 SD 目录不存在（只扫游戏导入资源）：…/blhx_sd
SDResourceManager: buildIndex: 发现 2 个资源（本地 0，游戏导入 2）
SecretaryManager: sdAvailable=true（ship=2B, pin=game/2b）   # 卡片一键设置
SecretaryManager: sdAvailable=true（ship=2B, pin=）          # 清除 pin 后按舰名回退
SpineSdView: Loaded Spine asset=2B … Started idle animation: stand
```

**查看器的两个坑（都会让小人「看着像坏了」）**：

1. **待机动画不能按「attachment 覆盖率」选**。`char/2b` 的 `dead` 覆盖率最高（倒地时部件反而全开），
   旧逻辑按覆盖率排序就把 `dead` 选成待机 —— 一进查看器就是「躺在地上的一团」。
   现在按「命中已知待机名（stand/normal/sit…）→ 排除死亡/受击名 → 覆盖率 → 时长」四级排序。
2. **取景边界要用真正会播放的那条动画**。旧逻辑取所有 idle 名的**并集**，`sit`/`sleep`
   会把包围盒撑大（2B 并集 829 高，`stand` 只有 801 但重心完全不同），
   模型被缩成一小块还偏到右下。现在改用 `idleCoverageOrder.first()` 的边界重新采样。

顺带修掉一个断点：`SecretaryShipSettingsScreen` 早就接收了 `onOpenSdGallery` 回调，
但界面上从来没有渲染入口——用户在设置里根本进不去 SD 资源库（导入的小人自然也选不到）。
现在「SD 小人」分区里补了资源库卡片（管理 / 清除），入口与秘书舰的悬浮小人同屏。

### 5.7 舰娘名匹配统一引擎（ShipNameMatcher）

历史上船坞头像（`AvatarMatcher`）与秘书舰 SD（`LocalSdResolver`）各自实现了一套
拼音匹配：6 个同义函数两份拷贝、两张**互相冲突**的别名表（「贝露」一边 `HDN401`
一边 `peineiluopo`；「泛用型布里/试作型布里MKII」在 SD 表里都指向 `buli_super`），
策略顺序、阈值也各不相同——同一舰娘在不同界面可能匹配到不同资源。

现在统一到 [ShipNameMatcher]（纯 Kotlin，无 Context，可 JVM 全量回归）：

| 级别 | 策略 | 例子 |
|------|------|------|
| ALIAS | 别名精确（**有序候选**，按索引实际存在者择优） | 贝露→HDN401 / 倔强→juejiang |
| SPECIAL | 变体优先：META→`_alter`、μ兵装→`_idol`、小X→`_younv`、`.改`→`_g` | 长春.改→changchun_g |
| TAIL_MARK | 尾部标记：`霞(DOA)`→`xia_doa`、`天城CV`→`tiancheng_cv` | |
| PINYIN | 全拼精确（含变体名全拼，`大黄蜂II`→`dahuangfengII`） | |
| CONTAINING | 候选以「拼音_非皮肤后缀」开头 | suixiang_doa |
| PREFIX | 候选是全拼前缀（音节边界对齐） | wuerlixi ← 乌尔里希·冯·胡滕 |
| FUZZY | 全拼的音节对齐子串（占比闸门） | qinli ← 五河琴里 |
| INITIALS | 首字母缩写 | welxfht ← 乌尔里希冯胡滕 |
| SEGMENTS | 逐字拼音前 N 段拼接 | |
| TYPO | 拼写容错（Damerau-Levenshtein ≤1/≤2） | jueqiang→juejiang |

关键语义（从旧实现继承并固化）：

- **音节边界闸门**：前缀/子串类匹配必须落在逐字拼音的边界上
  （"水星号" ≠ "彗星"，防跨字拼接误配）；
- **皮肤形态硬性不回退**：META / μ兵装 / `.改` 的专属资源缺失时返回 null，
  绝不显示基础舰娘的形象（显示错图比显示空白更糟）；
- **变体不剥离进全拼**：`大黄蜂II` 的全拼是 `dahuangfengii`（命中 `dahuangfengII.webp`），
  `小赤城` 是 `xiaochicheng`——变体只影响「带后缀」的优先尝试；
- **别名冲突按存在性择优**：`贝露` 保留 `[HDN401, peineiluopo]` 双候选，
  哪个在当前索引里存在用哪个（船坞用 HDN401，永远不会误配皇家舰佩内洛珀）；
- **SD 特有别名隔离**：`哈里森→molisen` 只在 SD 匹配生效（船坞头像会触发撞车审计）。

消费方：船坞头像（`AvatarMatcher.match/matchOath` 委托）、秘书舰 SD
（`LocalSdResolver.resolve` 委托）、`Live2dNameResolver` 反查（变体剥离走 `keyParts`）、
`AvatarAssetIndex`（候选基名走 `keyParts`）——游戏资源导入的显示名
（`2b_2` → 「2B · 换装2」）与头像封面因此自动受益。

回归：`AvatarMatcherTest`（1004 舰全量语料 + 零撞车审计）、
`ShipNameMatcherTest`（单点语义 10 组）、`PinyinSyllableAlignTest` 全部通过。

本轮在已提交的引擎骨架上修复的三个实际缺陷：

1. **尾部标记污染全拼**：`大黄蜂II` 曾因剥掉 `II` 只能撞上"大黄蜂"、`霞(DOA)` 曾拼出
   `xiadoa_doa` 永远命中不了 `xia_doa`——现在 core 恒为原文（全拼保留 `ii`），
   剥标记的基名单独存放专供「拼音_标记」尝试；
2. **别名大小写**：表里的 `HDN401` / `zhixiao_DOA` 是大写写法，而索引键全为小写，
   直接 `index[alias]` 永远落空（"贝露"才会误配皇家舰佩内洛珀）——统一小写比对；
3. **SD 接入**：`LocalSdResolver` 886 行旧实现（含冲突 MANUAL_MAP）删除，
   委托引擎并启用 `SD_EXTRA_ALIASES`；反向包含放行联动标记后缀
   （`mengmeng_tolove` 是梦梦的唯一资源）而仍拒绝皮肤形态。

## 6. 目录布局

```
<externalFilesDir>/
├── live2d/<id>/…                    # Live2D（沿用 Live2dLibrary，未迁移）
├── game_assets/
│   ├── char/<id>/                   # SD 小人：<name>.skel/.atlas + 页 PNG + spine.json
│   ├── spinepainting/<id>/          # 动态皮肤：同上（多骨骼时为多套）
│   └── painting/<id>/               # 静态立绘：painting.png + painting.json
└── .game_assets_staging/<kind>/<id>/ # 解包暂存（不在资源根下，不会被扫描）
```

侧车文件：

- `spine.json`：`{ kind, primary, skeletons[{name, version, pages}], textureSize, source, createdAt }`
- `painting.json`：`{ file, width, height, unityFormat, source, createdAt }`

侧车缺失时（如手工拷贝目录）按目录内容推断：骨架名取 `*.skel` 文件名、版本读二进制包头、
页数取 `*.png` 数量。

Spine 二进制版本读取注意：字符串长度是 **`len + 1`** 编码（`0` = null、`1` = 空串），
少减 1 会把紧跟 hash 的 `0x07` 当成长度 7 的字符串，导致版本号乱码。

---

## 7. 界面

`GameImportScreen`（侧栏「游戏资源导入」）：

- **资源包**分区：Shizuku 状态卡 → 类型筛选（全部/Live2D/SD/动态/立绘，带计数）→
  全部导入（**唯一入口**：按 Shizuku 扫描结果批量导入，不再提供 SAF 选文件/选文件夹）→
  进度卡（可停止）→ 搜索 → 资源包卡片（状态：待导入 / 已导入 / 有更新 / 失败，
  失败直接展示原因）
- **已导入**分区：类型筛选 → 两列网格（立绘显示原图、Spine 显示头像兜底/类型占位）→
  长按详情（骨骼/页数/版本/占用/来源）→ 打开 / 重命名 / 删除

`GameAssetViewerScreen`：

- Spine：`SpineSdView`（GLES2 + libgdx 3.8）全屏渲染；**单指拖动平移、双指缩放、
  双击复位**，顶栏另有「适应屏幕」；不再有动作列表/倍速条等悬浮控制层
- 立绘 / 过场图：`ZoomableImage` 双指缩放；顶栏下载按钮导出到 `Downloads/BLYY/`；
  立绘副标题注明还原方式（「N 层合成」/「网格还原」）
  与成因——立绘不是一张图，而是图集 + 网格 + 图层布局拼出来的
- Live2D 资源不经过这里（跳转原 Live2D 查看器，陪伴模式等能力保持不变）
- 退出走**两段式淡出**而不是直接 pop：查看器持有 `contentAlpha: Animatable`，
  返回手势/返回键先触发 `requestExit()`，160ms 内把顶栏与图片（`graphicsLayer.alpha`）
  和 Spine 模型（GL 侧 `skel.color.a`，见下）一起淡到 0，动画结束后才 `popBackStack()`。
  GLSurfaceView 的 Surface 是 SurfaceFlinger 的独立图层，**不吃 Compose 的 alpha**，
  所以模型必须靠 `SkeletonRenderer` 的顶点色（`alpha = skeletonColor.a * slotColor.a
  * color.a`）淡出，并且在 `contentAlpha ≤ 0.004` 时直接跳过 draw call
- `onDispose` 里**先 `visibility = GONE` 再 `onPause()`**：`GONE` 同步撤层不阻塞，
  `onPause()` 会等 GL 线程收尾约一帧，放到后面就不会压在退场动画的最后一帧上
- `gameimport/view` 路由单独覆盖转场（进入/返回进入只 fade 250ms，退出 90ms 淡出）：
  不再套用全局 slide，避免 GL 图层与滑动位移不同步
- 返回列表后 `SecretaryChibiOverlay` 的挂载推迟 380ms（`ChibiRemountDelayMillis`），
  等 pop 转场结束再重建 EGL 上下文 + 上传纹理，转场窗口内不再出现掉帧

导航要点：两个新路由（`gameimport`、`gameimport/view/{kind}/{assetId}`）已加入
「全屏页隐藏底部导航 / 关闭抽屉手势 / 遮蔽悬浮秘书舰」三处判断，与 Live2D 查看器一致。

---

## 8. 测试

`resource/test/` 提供四类真实资源包（Live2D 6 个、char 4 个、painting 11 个、spinepainting 10 个）。
无设备时可在桌面用 `.work_tmp` 下的 Python 校验脚本对 `resource/test` 逐包核对（页↔贴图匹配、区域越界、旋转区域数量）。

自动化覆盖（JVM）：

| 测试 | 覆盖 |
|------|------|
| `GameAssetNamingTest` | 后缀剥离（`_tex`/`_res`）、变体识别、id 归一、路径→类型 |
| `SpineAtlasParserTest` | 多页解析、区域名带空格、缩放改写坐标、`rotate` 归一化与包围盒；含**真实图集**（`zhezhi_2.atlas`：3 页 103 区域 8 个角度旋转）断言 |
| `SpineBinaryHeaderTest` | `len+1` 字符串编码、版本识别、损坏数据兜底 |
| `CompressedTextureFormatTest` | ASTC 4x4/5x5/6x6/8x8/10x10/12x12、ETC2/ETC1、RGB/RGBA 变体 |
| `GameBundleProbeTest` | 六个真实包逐一断言：类型、骨骼/图集名、Spine 版本、贴图格式与尺寸 |
| `GameBundleSweepTest` | `resource/test` 全量 29 个包分类扫描（6 Live2D / 4 char / 10 painting / 9 spinepainting） |
| `MeshRasterizerTest` | 1:1 逐像素、放大四角对齐、UV 夹紧不串色、透明区、重叠合成、退化网格 |
| `PaintingLayoutTest` | 真实 prefab（`2b_2`）：根节点/画布/图层尺寸/落点（人物层 770×911 @ (666,253)）|
| `PaintingMeshRealDataTest` | 4 个真实包 + 真实图集：网格还原的画布尺寸、覆盖率，并与独立实现逐像素比对 |

格式侧的结论用 `resource/test` 的真实包逐一核对过（页面尺寸、页↔贴图匹配、
区域是否落在页内、版本号）：29 个包全部分类正确，8 个 Spine 包的页/贴图/包围盒校验全部通过。

---

## 9. 已知限制

- 仅支持 **ASTC / ETC2 / ETC1 / RGBA32** 贴图；DXT/PVRTC 等桌面/老机型格式会给出明确错误。
- Spine 运行时固定 **3.8**：`3.7/3.8` 可直接加载；4.x 骨骼能提取但运行时会报版本不匹配
  （导入时会记录版本并在详情页展示）。
- 图集页默认**保持原分辨率（4096）**：降采样会让线性过滤把相邻区域像素带进来，
  出现「边缘发白、部件重影」。为容纳 4096² 位图（约 64MB），manifest 开启
  `android:largeHeap`；仅 `memoryClass < 128MB` 的极端设备才降到 2048。
- 导入来源只有 Shizuku（游戏目录）；不再提供 SAF 选文件 / 选文件夹。
- 动态皮肤的 `*_hx` 等变体作为**独立骨骼**提取，同一目录多套，查看器可切换。
- 静态立绘的**差分表情**（`paintingface/<名字>`）尚未合成：产物是无表情底图。
  表情是独立 Sprite 组，需要额外复制该目录下的包，之后再叠到 prefab 的 `face` 槽。
- 装饰层只有复制到 `ui/commonui_atlas` 时才会参与合成；该包缺失时图层被跳过
  （界面仍正常，只是少了商店贴纸/角标一类的小装饰）。
- `_rw`（人物层）/`_bjN`（背景条）仍是**图层**而不是独立立绘：扫描时只列主包，
  但它们会作为附属包参与合成。
- 设备 GPU 只支持 ASTC 4x4（模拟器常见）时，过场图与 SD 小人（ASTC 6x6）走 **CPU 软件解码**：
  已不再黑屏，只比硬件解码慢（单张大图几十毫秒，仅导入时一次）。
- ETC2 / ETC1 仍只走 GL 通路（游戏现网资源都是 ASTC，这两条是兼容老包的旁路）；
  若某天遇到「只支持 ETC2 的包 + 不支持 GLES3 的设备」，同样需要补软件解码。

---

## 10. 真机 / 模拟器联调记录（含已修问题）

在 Android 模拟器（x86_64, API 35, 720×1280，Adreno 740 字符串 + ASTC 4x4 可用）接入真实游戏资源包
（`live2d 271 / char 1401 / spinepainting 219 / painting 6218`）逐项验证，暴露出四个问题：

| # | 现象 | 根因 | 修复 |
|---|------|------|------|
| 1 | 扫描结果里「立绘 0」，其它三类正常 | `painting` 目录 1.2 万+ 文件，一次性 `listFiles` 返回约 1.3MB，**超过 Binder 单次回复上限** → `TransactionTooLargeException`（表现为 `DeadObjectException`），shell 进程被打挂 | AIDL 增加 `listFilesPage`：服务端缓存目录快照，按页（600 条 / 64KB）返回；客户端循环取完。桥接层加 `isBinderAlive` 校验与一次重绑重试 |
| 2 | Spine 资源导入成功但查看器黑屏，日志 `EOFException at SkeletonBinary.readString` | TypeTree 把 TextAsset 的 `m_Script` 声明成 `string`，按 UTF-8 解码再编码把二进制 `.skel` 里的非 UTF-8 字节替换成 `U+FFFD`（实测 200KB 中 3.7 万个） | 新增 `UnityTextAssetReader`：按「对齐长度 + 原始字节」直接读，跳过文本解码；`.skel` 写出后校验版本号，解析不出 3.x 直接报错而不是产出损坏资源；Spine 管线版本 1 → 2 触发旧产物重解包 |
| 3 | 查看器底部「随机动作」按钮被裁掉一半 | 缩放条 `weight(1f)` + 右侧按钮在 720dp 宽下超宽 | 去掉冗余按钮（顶栏已有随机动作入口），缩放条独占剩余宽度，倍率文字右对齐 |
| 4 | `char`（SD 小人）导入失败：`GL 错误 0x501` | 该模拟器的 GLES 实现只支持 **ASTC 4x4**，`char` 包用的是 **ASTC 6x6**（Unity `TextureFormat=50`） | 保留 4x4/5x5/6x6…全量映射（真机 Adreno/Mali 支持），并补充「按块整数倍补齐尺寸」重试；仍失败时给出可读提示：当前 GPU 不支持该块尺寸、模拟器通常只有 4x4 |
| 5 | 动态皮肤局部错位/撕裂（`rotate:180/270` 的区域跑到别的位置） | `.atlas` 的 `xy` 是**左下原点**，而解码后的位图是自上而下；翻转矩形直接用了 `y`，等于把区域上下镜像到页的另一侧 | 归一化时换算成图片坐标 `topY = pageHeight - (y + boxH)`；同时把图集页上限放宽到「≥256MB 堆即 4096」，常见皮肤不再缩放，消除取整误差 |
| 6 | 退出查看器后模型残留在上一屏，退场动画最后一帧掉帧 | ① `setZOrderOnTop(true)` 的 SurfaceView 是独立图层，不参与 Compose 的 alpha/位移，只靠 Compose 移除必然晚一步；② `onDispose` 在退场动画**结束后**才执行，且其中 `onPause()` 会阻塞一帧 | 两段式淡出（详见 §7）：`contentAlpha` 动画驱动 Compose 内容与 GL 顶点 alpha 同步淡出 → 再 `popBackStack()`；`onDispose` 改为先 `visibility = GONE` 再 `onPause()`；`gameimport/view` 路由改为纯 fade 转场 |
| 7 | 只在 `com.bilibili.azurlane` 下找资源，渠道服/外服扫不到 | 包名写死 | 已知包名列表（国服/EN/JP/KR/TW）+ `Android/data/<包名>` 自动发现兜底 |
| 8 | 动态皮肤「部件边缘发白、重影、撕裂」 | 图集页被降采样到 3072/2048，图集区域之间的窄 padding 在缩放后被线性过滤串色 | 默认 4096 原分辨率 + `largeHeap`；仍保留「按边界反推宽高」的精确缩放实现给极端设备 |
| 9 | 返回列表的瞬间卡顿一下 | 返回时 `SecretaryChibiOverlay` 立刻重建 GLSurfaceView（新 EGL 上下文 + Spine 纹理上传），压在 pop 转场的同一批帧里 | chibi 重新挂载推迟 `ChibiRemountDelayMillis = 380ms`，躲开转场帧预算；隐藏仍瞬时 |
| 10 | 进入「游戏资源导入」长时间卡在「正在扫描游戏资源目录…」（实测约 4 分钟） | 附属包判定写成了「每个候选扫一遍全目录」：6382 个候选 × 10881 个文件名 ≈ 6900 万次 `split/lowercase/joinToString`。列举本身只占 0.7s（服务端 `buildListing` 10 881 项 561ms） | ① 附属包改为**一次遍历**建 `基础名→文件` / `主包→图层` 两张索引，候选 O(1) 查表（374→162ms）；② 四类目录**并发列举**，服务端快照改成多槽 LRU（单槽会被彼此顶掉、每次重建整棵目录）；③ 每行只 `split` 一次，候选判定与文件名索引同一循环。实测 **1082ms**（列举 594ms + 附属包 162ms + 其余 320ms） |
| 11 | `2b_hx` 导入后只有背景、没有人物（`layers=1/4`，跳过 3 层） | 换装图层命名是**变体夹在中间**：`2b_rw_hx_tex`、`2b_bj1_hx_tex`，旧规则只认 `<主包>_` 前缀，全部漏掉 | 改为变体感知：拆名时把变体标记（`hx/n/doa/shophx/buildhx`）从任意位置摘出，图层包要求「基础名 = 主包基础名 + 图层关键字」且变体集合是主包子集；prefab 要求完全同名。实测同一资源从 `1 层（跳过 3）` 变为 **`4 层（跳过 0）`**，查看器显示「2048×1800 · 4 层合成」 |
| 12 | **release 包「Shizuku 已连接却扫描不到任何资源」**（debug 包正常） | R8 把 `BlyyShellService::class.java.name` 折叠成字符串常量后，服务实现类变成「只被字符串引用」：类名保留、**构造器与全部 AIDL 方法被删**（`build/outputs/mapping/release/usage.txt` 里能直接看到）。Shizuku 在独立进程里反射 `newInstance(Context)` 失败 → 绑定回调永远不来 → `discoverRoots()` 吞掉异常返回空表，UI 只显示「未找到资源目录」 | ① `proguard-rules.pro` 增加 keep（服务类 + `<init>(Context)` + AIDL 包 + `rikka.shizuku` 入口）；② 绑定层加**真实 `ping()` 往返**校验与一次重绑重试；③ `discoverRoots()` 不再吞异常，失败原因上浮成可读文案。release APK 实测：`mapping.txt` 里服务类名与 `<init>` 保持原名，`classes.dex` 中 `listFilesPage` / `copyTo` 均在 |
| 13 | Shizuku 连上后页面顶部一直挂着「Shizuku 已连接（v13）」横幅 | 提示卡无条件渲染，连接成功后成了纯噪音 | `ShellState` 新增 `SERVICE_UNREACHABLE`（权限给了但服务不通），提示卡只在 `NOT_RUNNING / NO_PERMISSION / SERVICE_UNREACHABLE` 时出现；`READY` 时整张卡片从列表移除，空态文案也改成「点右上角刷新」而不是教用户去连 Shizuku |
| 14 | 模拟器上 SD 小人（ASTC 6x6）导入后黑屏 | 该 GPU 只实现 ASTC 4x4 | 见 §5.5.3：新增纯 Kotlin `AstcDecoder` 兜底 + 1952 条块级对拍夹具；`canDecode()` 不再依赖 GPU 能力 |
| 15 | **过场图整张上下颠倒；SD 小人「混乱错位」** | CPU 解码漏了行序翻转：Unity 压缩纹理自下而上，位图要求自上而下。GL 路径靠读回时倒序隐式翻转，CPU 路径直接按原序写入 | `AstcDecoder.decode(flipVertical = true)`：未缩放与降采样两条路径都在写目标行时翻转；新增两条单测（翻转 = 解完全尺寸后倒序、降采样路径同样只翻行）。模拟器实测：`bg_1` 标题栏文字恢复正常方向 |
| 16 | SD 小人一进查看器就是「躺在地上的一团」/ 缩成右下角一小块 | ① 待机动画按覆盖率排序选中了 `dead`；② 取景边界用了所有 idle 动画的并集 | ① 待机四级排序（已知名 → 排除 dead/hurt → 覆盖率 → 时长），日志 `Started idle animation: stand`；② 用真正播放的那条动画重采样边界，日志 `取景边界改用待机动画 stand` |
| 18 | **「今日秘书舰」的 SD 资源库里看不到刚从游戏导入的小人** | `SDResourceManager.buildIndex()` 在 `blhx_sd/` 不存在时直接返回空表 —— 新用户从来没有手工放过 SD 资源，游戏导入的 `game_assets/char/*` 根本没被扫描 | 见 §5.6.1 断点①：本地目录缺失不再早退，继续扫游戏导入资源；日志区分「本地/游戏导入」计数 |
| 19 | 清掉 SD 选择（或从没设置过）后秘书舰小人整块不显示，皮肤选择器还提示「未找到 SD 资源」 | 显示门槛与皮肤列表只看 `figureUrl / webChibiUrl / sdResourceId`，绕过了「按舰名回退到游戏导入资源」；删除资源后 pin 还会悬空 | 见 §5.6.1 断点③：新增 `sdAvailable` 门槛 + 皮肤列表走统一 `resolve` + 监听资源修订号；并补悬空 pin 自愈 |
| 17 | 贝奇默认立绘「少了上半身」 | 该客户端的 `painting/beiqi_tex` 图集本身只有下半身（1024×418），`beiqi-mesh` 只覆盖声明的 606×979 画布中的 754 高（77%） | 见 §5.5.4：新增覆盖率自检，写入 `painting.json.warning` 并在查看器副标题展示；对照组 `22_tex` / `beiqi_2_tex` 不误报 |
| 20 | 库内 6000+ 资源时列表滑动发涩、批量导入进度刷新期间整页反复重组 | `GameImportViewModel.State` 的派生量（`filteredEntries` / `filteredAssets` / `importedCount` / `totalAssets` / `countOf(kind)` …）全是每次访问即全量重算的 getter：一次重组里被读十几次，等于对几千条 `entries` 扫十几遍；更关键的是 `filteredAssets` **每次访问都新建 List**，让 `LibraryTab` 的 `LaunchedEffect(assets)` 每帧重启（对 8k 条做 map+set） | 派生量改 `by lazy`（每次 `copy` 只算一遍、同一实例复用）；新增 `entriesRevision` / `libraryRevision`（Int，比较 O(1)）作为 `remember` 键，替代对几千条 List 做结构比较；`BundlesTab` 的 `pendingInScope`/`updatableInScope`、`tabLabels`、`displayNames`、`totalBytes` 全部 `remember` 化 |
| 21 | 每张卡片每次重组都重新解析舰名，`requestSkinNames()` 在主线程对 8000+ id 逐个查表 | `Live2dNameResolver.baseShipName()` 一次调用最多遍历 700+ 条表三遍并分配若干临时 List；它被 `displayNameFor()`（每卡片每重组）与皮肤名预热（全部 id）反复调用，且预热跑在 `viewModelScope`（Main） | ① `baseShipName` 加 4096 条 LRU 记忆化（`LinkedHashMap(accessOrder=true)`），`pinyinMap` 更新时整体失效；② 皮肤名预热挪到 `Dispatchers.Default`，用 `warmedSkinNames` 去重 + `skinNameWarmupPending` 合并请求（不递归）；③ 卡片标题改由 `remember(entries, pinyinMap, skinNameSequences)` 一次算好的 `Map<path, String>` / `Map<kind/id, String>` 查表 |
| 22 | 每次导入/删除/重命名都整库重扫，卡顿明显 | `refreshLibrary()` 走 `GameAssetLibrary.scanAll()`：四类目录**串行**扫描；每个资产目录一次 `meta.json` 读 + JSON 反序列化（6000+ 立绘），再加一次 `walkTopDown()` 全树 stat 算占用 | ① `scanAll()` / `scanAllIds()` 改 `coroutineScope { async { … } }` 并发；② `AssetMetaStore` 加 8192 条 LRU（按 `lastModified + length` 命中，写入时按路径失效）；③ `measure(dir)` 同样加 8192 条 LRU，`delete`/`rename` 主动失效对应目录 |
| 23 | 资源包搜索框在几千条数据下每敲一个字符都全量过滤 | `filteredEntries` 的 `remember` 键包含 `searchQuery`，且过滤里对每项调 `displayNameOfEntry` | 搜索输入防抖 120ms（≥500 条时生效，输入框回显仍是本地 state 零延迟）；过滤键改用 `entriesRevision` |


已验证可用（模拟器实测）：

- 扫描：8109 个资源包全部分类正确（含 6218 个立绘）
- 导入：`live2d`（abeikelongbi_3，1.9s，14 组动作）、`spinepainting`（aerbien_4，2.1s，8 个旋转区域归一化 + 4096→2048 缩放）
- 渲染：动态皮肤完整显示（含背景层，贴图方向/UV 正确，动作可切换）；静态立绘 2048×1206 正常显示与缩放
- 入库：索引记录、已导入计数、卡片状态（待导入/已导入/失败原因）均正确

`char` SD 小人的最终渲染：该模拟器没有 ASTC 6x6，现在走 CPU 软件解码路径出图
（`CompressedTextureDecoder.decode` → `decodeAstcSoftware`），与真机（Adreno/Mali 全块尺寸 ASTC）
共用同一套后续流程，差别只在「谁来解这个压缩块」。

release 包验证方式（无需真机）：

```bash
./gradlew :app:assembleRelease
grep -n "BlyyShellService" app/build/outputs/mapping/release/mapping.txt   # 类名与 <init> 必须保持原名
unzip -p app/build/outputs/apk/release/*.apk classes.dex | strings | grep -E "listFilesPage|copyTo"
```

---

## 11. Shizuku 通道：状态机、release 裁剪与失败可见性

扫描链路只有一条：`ShizukuBridge`（绑定 UserService）→ `BlyyShellService`（shell 身份列目录 / 拷文件）。
这条链路有三处容易「静默失败」，现在都被显式处理：

### 11.1 状态机（UI 与扫描共用）

```kotlin
enum class ShellState { UNKNOWN, NOT_RUNNING, NO_PERMISSION, SERVICE_UNREACHABLE, READY }
```

| 状态 | 判据 | 界面 |
|------|------|------|
| `NOT_RUNNING` | `Shizuku.pingBinder()` 失败 | 卡片：未检测到 Shizuku 服务 |
| `NO_PERMISSION` | `checkSelfPermission() != GRANTED` | 卡片 + 「授权」按钮 |
| `SERVICE_UNREACHABLE` | 权限有、但 `requireService().ping()` 失败/超时 | 卡片 + 失败原因 + 「重试」按钮 |
| `READY` | `ping()` 真的回了一个字符串 | **不渲染任何 Shizuku 提示**（连接成功后提示即噪音） |

`probeState()` 是唯一判据来源：只判断「有权限」是不够的——`bindUserService` 是异步的，
绑定失败只会让等待超时，UI 却会一直显示「已连接」。

### 11.2 release 包为什么必须 keep UserService

服务实现类跑在 Shizuku 拉起的**独立进程**里，由框架反射实例化：

```java
Class.forName(className).getConstructor(Context.class).newInstance(context);
```

`ShizukuBridge` 里写的是 `BlyyShellService::class.java.name`。R8 会把这种「类字面量取名字」
折叠成字符串常量，于是该类的可达性只剩一个字符串 → **类被保留、成员全删**：

```
# app/build/outputs/mapping/release/usage.txt（修复前）
com.azurlane.blyy.util.shizuku.BlyyShellService:
    public void <init>(android.content.Context)     ← 构造器被删
    public java.lang.String listFilesPage(...)      ← AIDL 方法被删
    public long copyTo(...)
```

现象：`pingBinder()` 正常、权限也给了，`bindUserService()` 不报错，但回调永远不来 →
`requireService()` 超时 → `discoverRoots()` 返回空 → 「已连接却扫不到资源」。

修法是 `proguard-rules.pro` 里显式 keep（类 + `<init>(Context)` + AIDL 包 + `rikka.shizuku` 入口）。
验证不看真机，看产物：`mapping.txt` 里服务类名与 `<init>` 必须保持**原名**，且
`classes.dex` 里能搜到 `listFilesPage` / `copyTo`。

### 11.3 失败必须可见

- `discoverRoots()` 不再 `runCatching{}.getOrNull()`：绑定失败与「游戏没下载资源」是两件事，
  吞掉之后用户只看到「未找到资源目录」；
- `requireService()` 带一次重绑重试（远端进程被系统回收后，第二次基本都能成），
  并把底层异常翻译成人话（`NoSuchMethodError` → 「安装包被裁剪，请安装完整版」）；
- 权限回调、进入页面、点刷新、点重试都走同一个 `probeState()`，不存在「三个入口三套判断」。

## 12. 扫描加速：落盘快照 + 后台校验（`GameScanCache`）

进页面要等多久，取决于「能不能不重新列举那 1 万多个文件」。

### 12.1 慢在哪

`AssetBundles/painting` 有 10881 个文件，服务端 `buildListing()` 要逐个 `isDirectory/length/lastModified`，
`adb shell ls -l` 在这个目录上就是 0.8s（不管谁写的代码），客户端再叠加分页传输与解析：

```
扫描阶段[列举 painting] 10881 行 1293ms
扫描阶段[并发列举] 完成 1295ms
扫描阶段[附属包索引] 10881 项 323ms
扫描完成：6448 条，耗时 2013ms
```

而 ViewModel 是随页面创建的，`init` 里必扫一次 → **每次点进来都要等这 2 秒**；进程被回收过还要再叠
Shizuku 用户服务的冷绑定（实测 3.9s 才开始列举）。

### 12.2 做法

1. 扫描完成后把「远端物理事实」（路径 / 大小 / mtime / assetId / 附属包）落盘（`GameScanCache`）；
2. 进页面先读快照**立刻铺出完整列表**，这一步完全不碰 Shizuku（只读本地文件），
   所以列表不再被通道冷绑定挡住；
3. 后台照旧重新扫描，结果与快照一致就什么都不动（`entries == entries` 时保持 `entriesRevision`，
   避免 6448 条列表整体重建导致滚动位置跳动），有变化才替换 → 「有更新」标记自己就出现了。

快照里**不存导入状态**（NEW/IMPORTED/CHANGED/FAILED）：状态取决于索引与本地资源库，刚导入完、
刚删库都会变，存下来只会在「刚导入完却显示没导入」处骗人。读快照时用 `resolveState()` 现算。

### 12.3 为什么是二进制而不是 JSON / 文本

第一版写的是「UTF-8 文本 + 制表符分隔」，实测两个问题：

- 体积：6448 条里有 15700 个附属包路径，文本文件 **2.1MB**（其中附属包占 61%）；
- 解析：设备上「读 2MB + 逐行 `split('\t')`」要 **460~470ms**（debug 构建实测，release 会快，但仍是白等）。

改成 `DataOutputStream` + `readUTF` 的紧凑格式后，两处一起解决：

- **字符串表去重**：`commonui_atlas.ys` 在 4486 条里各出现一次，去重后整份快照 **0.59MB**；
- **相对路径**：所有扫描根的共同父目录（`…/files/AssetBundles`）只记一次，其余记相对形式；
  相对路径不以 `/` 开头、绝对路径一定以 `/` 开头，读的时候据此还原；
- 解析退化成一堆 `readInt` + 16700 次 `readUTF`：**81ms**（同机同构建实测）。

| 版本 | 文件 | 体积 | 解析耗时 |
|---|---|---|---|
| 文本快照 | `files/game_scan_cache.txt` | 2.1MB | 460~470ms |
| 二进制快照 | `files/game_scan_cache.bin`（v2） | 589,145B | 81ms |

改动后用 Python 独立解了一遍设备上的 `.bin`，与文本快照逐字段比对（kind/路径/大小/mtime/assetId/附属包）：
**6448 条零差异**，且恰好读完 589,145 字节无剩余。

### 12.4 边界

- 快照损坏、版本不符、体积异常（>32MB、条目/字符串数越界）一律当作「没有缓存」，直接退回全量扫描；
- `save()` 先写 `.tmp` 再 rename，写一半被杀不会留半个快照；
- `discoverRoots()` 有快路径：索引里记过的根逐个 `exists()` 验证，全部存活就不再跑
  `KNOWN_PACKAGES × STORAGE_PREFIXES` 的 10 次跨进程探测；
- `roots` 为空（游戏卸载/资源删了）时清空快照，不让一堆点不动的过期条目挂在列表上；
- 升级到二进制格式后顺手删掉旧的 `game_scan_cache.txt`。

## 13. 纹理接缝黑边与「非预乘 alpha」（2026-12-13 批次）

### 13.1 现象与实测根因

**现象**：导入的游戏资源在查看器里，部件轮廓 / 碎片交界处有一圈黑边或 1px 缝隙，
放大后更明显。

**实测**（`banerwei_4` 4096² 图集页，抽样 512×512）：

```
半透明像素 4493，其中满足 RGB<=A 的 3989（88.8% → 直通 alpha，不是预乘）
全透明像素 42148，RGB 全是 0（gutter 纯黑）
```

两条结论：

1. 游戏贴图是**直通（非预乘）alpha**，因此混合必须是 `(SRC_ALPHA, ONE_MINUS_SRC_ALPHA)`；
2. 直通 alpha 的 gutter 存的是 `0,0,0`，一旦被双线性过滤（GL `GL_LINEAR`、
   `Canvas.drawBitmap` 缩放、`Bitmap.createScaledBitmap`），RGB 与 A **分别插值**，
   黑色就被平均进半透明描边 —— 这就是「接缝黑边」的物理来源。

> 不能靠「改成预乘混合」来躲：那会让所有半透明部件（纱/翅膀/发梢）整体变暗。

### 13.2 修复

| 位置 | 改动 |
| --- | --- |
| `util/unity/AlphaBleed.kt` | **边缘颜色扩散**：把不透明邻居的颜色渗进全透明像素，alpha 保持 0。滚动三行快照实现，额外内存只有 `3 × width` 个 int（4K 图集整图 copy 要 64MB，弱机必炸） |
| `util/unity/ArgbPngWriter.kt` | 直通 alpha PNG 落盘：`setPremultiplied(false)` + `setPixels`，否则 `Bitmap.compress` 会把补好的透明像素 RGB 乘成 0，扩散白做；超过 8M 像素时跳过扩散以免临时数组顶爆内存 |
| `util/unity/UnityTextureExtractor.kt` | 贴图 PNG 改用上面的写法（图集页、Live2D 贴图、过场图共用） |
| `util/unity/MeshRasterizer.kt` | ① 三角形覆盖判定从固定重心阈值改为**像素空间外扩半像素**（碎片越小阈值越大，旧实现下小碎片几乎不外扩，交界处会漏像素）；② 输出后做 2 轮边缘颜色扩散 |
| `util/gameimport/PaintingComposer.kt` | 合成立绘写盘同样走直通 alpha + 扩散 |
| `ui/components/SpineSdView.kt` | 混合约定显式化为**非预乘**，并把「图集页是否已扩散」打进日志（`已扩散 gutter=…` / 未扩散则提示重新导入） |
| `GamePipelineVersions` | SPINE 4→5、PAINTING 4→5：旧产物的 gutter 是纯黑，必须重解包才会重新做扩散 |

### 13.3 验证

JVM 单测（`app/src/test/java/com/azurlane/blyy/util/unity/`）：

- `AlphaBleedTest`：只染透明像素、不改 alpha、多轮扩散、单轮不拖尾；
- `MeshRasterizerSeamTest`：两片碎片**不共边**（差 0.7px）时，输出里不存在任何
  半透明列 —— 旧实现会留下一条 1px 的透明缝；
- `PaintingMeshAlphaRealDataTest`（真实资源包 + ASTC 软件解码 + 真实 Mesh）：
  关闭扩散时「紧贴轮廓的透明像素」RGB 全为 0（对照组），开启后有上万级像素
  带上邻居颜色；两份真实立绘（`dashan_3_rw_tex` 2047×1931、`changshehao_n_tex` 2016×1504）
  整图无可见接缝。

## 14. 动态皮肤 / SD 小人「导入失败」的真相：Spine 4.3.23（2026-12-13）

### 14.1 现象

导入页对 `buleisite_T` / `kuangsan_2` / `zhaohe_4` 等资源报：

```
失败  骨骼 zhaohe_4 头部解析失败（文本资源字节可能已损坏）
```

资源本身完全没有损坏 —— 这条文案是**错的**，而且把用户引向「重新下载」这条
永远走不通的路（下载回来还是同一个格式）。

### 14.2 实测根因

从设备 `/sdcard/Android/data/com.bilibili.azurlane/files/AssetBundles/` 抽出真机
资源包，直接看 `.skel` 头部：

```
spinepainting/zhaohe_4_res  zhaohe_4.skel  3441146B
    e0 51 3c fc b5 1f 4e d6 | 07 | "4.3.23" | …
char/22                     22.skel         132765B
    73 9f 7c 20 c8 9f 88 ab | 07 | "4.3.23" | …

（对照）resource/test 里的旧包         07 | "3.8.99"
    1c | "GD4r7G7aImBhy+wmxgw5MKb3s/w" | 07 | "3.8.99" | …
```

两条结论：

1. 游戏 2026-12 客户端把**新下载/更新**的 SD 小人与动态皮肤换成了 **Spine 4.3.23**；
   没更新的旧包仍是 3.8.99（所以只有部分资源失败）。
2. Spine 4.x 把头部 hash 从「长度前缀 + base64 文本」改成了 **8 字节原始值**。
   旧解析器按长度前缀去读，读到的长度是 224 / 10463 这种荒谬值 → 返回 null →
   报「头部解析失败」。

Spine 运行时**不跨大版本兼容**，这一点做了对照实验（JVM + 官方 jar）：

| 运行时 | 读 4.3.23 数据 | 读 3.8.99 数据 |
| --- | --- | --- |
| spine-libgdx 3.8.99.1（当前内置） | 头部就崩（旧实现直接返回 null） | ✅ |
| spine-libgdx 4.3.5 | ✅（结构解析到动画段；需 libgdx ≥ 带 `LongSet` 的版本） | ❌ 动画段崩 |

也就是说：**不能简单升级运行时**（会把现有 3.8 资源全废掉），也不能靠重新下载解决。

### 14.3 本轮改动

| 位置 | 改动 |
| --- | --- |
| `SpineBinaryHeader`（`AssetMeta.kt`） | 支持三种头部布局：3.8 字符串 hash、4.x 8 字节原始 hash、JSON（`"spine":"4.3.23"`）；另加「前 40 字节内找版本号」兜底，避免后续版本再加字段时又误报损坏 |
| `BundleProbe` | 探测阶段就判定版本；全部骨骼都不受支持时 `importable=false` + 可读原因，用户不必等一次注定失败的解包 |
| `SpineBundleExtractor` | 逐骨骼判版本：**多骨骼包只跳过不支持的那套**，剩下的照常导入；全部不可用才失败，且文案改成「版本超出支持范围」+「资源完好，无需重新下载」 |
| `SpineImportMessages` | 文案抽成纯函数（按 UI `maxLines=2` 排序：结论在前、明细在后），有单测锁住「不许再出现『损坏』字样」 |

失败不再有副作用：提取仍在暂存目录进行，失败即丢弃，不会动到已导入的旧版本。

### 14.4 双运行时落地（已实现）

两个版本互相读不了对方的数据，因此**两套运行时并存**：

| 资源版本 | 运行时 | 说明 |
| --- | --- | --- |
| 3.7 / 3.8 | `spine-libgdx 3.8.99.1` | 原有实现，零改动 |
| 4.0 ~ 4.3 | `spine4-libgdx-4.3.5.jar`（包名重定位到 `spine4.*`） | 新增渲染路径 |

落地细节：

1. **重定位**（`tools/spine4/Relocate.java` + README）：把 4.3.5 的
   `com.esotericsoftware.spine.*` 整体改成 `spine4.*`，产物入库 `app/libs/`（342KB），
   构建期不需要联网，也不需要 shadow 插件。踩过的坑（`SimpleRemapper` 只做整名匹配、
   META-INF 签名要剔除、4.x 附件构造要 `Sequence`）都写进 README 了。
2. **libgdx 1.13.5 → 1.14.2**：4.3.5 的 `Animation.setTimelines` 依赖
   `com.badlogic.gdx.utils.LongSet`。升版后 Live2D / 3.8 Spine 两条 GL 链路编译与
   运行均正常（natives 仍是 `gdx-platform:natives-*`，构建脚本无需改）。
3. **版本分派**：`SpineSdView` 进页面时读一次骨骼头 128 字节，`major >= 4` 走
   `Spine4SdView`（新文件），否则走原来的 3.8 实现 —— 老资源路径完全没动。
4. **4.x 渲染器**（`ui/components/Spine4SdView.kt`）保留查看器所需能力：
   加载 `.skel` + `.atlas` + 页、循环待机动画、点击播一个动作、拖动平移 / 双指缩放 /
   双击复位、`contentAlpha` 淡出、帧率节流与 `renderingEnabled` 停帧。
   取景用 `Skeleton.getBounds()` 的世界包围盒（逐部件内容度量是 3.8 专属实现，不搬）。
5. **导入侧**：`SpineBinaryHeader.runtimeOf()` 决定资源归哪套运行时（3.7/3.8 → V38，
   4.0~4.3 → V43，其它/JSON → 不支持），4.x 不再被拦，也不再报「资源损坏」。

验证：

- `Spine4RuntimeTest`（JVM，真机 4.3 骨骼）：重定位后的 4.3 运行时能完整解析
  SD 小人（`char/22`）与动态皮肤（`zhaohe_4_res`，3.4MB，含皮肤/插槽/动画）；
  对照组 3.8 运行时读同一份数据必须失败；
- `SpineBinaryHeaderTest` 覆盖 3.8 / 4.3 / JSON 三种头部与支持区间边界（4.4+ 不支持）；
- 全量单测与 `assembleDebug` 通过。

真机（MuMu / Android 15）实拍：

| 资源 | 结果 | 截图 |
| --- | --- | --- |
| 肇和·碧波耀阳（Spine 4.3.23，2 页） | 导入 2.99s，查看器实时动画 | [Spine4-3-动态皮肤-肇和.png](screenshots/gameimport/Spine4-3-动态皮肤-肇和.png) |
| 布雷斯特（Spine 4.3.23，3 页） | 实时动画，部件齐全 | [Spine4-3-动态皮肤-布雷斯特.png](screenshots/gameimport/Spine4-3-动态皮肤-布雷斯特.png) |
| 伴尔维（Spine 3.8.99，3 页） | 回归对照：渲染/动画不变 | [Spine3-8-动态皮肤-无回归.png](screenshots/gameimport/Spine3-8-动态皮肤-无回归.png) |

### 14.5 4.x 渲染器的两个坑（实测）

1. **GL 上下文就绪前不能建 GL 资源**。`GLSurfaceView.queueEvent` 提交的 Runnable
   可能在第一次 `onSurfaceCreated` **之前**执行，此时线程上没有 current EGL context，
   `glCreateShader` 返回 0，gdx 抛 `IllegalArgumentException: Error compiling shader:`
   （info log 还是空的，极易误判成着色器写错）。现在 `TextureAtlas` / `PolygonSpriteBatch`
   一律在 `onSurfaceCreated` 里创建，并在上下文重建时（`loadedKey` 归零）强制重载。
2. **4.x 的 API 改名**：`setupPose()` 取代 `setToSetupPose()`；`updateWorldTransform()`
  必须传 `Physics.update`；`RegionAttachment`/`MeshAttachment` 的构造函数要 `Sequence`
   （写桩 `AttachmentLoader` 时传 `null` 会直接抛异常）。

## 15. 查看 SD 小人 / 动态皮肤时的异常闪烁（2026-12-13 第二批）

### 15.1 现象与量化方法

用户反馈「看小人/动态皮肤时一直闪」。肉眼描述很模糊，先把它变成可测量的东西：

```bash
adb shell screenrecord --bit-rate 12M --time-limit 6 /sdcard/v.mp4
adb pull /sdcard/v.mp4
ffmpeg -i v.mp4 -vf fps=60 frames/f%04d.png     # 逐帧
```

然后每帧算两件事：**内容区平均亮度**（抓黑/白闪）与**模型包围盒**（抓「忽大忽小、
位置跳」）。判据：某帧亮度比前后两帧低 40% 以上 = 闪；包围盒宽度极差 > 50px = 画面在跳。

### 15.2 四个真实成因（都不是「掉帧」）

| # | 成因 | 表现 | 实测证据 |
| --- | --- | --- | --- |
| 1 | 4.x 待机动画选错 | 循环播放 `move`/`motou`/`walk`，角色走出画面再瞬移回来 | `char/2B` 的动画里 `motou` 7.4s、`move` 6.0s 都比 `normal` 4.67s 长，旧规则「取最长」必中位移动画 |
| 2 | 4.x 取景框只取首帧 | 动画中段模型跑出取景框，且**尺寸逐帧变化** | `char/2B` 的 `stand`：包围盒 431×375 → 602×580（走位两大步），画布只有 190×301 |
| 3 | 4.x 出帧循环「跳帧+清屏」 | 稳定的隔帧黑闪 | 旧实现在 `RENDERMODE_CONTINUOUSLY` 里先 `glClear` 再按时间戳 `return`，跳过的帧留下空缓冲 |
| 4 | 3.8/4.x 加载期先释放旧资源 | 切换资源时闪白/闪黑 | `loadAsset()` 开头就 `atlas.dispose()` + `skeleton = null`，而重建要几十~上百 ms，这期间只清屏 |

### 15.3 修复

| 位置 | 改动 |
| --- | --- |
| `SpineAnimationPolicy`（新） | 动画分类抽成共享规则：已知待机名（`stand → stand2 → normal → sit …`）按优先级命中；**位移类（`move`/`walk`/`run`）与死亡类（`dead`/`hurt`/`fall`）进排除名单**，既不当待机也不当点击互动；拖拽只认 `tuozhuai`/`drag`，不再把 `move` 算进去 |
| `Spine4FramingSampler`（新） | 取景改为**沿待机动画采样 12 帧 + 面积中位数 + 6% 余量**（与 3.8 的 `representativeBox` 同思路）；作者画布只作上限约束。逐帧稳定的取景框 = 模型不再忽大忽小 |
| `Spine4SdView` | 出帧改 vsync 驱动的 `RENDERMODE_WHEN_DIRTY`（每次 `requestRender` 必画一帧，不再有「清了不画」）；`preserveEGLContextOnPause`；接上宿主生命周期停/启循环；加载改**原子替换 + 失败回滚** |
| `SpineSdView`（3.8） | 同样改为原子替换：新 atlas/skeleton/renderer/batch 全部就绪后才 `dispose` 旧的；失败则回滚到上一个资源（不再出现「切坏了变一片空白」）；`preserveEGLContextOnPause` |

### 15.4 验证（设备录制，60fps 抽帧）

| 场景 | 修复前 | 修复后 |
| --- | --- | --- |
| `char/feiteliedadi`（4.3 SD） | 模型包围盒宽 **587~1027px**（极差 440，stdev 106） | **527~540px**（极差 13，stdev 2.9） |
| `spinepainting/zhaohe_4`（4.3 动态皮肤） | 取景被首帧特效拉到 6887×2114，画面推到角落 | 宽度波动 **0px**，`flicker/blank/jump` 全 0 |
| 亮度判据（361~484 帧连续录制） | — | `blank_frames=0  jumps=0  flicker=0` |

回归：3.8 资源（`banerwei_4`）同样 `CLEAN`；全量单测 **502 个用例 / 65 套件，0 失败**。

新增测试（都带真机数据）：`Spine4AnimationPolicyTest`（2B/22/zhaohe_4 的真实动画名与时长）、
`Spine4FramingSamplerTest`（`stand` 的 10 帧真实包围盒，验证走位帧不会主导取景）、
`Spine4FramingRuleTest`。

## 16. 动态皮肤「只显示背景、人物消失」+ 返回后搜索被清空（2026-12-14）

### 16.1 人物消失：动态皮肤其实是**多套骨骼叠加**

**现象**：`逸仙·膏发凝脂`（`spinepainting/yixian_2`）打开只有场景/屏风，没有人物。

**根因**：一个动态皮肤包里常有多套骨骼，它们是游戏里**同一场景的不同图层**，
各播各的动画、在同一条时间轴上叠加渲染。实测：

```
yixian_2      yixian_2B  canvas  716×587   slots   1   regions 1     ← 背景（整张远景）
              yixian_2M  canvas  819×707   slots  20   regions 20    ← 中景（屏风/桌案）
              yixian_2T  canvas  438×518   slots  75   regions 68    ← 人物（手臂/伞…）

buleisite     buleisite_B    canvas 2662×1539  slots 121  ← 背景
              buleisite_T    canvas 3066×1660  slots 187  ← 人物
              buleisite_T_hx canvas 3066×1660  slots 189  ← 人物换装变体
```

三层的世界坐标中心都落在 x≈0~27（同一坐标系），因此可以直接叠着画。
旧实现只渲染 `primary` 一套骨骼，而 `primary` 恰好被选成 `2M`（中景），
**人物层 `2T` 从未参与渲染** —— 这就是「只有背景、人物消失」。

**修复**（`ui/components/SpineLayerPolicy.kt` + `Spine4SdView`）：

1. **层级识别**：层标是紧贴结尾的单个字母 `B`(背景) / `M`(中景) / `T`(人物)，
   前面可能是数字（`yixian_2B`）也可能是下划线（`buleisite_B`）。
   必须排除 `2B`、`2B_2`（舰名）、`lafeiII_4`、`zhaohe_4`（数字结尾）——
   判定条件是「去掉层标后的 base 至少含一个字母」。
2. **绘制顺序**：`B → M → T`。
3. **换装去重**：同一图层的变体（`T` 与 `T_hx`）只保留一套（优先 `primary`），
   否则两个人物会重叠。
4. **单骨骼资源零改动**：只有识别出 ≥2 个不同图层才叠放；`feiteliedadi`、
   `zhaohe_4`、`2B_2` 仍是单层（日志 `layers=[zhaohe_4]`）。
5. **取景合并**：取景框从「面积中位数那一帧」改为「包住**所有图层**的并集」，
   否则背景层会被按中景/人物的框裁掉一块（实测逸仙左侧出现弧形缺口）。
6. **交互只作用于有该动画的层**：点击随机动作时逐层检查动画名，
   避免拿人物层的动画去驱动背景层。

真机验证（`spinepainting/yixian_2`）：

```
取景采样：normal 12 帧 …画布=716x587 / 819x707 / 438x518
Spine 4.x 加载成功：yixian_2M layers=[yixian_2B, yixian_2M, yixian_2T]
```

`buleisite` → `layers=[buleisite_B, buleisite_T]`；`zhaohe_4` → `layers=[zhaohe_4]`（无回归）。

| 修复前（只有场景，人物消失） | 修复后（背景+中景+人物） |
| --- | --- |
| — | [多图层-逸仙-人物完整.png](screenshots/gameimport/多图层-逸仙-人物完整.png) |

| 另一例（背景 121 slots + 人物 187 slots 叠加） |
| --- |
| [多图层-布雷斯特-背景加人物.png](screenshots/gameimport/多图层-布雷斯特-背景加人物.png) |

### 16.2 返回后搜索被清空

**现象**：在游戏资源导入页搜索资源 → 点「查看」进查看器 → 返回，搜索栏空了、
列表回到全量。

**根因**：`GameImportScreen` 里 `var searchQuery by remember { mutableStateOf("") }`。
NavHost 从查看器 pop 回来会**重建**本页组合，`remember` 的状态随组合销毁；
只有 `rememberSaveable` 才会经由 `SavedStateHandle` 恢复。

**修复**：`searchQuery` / `debouncedQuery` 改用 `rememberSaveable`。
后者也要一起恢复，否则返回瞬间列表会先闪一次全量再收敛。
（对话框状态仍用 `remember`：返回时不该自动弹出。）

真机验证：搜 `zhaohe` → 点「查看」→ 返回，搜索框仍是 `zhaohe`、结果列表仍是筛后的一条。

[搜索保留-返回后仍筛选.png](screenshots/gameimport/搜索保留-返回后仍筛选.png)

## 17. 「透明接缝」根因与运行时 RGBA 外扩（2026-12-18）

### 17.1 为什么仅做 RGB 扩散仍会看到透明接缝

第 13 节的 `AlphaBleed` 只补透明 gutter 的 **RGB**、刻意保持 `A=0`：
这能消除线性过滤把黑色平均进轮廓的「黑边」，但消除不了 **透明接缝**。

旧版（管线 v4 及更早）的 Spine 图集页在分区矩形外是 `A=0` 的透明 gutter。
动态皮肤的网格片在部件交界处，UV 正好落在分区边缘；`GL_LINEAR` 在边界外侧
取到 alpha=0 的 gutter，与边缘像素做插值时 alpha 被拉低成一条半透明/全透明细线。
`SpineSdView` 原来还会用「半透明像素里 RGB<=A 的占比 ≥98%」猜测预乘——
亮色旧皮肤（实测 `aerbien_4` 第二页 99.2%）会被误判成 pma，混合公式也跟着错。

### 17.2 修复：分区 RGBA 整体外扩（无须重新导入）

新增 `ui/components/SpineAtlasRepair.kt`：

- `AtlasGutterRepair.extrude()`：按图集每个分区的 packed 包围盒（`rotate=true` 时宽高互换），
  把分区四条边与四角的 **RGBA 整体（含 alpha）** 向外复制 2 个纹素到分区外的 gutter；
  分区内部永不改写、相邻分区不会互相覆盖，重叠 gutter 只由先处理的分区占用。
  这正是 Spine 编辑器「Bleed」的运行时等价实现。
- `SpineAtlasLoader`：3.8 与 4.x 共用的唯一图集加载入口。每页 PNG 只解码一次 → RGBA 外扩 →
  上传 GPU；混合模式只信图集 `pma:true` 声明（碧蓝资源全部直通 alpha），删除容易误判的像素抽样。
- 旧产物**不重解包、不改磁盘 PNG**，首次查看时在内存中修复后上传，旧资源立即无透明缝。
- `SpineAtlasAlpha.read` 接收「纹理 → 原页 PNG」映射：纹理由修复后的 Pixmap 上传，不再持有
  `FileTextureData`，SD 小人的可见内容度量与逐部件命中继续有效。

### 17.3 查看动态资源 / SD 小人的同步优化

- 查看器多骨骼切换条：旧版动态皮肤的 `_hx` 换装、4.x 多骨骼包（B/M/T + 人物变体）可在顶部切换；
  4.x 选 `T_hx` 时由 `SpineLayerPolicy` 优先用变体替换同一人物层。
- 4.x 绘制顺序修正：`setScale/setPosition/color.a` 必须在 `updateWorldTransform(Physics.update)`
  之前设置，否则拖动/缩放慢一帧、首帧停在原点。
- 4.x 手势：捏合以双指中心为锚点缩放、单指才平移、`GestureDetector.onDown=true` 修复双击复位；
  查看器单指单击可随机播放互动动作（3.8 与 4.x 一致）。
- 4.x SD 小人补齐逐部件可见内容度量与命中（`Spine4ContentProbe`）：仅对 `game_assets/char` /
  `blhx_sd` 资源加载 `regionAlpha`，取景用 80% 分位帧（`representativeForCharacter`），
  悬浮窗透明空隙/四角不再吞掉下层点击；动态皮肤继续用多图层并集取景。
- 3.8 热重载失败回滚补齐动画/取景/命中元数据与路径，释放未装上的新 atlas/batch，避免
  「旧资源还画着、元数据却属于半成品新资源」。

### 17.4 自动化验证

- `AtlasGutterRepairTest`：RGBA 四边/四角外扩、半透明 alpha 原样复制、相邻分区不覆盖、
  跨边界双线性采样 alpha 不再跌零、越界矩形安全跳过。
- `Spine4FramingSamplerTest`：SD 小人分位取景不被走位极值帧拉大；多图层并集取景不回归。
- `:app:testDebugUnitTest` 全量通过；`:app:assembleDebug` 通过。
- 真机（5f8f6eff）复测由用户手动执行。

## 18. 隐式预乘 alpha（PMA）与人物/背景分包合成（2026-12-18 第二批）

### 18.1 RGBA 外扩后仍出现「透明接缝」的真正原因

继续抽查旧版动态皮肤 PNG 像素发现：`aerbien_4`、`aerbien_42`、`adaerbote_4`、
`aersasi` 等页面的图集**没有** `pma: true` 声明，但半透明边缘的 RGB 已经被 alpha
乘过（实测有色半透明像素的 `max(RGB)/A` 中位数仅 0.2~0.57，`max(RGB) <= A+3`
命中率 99.1%~100%）。这是**隐式预乘 alpha**：

- 渲染侧按直通 alpha 的 `SRC_ALPHA, ONE_MINUS_SRC_ALPHA` 再乘一次 alpha，
  边缘变暗/半透明变透明，看起来就是轮廓和部件之间一圈「透明接缝」；
- 旧启发式「全部半透明像素满足 RGB<=A 的占比 ≥98%」把 `aerbien_4` 的 97.8%
  误判成直通，而单纯关闭启发式又让 `aerbien_42`（99.7%）等绝大多数预乘页
  走错误混合，因此两版都修不干净。

反例：直通 SD 小人 `2B` 的有色半透明边 `okFraction=0.33`、`median=1.54`；
黑色线稿边的 RGB≈0，不能参与「是否预乘」的比例统计。

### 18.2 修复：解包与运行期都统一成非预乘（直通）alpha

1. **检测器**（新 `util/unity/PremultipliedAlpha.kt`）：只统计
   `A∈[16,235] 且 max(RGB)≥24` 的有色半透明像素；满足
   `okFraction(RGB <= A+3) ≥ 0.98` 且 `median(maxRGB/A) ≤ 0.95` 判定为隐式 PMA。
   在真机抽出的旧动态皮肤 6 张页上全部命中，`2B` / `gaoxiong` / 绿光效页不误判。
2. **解包落盘**：
   - `CompressedTextureDecoder`（ASTC 软件/GL、RGBA32）与 `UnityTextureExtractor`
     的输出统一用 `ArgbPngWriter.toStraightBitmap()` 声明 `isPremultiplied=false`；
   - `ArgbPngWriter.write(..., straightenIfPma=true)` 在落盘前检测隐式 PMA 并执行
     `RGB' = clamp(RGB*255/A)`，alpha 不变；4K 页不再被旧的 8M 像素阈值跳过，
     `MAX_BLEED_PIXELS` 提到 17M，直通位图原地扩散回写；
   - `UnityTextureExtractor.extract` 默认启用 `straightenIfPma`，新导入的图集页
     直接是直通 alpha PNG；
   - 管线版本升级：`SPINE 6`、`PAINTING 6`、`LOADING_BG 2`、Live2D `EXTRACTOR_VERSION 4`，
     旧库在资源包列表显示「有更新」，重新导入即生成干净 PNG。
3. **旧资源的运行期兜底**：`SpineAtlasLoader` 在 RGBA 外扩之前先做同一检测；
   普通 normal 混合的骨骼命中隐式 PMA 就在内存中非预乘再上传，3.8/4.x 用直通混合
   （含 Screen/Additive 的骨骼见第 19 节，整本转 PMA）。旧资源不重新导入也能立即
   消除二次乘 alpha 的暗边/透明缝；重新导入可获得无量化损失的原始精度。
4. 显式 `pma:true` 图集仍按预乘渲染（渲染器按每层图集声明设置），不做双重翻转。

### 18.3 人物 / 背景分包没有合成

实测 `resource/test/spinepainting/zhibojianb_res` 内只有 `zhibojianB` 骨骼，
`zhibojiant_res` 内只有 `zhibojianT` 骨骼 —— 同一张动态皮肤的**背景与人物分在
两个资源包/两个目录**，旧查看器只加载当前一个目录，自然只显示一半。

修复分为三层：

1. **资源归组**（新 `util/gameimport/SpineSkinGrouping.kt`）：按目录 id 尾部单个
   `B/M/T`（兼容 `zhibojianb` 与 `buleisite_b`、`_t_hx`）提取同基名兄弟目录，
   按 B → M → T 排序；`2b`/`zhaohe_4`/`aersasi` 不会误配。`GameAssetViewerViewModel`
   打开动态皮肤时把同组目录通过 `layerDirs` 交给查看器。
2. **统一图层解析**（新 `ui/components/SpineLayerComposition.kt`）：3.8/4.x 共用；
   汇总主目录 + 兄弟目录全部可用骨骼，识别出 ≥2 种图层后按 B→M→T 各留一套，
   优先选中骨骼与无换装后缀默认形态；只有换装变体（`zhaohe_4`+`_hx`）仍只画一套，
   不会叠成重影。
3. **3.8 多图层渲染器**（`SpineSdView.kt`）：新增独立 `LayeredInstalled` 快照，
   每层各建 atlas/skeleton/AnimationState，共用 batch 按 B→M→T 叠画；人物层 idle
   驱动动作，背景层同时间轴播放；取景取多层 idle 包围盒并集；加载失败整套回滚。
   4.x 的 `Spine4SdView` 改用统一图层解析器，同样支持跨目录 + 同目录变体。

现在从 `zhibojiant`（人物）或 `zhibojianb`（背景）任意卡片进入，都会把另一层一起
加载并合成完整场景；日志 `Loaded layered Spine asset=... layers=[BACKGROUND:..., CHARACTER:...]`
或 `Spine 4.x 加载成功 ... layers=[..., ...]` 可确认。

### 18.4 自动化

- `PremultipliedAlphaTest`：预乘彩边识别与还原、直通亮边、黑色线稿不误判、ARGB/RGBA 两路径。
- `SpineSkinGroupingTest`：`zhibojianb/t` 归组、下划线/换装后缀、舰名数字不误判。
- `SpineLayerCompositionTest`：B/T 跨目录叠加、同目录 B/M/T 与 `T_hx` 变体、单骨骼回退。
- 全量单测与 debug APK 构建通过；真机复测按用户选择手动执行。

## 19. 部分动态皮肤出现亮粉/白色块：Screen 混合模式按直通 alpha 渲染（2026-12-18 第三批）

### 19.1 现象与定位

`xinaoerliang_3`（新奥尔良·深夜的亲密触诊，Spine 4.3.23，3 页图集）在查看器里
显示器/桌面附近出现一块亮粉/白色、带硬边的织物状色块。解析骨骼与图集：

| 项 | 值 |
|---|---|
| 槽位 | `slot[12] beijing_05`，RegionAttachment，四角包围盒约 `(-1911,-129) 1019×1746` |
| 混合模式 | `BlendMode.screen`（非 normal） |
| 槽位颜色 | `a=0.38`（`color=ffffff61`），其余 normal 槽多为 `a=1` |
| 贴图 | 页 2 `beijing_05` 区域 575×756；**RGB 是完整的亮粉心形**，**alpha 是柔和光斑蒙版** |

Spine 4.3.5 的 `BlendMode.screen` 使用 `ONE, ONE_MINUS_SRC_COLOR`，**完全忽略源 alpha**；
只有纹理本身是预乘 alpha 且 `SkeletonRenderer.pmaColors=true` 时，纹理 RGB 与顶点色
alpha（0.38）才会先乘进颜色。本工程对直通图集调用 `setPremultipliedAlpha(false)`，
于是蒙版下的完整亮粉 RGB 被直接 screen 到背景上，形成红圈中的硬边亮块。
同页 normal 槽若单独改 PMA 也会混合变暗，因此 PMA/直通必须**按骨骼整本统一**。

### 19.2 修复

1. 新增 `ui/components/SpineBlendModeProbe.kt`：
   - `Spine38BlendModeProbe` / `Spine4BlendModeProbe` 用桩 AttachmentLoader 只解析骨骼，
     检查 `data.slots.any { blendMode != normal }`（不建纹理、不碰 GL）；实测
     `xinaoerliang_3.skel` 返回 `requiresPMA=true`。
2. `SpineAtlasLoader.load(..., forcePremultipliedAlpha = forcePma)`：
   - 骨骼含 Screen/Additive/Multiply 槽或图集显式 `pma:true` → 整本按 PMA 上传：
     直通页用 `PremultipliedAlpha.premultiplyInPlace()` 原地 `RGB *= A`，隐式 PMA 页保留
     原始预乘字节，随后再做 RGBA 分区外扩；
   - 其余普通骨骼：隐式 PMA 旧页转直通，保持既有直通路径。
3. 3.8 单骨骼/多图层与 4.x 的 `loadLayer` 都在加载图集前调用对应 Probe，并把
   `forcePremultipliedAlpha` 传入共用 Loader；渲染器 `premultipliedAlpha` 与
   `Loaded.premultipliedAlpha` 一致，PMA 下 normal 槽（ONE/ONE_MINUS_SRC_ALPHA）与
   screen 槽（PMA 因子 + pmaColors 顶点 alpha）同时正确。

### 19.3 验证

- `PremultipliedAlphaTest` 新增直通缓冲原地预乘用例（半透明、零 alpha、全不透明）。
- `Spine4BlendModeProbe` 在 `xinaoerliang_3.skel` 上判定 `true`；`beijing_05` 槽的
  `texPage=1`、UV 与图集 `bounds` 对应，排除了跨页/错页绑定。
- 全量单测与 debug APK 构建通过；模拟器真机画面由用户手动复测。
