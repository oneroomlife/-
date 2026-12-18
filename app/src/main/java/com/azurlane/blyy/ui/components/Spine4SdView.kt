package com.azurlane.blyy.ui.components

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Choreographer
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.graphics.OrthographicCamera
import com.badlogic.gdx.graphics.g2d.PolygonSpriteBatch
import com.badlogic.gdx.graphics.g2d.TextureAtlas
import com.badlogic.gdx.math.Vector2
import com.badlogic.gdx.utils.FloatArray
import spine4.com.esotericsoftware.spine.Animation
import spine4.com.esotericsoftware.spine.AnimationState
import spine4.com.esotericsoftware.spine.AnimationStateData
import spine4.com.esotericsoftware.spine.Physics
import spine4.com.esotericsoftware.spine.Skeleton
import spine4.com.esotericsoftware.spine.SkeletonBinary
import spine4.com.esotericsoftware.spine.SkeletonData
import spine4.com.esotericsoftware.spine.SkeletonRenderer
import java.io.File
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min

private const val TAG4 = "Spine4SdView"

/** 缩放上下限（与 3.8 查看器同量级） */
private const val MIN_ZOOM4 = 0.4f
private const val MAX_ZOOM4 = 4f

/** 内容在视口里的留白系数：留 8% 边距，避免贴边 */
private const val FIT_MARGIN4 = 0.92f

/**
 * 一个参与渲染的图层（一套骨骼 + 它自己的图集与动画状态）。
 *
 * 为什么每层要有独立的 `TextureAtlas` 与 `AnimationState`：
 * 多骨骼包里的每套骨骼都引用**自己的**页图（`yixian_2B.png` / `yixian_2M.png` /
 * `yixian_2T.png`），图集不通用；动画时间轴也各自独立（虽然时长常相同）。
 */
private class LayerRuntime(
    val name: String,
    val atlas: TextureAtlas,
    val premultipliedAlpha: Boolean,
    val data: SkeletonData,
    val skeleton: Skeleton,
    val state: AnimationState,
    /** 该层的待机动画名（可能与其他层不同） */
    val idle: String?,
    /** SD 小人专用：图集 region 不透明范围（动态皮肤多图层不加载，节省一次整页 PNG 扫描） */
    val regionAlpha: Map<String, RegionAlpha> = emptyMap()
) {
    fun dispose() {
        runCatching { atlas.dispose() }
    }
}

/**
 * **Spine 4.x 骨骼渲染**（游戏 2026-12 客户端开始下发 4.3.23 的 SD 小人 / 动态皮肤）。
 *
 * 为什么单独一条实现：Spine 运行时不跨大版本兼容 —— 内置的 spine-libgdx 3.8.99 读不了
 * 4.x 数据，4.3.5 读 3.8 数据也会在动画段崩掉（实测）。两套运行时的包名都是
 * `com.esotericsoftware.spine`，无法共存，因此 4.x 那份在打包前被重定位成 `spine4.*`
 * （见 `tools/spine4/`），由 [SpineSdView] 按骨骼版本分派到本组件。
 *
 * 与 3.8 实现（[SpineSdView]）对齐的部分：
 * - 加载、循环待机动画、点击播动作、拖动平移 / 双指缩放 / 双击复位；
 * - SD 小人按「可见内容」取景（[Spine4ContentProbe] + [FrameBoxSelector]），悬浮窗逐部件命中；
 * - 与 3.8 共用 [SpineAtlasLoader]（RGBA 分区外扩消除透明接缝 + pma 声明）；
 * - vsync 按需出帧、生命周期停启、原子替换资源。
 */
@Composable
fun Spine4SdView(
    dirPath: String,
    assetName: String,
    /** 同皮肤的其它分包目录（如 zhibojianb 背景 + zhibojiant 人物），按资源归组传入 */
    extraLayerDirs: List<String> = emptyList(),
    modifier: Modifier = Modifier,
    scaleMultiplier: Float = 1f,
    touchEnabled: Boolean = true,
    onTap: (() -> Unit)? = null,
    onDragStart: (() -> Unit)? = null,
    onDrag: ((dx: Float, dy: Float) -> Unit)? = null,
    onDragEnd: (() -> Unit)? = null,
    panZoomEnabled: Boolean = false,
    resetSignal: Int = 0,
    contentAlpha: () -> Float = { 1f },
    targetFrameRate: Int = 60,
    renderingEnabled: Boolean = true,
    onContentAspect: ((Float) -> Unit)? = null,
    onError: ((String) -> Unit)? = null
) {
    val viewRef = remember { mutableStateOf<Spine4GlView?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            Spine4GlView(ctx).also { view ->
                view.onTap = onTap
                view.onDragStart = onDragStart
                view.onDrag = onDrag
                view.onDragEnd = onDragEnd
                view.panZoomEnabled = panZoomEnabled
                view.touchEnabled = touchEnabled
                view.contentAlpha = contentAlpha
                view.scaleMultiplier = scaleMultiplier
                view.targetFrameRate = targetFrameRate
                view.renderingEnabled = renderingEnabled
                view.onContentAspect = onContentAspect
                view.onError = onError
                view.load(dirPath, assetName, extraLayerDirs)
                view.syncRenderLoop()
                viewRef.value = view
            }
        },
        update = { view ->
            view.onTap = onTap
            view.onDragStart = onDragStart
            view.onDrag = onDrag
            view.onDragEnd = onDragEnd
            view.panZoomEnabled = panZoomEnabled
            view.touchEnabled = touchEnabled
            view.contentAlpha = contentAlpha
            view.scaleMultiplier = scaleMultiplier
            view.targetFrameRate = targetFrameRate
            view.renderingEnabled = renderingEnabled
            view.onContentAspect = onContentAspect
            view.onError = onError
            view.load(dirPath, assetName, extraLayerDirs)
            view.syncRenderLoop()
        }
    )

    LaunchedEffect(resetSignal) {
        if (resetSignal > 0) viewRef.value?.resetTransform()
    }
    // 宿主生命周期 → 停/启出帧循环。GLSurfaceView 自己不知道 Activity 何时进入后台，
    // 不接这条线会在后台继续出帧（耗电），回到前台时又可能因为上下文被回收而闪一下。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> viewRef.value?.onHostPause()
                Lifecycle.Event.ON_RESUME -> viewRef.value?.onHostResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // 已经 RESUMED（例如从列表直接进查看器）时补一次，保证循环被拉起
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            viewRef.value?.onHostResume()
        }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(Unit) {
        onDispose { viewRef.value?.release() }
    }
}

/**
 * GLSurfaceView + 4.x 渲染器。
 *
 * 渲染坐标系：`camera.setToOrtho(false, w, h)` → 世界坐标 = 视图像素，原点左下、y 向上，
 * 与 Spine 的世界坐标一致，因此只需要把骨骼缩放/平移到视口中心即可。
 */
private class Spine4GlView(context: Context) : GLSurfaceView(context), GLSurfaceView.Renderer {

    var touchEnabled: Boolean = true
    var panZoomEnabled: Boolean = false
    var contentAlpha: () -> Float = { 1f }
    var scaleMultiplier: Float = 1f
    var targetFrameRate: Int = 60
    var renderingEnabled: Boolean = true
    var onTap: (() -> Unit)? = null
    var onDragStart: (() -> Unit)? = null
    var onDrag: ((Float, Float) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null
    var onContentAspect: ((Float) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    /** 待加载的资源（UI 线程写，GL 线程读） */
    @Volatile private var pendingDir: String = ""
    @Volatile private var pendingAsset: String = ""
    @Volatile private var pendingExtraDirs: List<String> = emptyList()
    @Volatile private var pendingKey: String = ""

    @Volatile private var zoom: Float = 1f
    @Volatile private var panX: Float = 0f
    @Volatile private var panY: Float = 0f

    // GL 线程独占状态
    /**
     * 参与渲染的图层（按绘制顺序）。
     *
     * 动态皮肤常有 `B / M / T` 多套骨骼（背景 / 中景 / 人物），游戏里是叠在一起渲染的。
     * 旧实现只画 primary 一套，于是 `yixian_2` 选中 `2M` 时只显示中景、人物层 `2T`
     * 完全不参与 —— 用户看到的就是「只有背景，人物消失」。
     * 单骨骼资源（`feiteliedadi`、`zhaohe_4`）这里就只有 1 项，行为不变。
     */
    private var layers: List<LayerRuntime> = emptyList()
    private var batch: PolygonSpriteBatch? = null
    private var camera: OrthographicCamera? = null
    private var loadedKey: String = ""
    private var idleAnimation: String? = null
    private var actionAnimations: List<String> = emptyList()
    private var dragAnimations: List<String> = emptyList()

    /** 多图层共用一个 SkeletonRenderer（它无状态，只按 skeleton 出顶点） */
    private var sharedRenderer: SkeletonRenderer? = null
    private var boundsSize = Vector2()
    private var contentCenterX = 0f
    private var contentCenterY = 0f
    private var lastFrameNs = 0L
    private var viewWidth = 1
    private var viewHeight = 1
    private var stubGraphics: StubGraphics? = null

    // ── 出帧节拍 ───────────────────────────────────────────────────────────────
    private val choreographer = Choreographer.getInstance()
    private var renderLoopActive = false
    private var lastVsyncNanos = 0L

    /** 宿主生命周期是否已暂停（Activity onPause / 悬浮窗 Service 失去前台） */
    @Volatile private var pausedByLifecycle = false

    /** 视图所在窗口是否可见 */
    @Volatile private var windowVisible = true

    /**
     * vsync 驱动 + 按需出帧。
     *
     * **不能**用 `RENDERMODE_CONTINUOUSLY` 再在 `onDrawFrame` 里按时间戳「跳帧」：
     * 那种写法会在跳过的帧上留下「已清空但没绘制」的缓冲，屏幕表现为每两帧黑一次
     * ——也就是用户看到的异常闪烁（60Hz 屏幕上稳定 30Hz 闪）。这里改成「只在对的
     * 时刻 requestRender，每次 requestRender 必画一帧」，缓冲永远只有完整画面。
     */
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!renderLoopActive) return
            val interval = 1_000_000_000L / targetFrameRate.coerceIn(15, 120)
            if (frameTimeNanos - lastVsyncNanos >= interval) {
                lastVsyncNanos = frameTimeNanos
                requestRender()
            }
            if (renderLoopActive) choreographer.postFrameCallback(this)
        }
    }

    private fun shouldDriveRenderLoop(): Boolean =
        renderingEnabled && !pausedByLifecycle && windowVisible && isAttachedToWindow

    private fun updateRenderLoop() {
        if (!shouldDriveRenderLoop()) {
            if (renderLoopActive) {
                renderLoopActive = false
                choreographer.removeFrameCallback(frameCallback)
            }
            return
        }
        if (renderLoopActive) return
        renderLoopActive = true
        // 重置时间基，避免恢复时因为「距上次不足一个间隔」白等
        lastVsyncNanos = 0L
        choreographer.postFrameCallback(frameCallback)
    }

    /**
     *  GL 上下文是否已就绪。
     *
     *  **必须在 [onSurfaceCreated] 之后才创建 TextureAtlas / PolygonSpriteBatch**：
     *  `queueEvent` 提交的 Runnable 有可能在该线程第一次 onSurfaceCreated **之前**就被执行，
     *  此时线程上没有 current EGL context，`glCreateShader` 返回 0，gdx 抛出的
     *  `IllegalArgumentException: Error compiling shader:` 日志还是空的（拿不到 info log），
     *  表现成「4.x 资源一片黑」。实测就是这么挂的。
     */
    @Volatile private var surfaceReady = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!panZoomEnabled) return false
                val previous = zoom
                zoom = (zoom * detector.scaleFactor).coerceIn(MIN_ZOOM4, MAX_ZOOM4)
                // 以双指中心为锚点缩放（与 3.8 路径一致）：中心下的内容保持不动。
                // 旧实现只改 zoom，捏合时画面会从视口中心跳开。
                val ratio = if (previous > 0f) zoom / previous else 1f
                if (viewWidth > 0 && viewHeight > 0 && ratio != 1f) {
                    val centerX = viewWidth / 2f
                    val centerY = viewHeight / 2f
                    val focusX = detector.focusX
                    val focusY = viewHeight - detector.focusY // 屏幕 y 向下 → GL y 向上
                    panX = panX * ratio + (focusX - centerX) * (1f - ratio)
                    panY = panY * ratio + (focusY - centerY) * (1f - ratio)
                }
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            // 不 override onDown=true 时 GestureDetector 不会继续派发双击/单击。
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (panZoomEnabled) {
                    resetTransform()
                    return true
                }
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!touchEnabled) return false
                onTap?.invoke()
                queueEvent { playRandomAction() }
                return true
            }
        }
    )

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        setZOrderOnTop(true)
        setRenderer(this)
        // 按需出帧（见 frameCallback）：常驻/息屏时不空转，也不会出现「跳帧留黑缓冲」
        renderMode = RENDERMODE_WHEN_DIRTY
        // 暂停时保留 EGL 上下文：切到别的应用再回来不重建上下文 → 不重载纹理 → 不闪白
        preserveEGLContextOnPause = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateRenderLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == View.VISIBLE
        updateRenderLoop()
    }

    override fun onDetachedFromWindow() {
        renderLoopActive = false
        choreographer.removeFrameCallback(frameCallback)
        super.onDetachedFromWindow()
    }

    /** 宿主生命周期暂停：停掉 vsync 回调后再让 GLSurfaceView 暂停 */
    fun onHostPause() {
        pausedByLifecycle = true
        updateRenderLoop()
        onPause()
    }

    fun onHostResume() {
        pausedByLifecycle = false
        onResume()
        // 时间基归零：否则恢复后第一帧的 delta 会把动画往前跳一大段
        lastFrameNs = 0L
        updateRenderLoop()
    }

    // ------------------------------------------------------------------ 资源加载

    /** UI 线程：登记待加载资源；同一份资源不会重复加载 */
    fun load(dirPath: String, assetName: String, extraLayerDirs: List<String> = emptyList()) {
        val extras = extraLayerDirs.distinct()
        val key = "$dirPath/$assetName|${extras.joinToString("|")}"
        if (key == pendingKey) return
        pendingKey = key
        pendingDir = dirPath
        pendingAsset = assetName
        pendingExtraDirs = extras
        // 上下文还没建好就先不提交：onSurfaceCreated 里会用最新的 pendingKey 再拉一次
        if (surfaceReady) queueEvent { loadOnGlThread() }
    }

    private fun loadOnGlThread() {
        val key = pendingKey
        if (key.isEmpty()) return
        if (key == loadedKey) return
        if (!surfaceReady) return
        val dirPath = pendingDir
        val assetName = pendingAsset
        // 【不能先释放再加载】重建 TextureAtlas + 解析 .skel 要几十~上百毫秒；
        // 期间若 layers 为空，onDrawFrame 只清屏，Surface 全透明 —— 切资源时会闪白/黑。
        // 因此先把新图层全部建好，成功后再原子替换并释放旧的；失败则回滚到旧图层。
        val previousLayers = layers
        val previousBatch = batch
        val previousCamera = camera
        val newLayers = ArrayList<LayerRuntime>(3)
        try {
            // ① 决定要画哪几层。动态皮肤常有 B/M/T 三套骨骼（背景/中景/人物），
            //    游戏里是叠着渲染的；旧实现只画 primary 一套 → 人物层从不出现。
            val order = SpineLayerComposer.resolve(dirPath, assetName, pendingExtraDirs)
            if (order.isEmpty()) throw IllegalStateException("骨骼文件缺失：$assetName.skel")
            val isSdCharacter = isCharacterResourceDir(dirPath)

            // ② 逐层加载（各自的图集 + 骨骼 + 动画状态）
            var primaryData: SkeletonData? = null
            var primaryIdle: String? = null
            var actionSource: LayerRuntime? = null
            for (candidate in order) {
                val runtime = loadLayer(candidate.dirPath, candidate.assetName, isSdCharacter) ?: continue
                newLayers += runtime
                if (primaryData == null ||
                    (candidate.assetName.equals(assetName, ignoreCase = true) &&
                        candidate.dirPath == dirPath)
                ) {
                    primaryData = runtime.data
                    primaryIdle = runtime.idle
                    actionSource = runtime
                }
            }
            if (newLayers.isEmpty()) throw IllegalStateException("没有任何可用骨骼：$assetName")

            val data = primaryData ?: newLayers.first().data
            val newIdle = primaryIdle ?: newLayers.first().idle
            // 点击互动只取人物层（有动作的那套）；背景/中景通常没有可交互动作
            val interactLayer = actionSource ?: newLayers.last()
            val names = interactLayer.data.animations.map { it.name }
            val durations = interactLayer.data.animations.associate { it.name to it.duration }
            val newActions = SpineAnimationPolicy.pickActions(names, durations, newIdle)
            val newDrags = SpineAnimationPolicy.pickDrags(names, durations)

            // ③ 取景：叠加所有图层的包围盒（画布兜底 + 待机多帧中位数）
            //
            // 为什么必须合并各层：人物层 `T` 只是画面的一部分，背景层 `B` 更大；
            // 只按某一层取景会让其他层被裁掉或缩得很小。
            val canvasW = newLayers.maxOf { it.data.width }
            val canvasH = newLayers.maxOf { it.data.height }
            val useCharacterFraming = isSdCharacter && newLayers.size == 1
            val frames = ArrayList<Spine4FramingSampler.Box>()
            for (layer in newLayers) {
                val layerFrames = sampleBoundsAlong(layer, useCharacterFraming)
                if (layerFrames.isNotEmpty()) {
                    frames += layerFrames
                } else {
                    // 该层没有动画：用它的画布当一帧
                    frames += Spine4FramingSampler.Box(
                        left = layer.data.x,
                        bottom = layer.data.y,
                        width = layer.data.width,
                        height = layer.data.height
                    )
                }
            }
            val representative = if (useCharacterFraming) {
                // SD 小人：80% 分位面积帧（避开走位/特效极值），与 3.8 口径一致
                Spine4FramingSampler.representativeForCharacter(frames, canvasW, canvasH)
            } else {
                Spine4FramingSampler.representative(frames, canvasW, canvasH)
            }
            if (representative != null) {
                boundsSize.set(representative.width, representative.height)
                contentCenterX = representative.centerX
                contentCenterY = representative.centerY
            } else {
                val framing = Spine4FramingRule.choose(canvasW, canvasH, 0f, 0f)
                boundsSize.set(framing.width, framing.height)
                contentCenterX = data.x + framing.width / 2f
                contentCenterY = data.y + framing.height / 2f
            }

            val newBatch = PolygonSpriteBatch()
            val newCamera = OrthographicCamera()

            // ④ 原子替换：新图层全部就绪后才换字段 + 释放旧图集
            layers = newLayers
            idleAnimation = newIdle
            actionAnimations = newActions
            dragAnimations = newDrags
            batch = newBatch
            camera = newCamera
            zoom = 1f
            panX = 0f
            panY = 0f
            lastFrameNs = 0L
            loadedKey = key
            if (previousBatch != null && previousBatch !== newBatch) {
                runCatching { previousBatch.dispose() }
            }
            previousLayers.forEach { it.dispose() }
            Log.i(
                TAG4,
                "Spine 4.x 加载成功：$assetName version=${data.version} " +
                    "layers=${newLayers.map { it.name }} " +
                    "anims=${data.animations.size} canvas=${canvasW.toInt()}x${canvasH.toInt()} " +
                    "idle=$newIdle actions=${newActions.size} drags=$newDrags"
            )
            val aspect = if (boundsSize.y > 0f) boundsSize.x / boundsSize.y else 0f
            if (aspect > 0f) post { onContentAspect?.invoke(aspect) }
        } catch (t: Throwable) {
            // 回滚：新图层建到一半失败时，把已建的部分释放掉，绝不留下空白
            newLayers.forEach { it.dispose() }
            if (previousLayers.isNotEmpty()) {
                layers = previousLayers
                batch = previousBatch
                camera = previousCamera
                Log.e(TAG4, "Spine 4.x 加载失败：$assetName，已回滚到上一个资源", t)
            } else {
                loadedKey = ""
                Log.e(TAG4, "Spine 4.x 加载失败：$assetName", t)
            }
            val message = t.message ?: t.javaClass.simpleName
            post { onError?.invoke(message) }
        }
    }

    /** 是否 SD 小人资源（只有 SD 才做逐部件内容度量；动态皮肤用图层并集取景） */
    private fun isCharacterResourceDir(dirPath: String): Boolean {
        val p = dirPath.replace('\\', '/').lowercase()
        return p.contains("/game_assets/char/") || p.contains("/blhx_sd/")
    }

    /** 加载单个图层；失败返回 null（由调用方决定是否整体失败） */
    private fun loadLayer(
        dirPath: String,
        layerName: String,
        loadContentMetrics: Boolean
    ): LayerRuntime? {
        val atlasFile = resolveAtlasFileOrNull(dirPath, layerName) ?: return null
        val skelFile = File(dirPath, "$layerName.skel")
        if (!skelFile.isFile) return null
        // 与 3.8 运行时共用加载入口：旧版直通 alpha 图集在 GPU 上传前做 RGBA 分区外扩，
        // 修复透明接缝；同时按图集 pma 声明决定混合，不再硬编码直通。
        // Screen/Additive/Multiply 槽要求 PMA 纹理语义；先只读骨骼 slot.blendMode 探测，
        // 再让图集以 PMA 上传，避免 Screen 忽略 alpha 蒙版把柔光贴图整块画出来。
        val forcePma = Spine4BlendModeProbe.requiresPremultipliedAlpha(skelFile)
        val loadedAtlas = SpineAtlasLoader.load(
            Gdx.files.absolute(atlasFile.absolutePath),
            TAG4,
            forcePremultipliedAlpha = forcePma
        )
        val atlas = loadedAtlas.atlas
        try {
            val data = SkeletonBinary(atlas).readSkeletonData(
                Gdx.files.absolute(skelFile.absolutePath)
            )
            val skeleton = Skeleton(data).apply {
                setupPose()
                updateWorldTransform(Physics.update)
            }
            val state = AnimationState(AnimationStateData(data).apply { defaultMix = 0.2f })
            val idle = SpineAnimationPolicy.pickIdle(
                data.animations.map { it.name },
                data.animations.associate { it.name to it.duration }
            )
            idle?.let { state.setAnimation(0, it, true) }
            val regionAlpha = if (loadContentMetrics) {
                runCatching { SpineAtlasAlpha.read(atlas, loadedAtlas.pageFiles) }
                    .onFailure { Log.w(TAG4, "图层 $layerName 图集 alpha 扫描失败，回退几何包围盒", it) }
                    .getOrDefault(emptyMap())
            } else {
                emptyMap()
            }
            return LayerRuntime(
                layerName, atlas, loadedAtlas.premultipliedAlpha, data, skeleton, state, idle, regionAlpha
            )
        } catch (t: Throwable) {
            runCatching { atlas.dispose() }
            Log.w(TAG4, "图层 $layerName 加载失败（跳过）：${t.message}")
            return null
        }
    }

    /** atlas 定位：优先同名，退回目录名同名；都没有返回 null */
    private fun resolveAtlasFileOrNull(dirPath: String, assetName: String): File? {
        val primary = File(dirPath, "$assetName.atlas")
        if (primary.isFile) return primary
        val fallback = File(dirPath, "${File(dirPath).name}.atlas")
        if (fallback.isFile) return fallback
        return null
    }

    /**
     * atlas 文件解析：优先 `<asset>.atlas`，退回目录同名 atlas。
     *
     * 与 3.8 提取器一致：改造皮肤复用默认皮肤的 atlas（`boge.atlas` 配 `boge_g.skel`）。
     */
    private fun resolveAtlasFile(dirPath: String, assetName: String): File {
        val primary = File(dirPath, "$assetName.atlas")
        if (primary.isFile) return primary
        val fallback = File(dirPath, "${File(dirPath).name}.atlas")
        if (fallback.isFile) return fallback
        throw IllegalStateException("图集文件缺失：${primary.name}")
    }

    /**
     * 沿待机动画采样世界包围盒（GL 线程，加载时执行一次）。
     *
     * 用一条独立的 [Skeleton] 实例做采样，不污染正在渲染的 [skeletonInstance]，
     * 采样完把实例重置回 setup pose —— 否则第一帧会停在采样结束的那个姿态上。
     *
     * @return 各采样时刻的包围盒；动画缺失或解析失败时返回空列表（调用方回退画布）
     */
    private fun sampleBoundsAlong(
        layer: LayerRuntime,
        useContentProbe: Boolean
    ): List<Spine4FramingSampler.Box> {
        val data = layer.data
        val liveSkeleton = layer.skeleton
        val state = layer.state
        val idleName = layer.idle
        val animation = idleName?.let { name -> data.animations.firstOrNull { it.name == name } }
            ?: return emptyList()
        val probe = Skeleton(data)
        val samples = Spine4FramingSampler.SAMPLE_COUNT
        val offset = Vector2()
        val size = Vector2()
        val frames = ArrayList<Spine4FramingSampler.Box>(samples)
        for (i in 0 until samples) {
            val time = if (animation.duration > 0f) animation.duration * i / samples else 0f
            probe.setupPose()
            runCatching {
                animation.apply(
                    probe, 0f, time, false, null, 1f,
                    spine4.com.esotericsoftware.spine.Animation.MixFrom.setup,
                    false, false, false
                )
            }.onFailure { return emptyList() }
            probe.updateWorldTransform(Physics.update)
            var contentBox: ContentBox? = null
            if (useContentProbe && layer.regionAlpha.isNotEmpty()) {
                val alphaOf: (String?, String?) -> RegionAlpha = { name, path ->
                    layer.regionAlpha[name ?: ""] ?: layer.regionAlpha[path ?: ""] ?: RegionAlpha.FULL
                }
                val parts = runCatching { Spine4ContentProbe.frameParts(probe, alphaOf) }
                    .getOrDefault(emptyList())
                if (parts.isNotEmpty()) {
                    val namesOf: (Int) -> PartNames = { index ->
                        val slots = probe.slots
                        if (index in 0 until slots.size) {
                            val sl = slots[index]
                            PartNames(sl.data.name, sl.appliedPose.attachment?.name)
                        } else {
                            PartNames(null, null)
                        }
                    }
                    contentBox = FrameBoxSelector.select(parts, namesOf)
                        ?: ContentBoxTrimmer.trim(parts)
                }
            }
            if (contentBox != null && contentBox.isUsable) {
                frames += Spine4FramingSampler.Box(
                    left = contentBox.left,
                    bottom = contentBox.bottom,
                    width = contentBox.width,
                    height = contentBox.height
                )
            } else {
                offset.setZero()
                size.setZero()
                runCatching { probe.getBounds(offset, size, FloatArray()) }
                frames += Spine4FramingSampler.Box(
                    left = offset.x,
                    bottom = offset.y,
                    width = size.x,
                    height = size.y
                )
            }
        }
        // 复位真实实例：采样期间没有动过它，但 counter 归零能保证首帧从干净状态开始
        liveSkeleton.setupPose()
        runCatching { state.update(0f) }
        Log.i(
            TAG4,
            "取景采样：$idleName ${frames.size} 帧，面积中位数=${
                frames.map { it.area }.sorted().getOrNull((frames.size - 1) / 2)?.toInt()
            } 画布=${data.width.toInt()}x${data.height.toInt()}"
        )
        return frames
    }

    /**
     * 悬浮窗触摸命中：世界坐标下的逐部件可见性判断（与 3.8 的 [SpineHitTest] 同口径）。
     * 没有 regionAlpha（动态皮肤）时退回几何包围盒。
     */
    fun isContentTouch(viewX: Float, viewY: Float): Boolean {
        val active = layers
        if (active.isEmpty() || viewHeight <= 0) return false
        val worldX = viewX
        val worldY = viewHeight - viewY
        var reliable = false
        for (layer in active) {
            if (layer.regionAlpha.isEmpty()) continue
            reliable = true
            val alphaOf: (String?, String?) -> RegionAlpha = { name, path ->
                layer.regionAlpha[name ?: ""] ?: layer.regionAlpha[path ?: ""] ?: RegionAlpha.FULL
            }
            if (Spine4ContentProbe.hit(layer.skeleton, worldX, worldY, alphaOf)) return true
        }
        if (reliable) return false
        val offset = Vector2()
        val size = Vector2()
        for (layer in active) {
            runCatching {
                offset.setZero()
                size.setZero()
                layer.skeleton.getBounds(offset, size, FloatArray())
                if (worldX >= offset.x && worldX <= offset.x + size.x &&
                    worldY >= offset.y && worldY <= offset.y + size.y
                ) return true
            }
        }
        return false
    }

    private fun playRandomAction() {
        val pick = actionAnimations.randomOrNull() ?: return
        // 只让「有这几条动作的那一层」播（通常是人物的 T 层）。
        // 背景/中景层没有同名动画，硬播会抛异常或停在错误姿态。
        for (layer in layers) {
            val hasPick = layer.data.animations.any { it.name == pick }
            if (!hasPick) continue
            val idle = layer.idle ?: continue
            // 播完回到 idle
            layer.state.setAnimation(0, pick, false)
            layer.state.addAnimation(0, idle, true, 0f)
        }
    }

    fun resetTransform() {
        zoom = 1f
        panX = 0f
        panY = 0f
    }

    /** 目标帧率 / 渲染开关变化后由 Compose update 调用（幂等） */
    fun syncRenderLoop() = updateRenderLoop()

    fun release() {
        queueEvent { releaseResources() }
    }

    private fun releaseResources() {
        runCatching { batch?.dispose() }
        layers.forEach { it.dispose() }
        layers = emptyList()
        sharedRenderer = null
        batch = null
        camera = null
        loadedKey = ""
    }

    // ------------------------------------------------------------------ 触摸

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!touchEnabled) return false
        // 悬浮窗常驻场景（非查看器）：先按真实部件命中，透明空隙/四角不消费 DOWN，
        // 让事件继续穿透到下层应用（与 3.8 路径一致）。
        if (!panZoomEnabled && event.actionMasked == MotionEvent.ACTION_DOWN &&
            !isContentTouch(event.x, event.y)
        ) {
            return false
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                val dy = event.y - lastTouchY
                lastTouchX = event.x
                lastTouchY = event.y
                if (panZoomEnabled && event.pointerCount == 1 && !scaleDetector.isInProgress) {
                    panX += dx
                    // 屏幕 y 向下、世界 y 向上 → 取负
                    panY -= dy
                } else if (dx != 0f || dy != 0f) {
                    if (!dragging) {
                        dragging = true
                        onDragStart?.invoke()
                    }
                    onDrag?.invoke(dx, dy)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                // 指针数量变化时重置基准点，避免双指缩放结束瞬间跳一下。
                lastTouchX = event.x
                lastTouchY = event.y
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    onDragEnd?.invoke()
                }
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var dragging = false

    // ------------------------------------------------------------------ GL

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        stubGraphics = SpineGdxBootstrap.ensure(context)
        // 新的 GL 上下文：之前创建的纹理/缓冲区都已失效，强制重载
        surfaceReady = true
        loadedKey = ""
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        // 上下文就绪后再建 TextureAtlas / PolygonSpriteBatch（否则 shader 编译必然失败）
        loadOnGlThread()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = max(width, 1)
        viewHeight = max(height, 1)
        GLES20.glViewport(0, 0, viewWidth, viewHeight)
        stubGraphics?.setSize(viewWidth, viewHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        // 每次都清屏：本函数只在「该出帧」时被调用（WHEN_DIRTY + vsync 节拍），
        // 不存在「清了却不画」的帧，所以不会闪。清屏也让加载期间保持透明
        // （否则 Surface 可能停在不透明白/黑上，进页面先黑一下）。
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val activeLayers = layers
        if (activeLayers.isEmpty()) return
        val batchInstance = batch ?: return
        val cameraInstance = camera ?: return

        // 完全透明（退场结束）：只清屏，不提交 draw call。
        // 这一帧是「为了让 Surface 变透明」才画的，属于必要的一次性清屏。
        val alpha = contentAlpha().coerceIn(0f, 1f)
        if (alpha <= 0.004f) return

        val now = System.nanoTime()
        val delta = if (lastFrameNs == 0L) 0f else ((now - lastFrameNs) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNs = now

        // 取景：内容包围盒等比铺满视口，再叠加用户缩放/平移
        val fit = min(
            viewWidth / boundsSize.x.coerceAtLeast(1f),
            viewHeight / boundsSize.y.coerceAtLeast(1f)
        ) * FIT_MARGIN4 * scaleMultiplier * zoom

        cameraInstance.setToOrtho(false, viewWidth.toFloat(), viewHeight.toFloat())
        cameraInstance.update()
        batchInstance.projectionMatrix = cameraInstance.combined
        batchInstance.begin()
        // 按 B → M → T 的顺序逐层绘制：各层世界坐标同源（实测中心都在 x≈0~27），
        // 直接叠着画就是游戏里的画面。skeleton / projectionMatrix 两条渲染路径分别设置，
        // 同一 batch 可以连续 draw 多个 skeleton。
        for (layer in activeLayers) {
            // Spine 4.x 的根变换在 updateWorldTransform 时被烘焙进骨骼世界坐标；
            // 必须在 updateWorldTransform **之前**设置缩放/位置/颜色。旧代码先 update
            // 再 setScale/setPosition，拖动/缩放时整个模型慢一帧，首帧还会停在原点。
            layer.skeleton.setScale(fit, fit)
            layer.skeleton.setPosition(
                viewWidth / 2f + panX - contentCenterX * fit,
                viewHeight / 2f + panY - contentCenterY * fit
            )
            layer.skeleton.color.a = alpha
            layer.state.update(delta)
            layer.state.apply(layer.skeleton)
            layer.skeleton.updateWorldTransform(Physics.update)
            rendererInstance(batchInstance, layer)
        }
        batchInstance.end()
    }

    /** 用一个共享的 SkeletonRenderer 逐层 draw（预乘约定与导入管线一致） */
    private fun rendererInstance(batch: PolygonSpriteBatch, layer: LayerRuntime) {
        val r = sharedRenderer ?: SkeletonRenderer().also { sharedRenderer = it }
        // 每层按自己的图集声明设置混合（默认直通；pma:true 的自定义资源用预乘）。
        // 多页/多图层包可能混合两种来源，必须在每次 draw 前设置，不能只在创建时设一次。
        r.setPremultipliedAlpha(layer.premultipliedAlpha)
        r.draw(batch, layer.skeleton)
    }
}

/**
 * libgdx 静态桥接初始化（4.x 视图用）。
 *
 * 3.8 视图内部有一份等价的初始化代码（`SpineRenderer.onSurfaceCreated`）；这里抽出来给
 * 4.x 视图复用，保持 `if (Gdx.xxx == null)` 守卫，两个视图谁先创建都能正确初始化。
 */
internal object SpineGdxBootstrap {

    @Synchronized
    fun ensure(context: Context): StubGraphics? {
        if (Gdx.gl == null) {
            val gl20 = com.badlogic.gdx.backends.android.AndroidGL20()
            Gdx.gl = gl20
            Gdx.gl20 = gl20
        }
        if (Gdx.files == null) {
            val wrapper = context.applicationContext as? android.content.ContextWrapper
            if (wrapper != null) {
                Gdx.files = com.badlogic.gdx.backends.android.DefaultAndroidFiles(
                    context.applicationContext.assets, wrapper, false
                )
            }
        }
        runCatching { com.badlogic.gdx.utils.GdxNativesLoader.load() }
        var stub = Gdx.graphics as? StubGraphics
        if (stub == null) {
            stub = StubGraphics(context.resources.displayMetrics.density)
            Gdx.graphics = stub
        }
        if (Gdx.app == null) {
            Gdx.app = StubApplication()
        }
        return stub
    }
}

/**
 * 资源目录里的骨骼大版本（3 / 4 / …），读不出来返回 null。
 *
 * 只看文件头 128 字节，代价可忽略；[SpineSdView] 用它决定走 3.8 还是 4.x 渲染路径。
 * atlas 与骨骼同名时以骨骼为准（改造皮肤复用默认皮肤 atlas，不影响版本判定）。
 */
internal fun skeletonMajorVersionOf(dirPath: String, assetName: String): Int? = runCatching {
    val file = java.io.File(dirPath, "$assetName.skel")
    if (!file.isFile) return@runCatching null
    val head = file.inputStream().use { input ->
        val buffer = ByteArray(minOf(file.length(), 128L).toInt())
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n <= 0) break
            read += n
        }
        buffer
    }
    com.azurlane.blyy.util.gameimport.SpineBinaryHeader.read(head)
        ?.major
}.getOrNull()
