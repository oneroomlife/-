package com.azurlane.blyy.ui.components

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RectF
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.GestureDetector
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.badlogic.gdx.AbstractGraphics
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.backends.android.DefaultAndroidFiles
import com.badlogic.gdx.backends.android.AndroidGL20
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.g2d.PolygonSpriteBatch
import com.badlogic.gdx.graphics.g2d.TextureAtlas
import com.badlogic.gdx.graphics.glutils.GLVersion
import com.badlogic.gdx.math.Vector2
import com.badlogic.gdx.utils.FloatArray
import com.badlogic.gdx.utils.GdxNativesLoader
import com.esotericsoftware.spine.Animation
import com.esotericsoftware.spine.AnimationState
import com.esotericsoftware.spine.AnimationStateData
import com.esotericsoftware.spine.Skeleton
import com.esotericsoftware.spine.SkeletonBinary
import com.esotericsoftware.spine.SkeletonData
import com.esotericsoftware.spine.SkeletonRenderer
import com.esotericsoftware.spine.attachments.AtlasAttachmentLoader
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import com.azurlane.blyy.util.ChibiFrameRate
import com.azurlane.blyy.util.SECRETARY_SD_SCALE_MAX
import com.azurlane.blyy.util.SECRETARY_SD_SCALE_MIN
import java.io.File

private const val TAG = "SpineSdView"

/** 查看器缩放范围 */
private const val MIN_ZOOM = 0.4f
private const val MAX_ZOOM = 4f

/**
 * 「可见内容」铺满视口的比例。
 *
 * 取 1.0（贴边铺满）而不是 0.95：内容盒子现在已经是收紧后的可见范围
 * （[ContentBox]，不含透明占位与隐藏层），再留 5% 白边只会让原本就小的
 * SD 小人更小。留白交给调用方的窗口尺寸控制。
 */
private const val CONTENT_FIT_FILL = 1.0f

/**
 * 内容盒跨度不得小于 setup pose 骨骼跨度的该比例。
 *
 * 低于该比例说明采样到的待机动画隐藏了大部分身体（只留表情/局部特效），
 * 此时按内容盒铺满会把模型放大成"只剩一张脸"，故判定为度量失败并回退骨骼 AABB。
 */
private const val MIN_CONTENT_SPAN_RATIO = 0.25f

/**
 * Spine SD 小人 Compose 渲染组件。
 *
 * 在 [AndroidView] 内嵌一个 [GLSurfaceView]，使用 OpenGL ES 2.0 上下文渲染 Spine 3.8.99
 * 骨骼动画。libgdx 的 Gdx.gl/Gdx.files 静态字段在 GL context 创建后被同步初始化，
 * 因为 AndroidGL20 内部直接调用 [android.opengl.GLES20]，需要 GLSurfaceView 已绑定 GLContext。
 *
 * 资源从外部存储加载（用户导入到 Download/BLYY/blhx_sd/），通过 [Gdx.files.absolute]
 * 读取绝对路径的 .skel/.atlas/.png 三件套。
 *
 * 默认循环播放 idle 动画（stand/normal 等），点击视图时随机播放一个 action 动画
 * （attack/dance/touch 等），播放完毕后自动回到 idle 循环，过渡平滑。
 * 长按视图 500ms 后触发 "tuozhuai"（拖拽）动画循环播放，可在拖动状态下移动小人位置；
 * 释放后自动回到 idle 循环。
 * 点击同时通过 [onTap] 回调通知外部（用于播放语音等）。
 *
 * @param dirPath 资源目录绝对路径（如 /sdcard/Download/BLYY/blhx_sd/boge）
 * @param assetName 三件套主名（如 boge 或 boge_g），.skel 文件名为 $assetName.skel
 * @param modifier Compose 修饰符
 * @param scaleMultiplier 缩放倍率（1.0 = 默认自适应到视口 95%，0.5 = 半尺寸，1.5 = 放大 50%）；
 *   通过 AndroidView update 实时生效，无需重建 GLSurfaceView
 * @param onTap 点击小人回调（在 UI 线程触发，用于播放语音等）
 * @param panZoomEnabled 查看器模式：单指拖动平移 / 双指缩放 / 双击复位，
 *   不触发随机动作与拖拽动画（秘书舰悬浮窗保持 false）
 * @param resetSignal 数值变化即复位平移与缩放（查看器顶栏「适应屏幕」）
 */
@Composable
fun SpineSdView(
    dirPath: String,
    assetName: String,
    /** 同皮肤分包目录（B/M/T 例如 zhibojianb + zhibojiant），查看器传入后自动叠加合成 */
    extraLayerDirs: List<String> = emptyList(),
    modifier: Modifier = Modifier,
    scaleMultiplier: Float = 1f,
    /** 触摸交互开关（false=触摸穿透，应用内场景使用；系统悬浮窗场景保持默认 true） */
    touchEnabled: Boolean = true,
    onTap: (() -> Unit)? = null,
    onDragStart: (() -> Unit)? = null,
    onDrag: ((dx: Float, dy: Float) -> Unit)? = null,
    onDragEnd: (() -> Unit)? = null,
    /** 查看器模式：单指拖动平移、双指缩放、双击复位；不触发随机动作与拖拽动画 */
    panZoomEnabled: Boolean = false,
    /** 复位信号：数值变化时把平移/缩放恢复到初始状态（Compose 友好，不持有 View 引用） */
    resetSignal: Int = 0,
    /**
     * 内容不透明度（0..1）。
     *
     * **必须走 GL 而不是 Compose alpha**：本组件内部是 `setZOrderOnTop(true)` 的
     * GLSurfaceView，它的 Surface 是 SurfaceFlinger 里的独立图层，父级 Compose 的
     * `alpha` / `translationX` 不会作用到它上面（这也是过去「退出时资源慢一步消失」的根因）。
     * 这里把值交给 GL 线程（每帧读取，因此传的是取值函数而不是快照值：退场期间 alpha
     * 每帧都在变，用快照会逼宿主组件逐帧重组），逐帧乘进 `Skeleton.color.a`，由
     * SkeletonRenderer 写进顶点色 alpha，实现与页面退场动画同步的真实淡出。
     */
    contentAlpha: () -> Float = { 1f },
    /**
     * 渲染帧率档位（见 [ChibiFrameRate]），默认 60fps、可选 30fps。
     *
     * 历史实现用 `RENDERMODE_CONTINUOUSLY` 无条件跟随屏幕刷新率出帧：悬浮窗常驻桌面时
     * 这是纯耗电（骨骼 + 蒙皮每帧重算），而 SD 待机动画本身没有 60fps 以上的细节。
     * 现在改为 vsync 驱动的按需出帧，目标帧率由本参数决定，运行中可实时切换。
     */
    targetFrameRate: Int = ChibiFrameRate.FPS_DEFAULT,
    /**
     * 渲染总开关（默认开启）。
     *
     * 置 false 时停止出帧，GL 线程进入等待，CPU/GPU 占用归零。用于「息屏」这类
     * 宿主窗口不会收到 `onPause` 的场景——系统悬浮窗的 LifecycleOwner 恒为 RESUMED，
     * 拿不到 Activity 的生命周期回调，只能由 Service 显式下发。
     * 视图不可见（`onWindowVisibilityChanged`）与宿主生命周期暂停由组件内部自行处理，
     * 无需调用方重复传参。
     */
    renderingEnabled: Boolean = true,
    /**
     * 内容宽高比回调（w/h，基于「可见内容」而非骨骼 AABB）。
     *
     * 资源加载完成后在 UI 线程回调一次（皮肤切换/热重载后再次回调）。
     * 悬浮窗据此把窗口尺寸收缩到小人真实显示范围，避免透明边距吞掉触摸。
     */
    onContentAspect: ((Float) -> Unit)? = null
) {
    // ── 版本分派 ─────────────────────────────────────────────────────────────
    // 游戏 2026-12 客户端开始下发 Spine 4.3.23 的 SD 小人 / 动态皮肤，而内置的
    // spine-libgdx 3.8.99 读不了 4.x（反之亦然）。两套运行时靠包名重定位共存：
    // 4.x 走 [Spine4SdView]，3.7/3.8 继续走本文件这套成熟实现，老资源零影响。
    val spineMajor = remember(dirPath, assetName) { skeletonMajorVersionOf(dirPath, assetName) }
    if (spineMajor != null && spineMajor >= 4) {
        Spine4SdView(
            dirPath = dirPath,
            assetName = assetName,
            extraLayerDirs = extraLayerDirs,
            modifier = modifier,
            scaleMultiplier = scaleMultiplier,
            touchEnabled = touchEnabled,
            onTap = onTap,
            onDragStart = onDragStart,
            onDrag = onDrag,
            onDragEnd = onDragEnd,
            panZoomEnabled = panZoomEnabled,
            resetSignal = resetSignal,
            contentAlpha = contentAlpha,
            targetFrameRate = targetFrameRate,
            renderingEnabled = renderingEnabled,
            onContentAspect = onContentAspect
        )
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current

    // 保存上次资源路径，用于检测变化触发热重载（替代旧的 key() 重建方案）
    // 旧方案：key(dirPath, assetName) 变化时销毁重建整个 GLSurfaceView（EGL context 重建 ~100ms）
    // 新方案：update 中检测变化，调用 reloadAsset 在 GL 线程热重载 Spine 资源（~20ms，无闪烁）
    var lastDirPath by remember { mutableStateOf(dirPath) }
    var lastAssetName by remember { mutableStateOf(assetName) }
    var lastExtraLayerDirs by remember { mutableStateOf(extraLayerDirs) }
    var lastResetSignal by remember { mutableStateOf(resetSignal) }

    val viewRef = remember { mutableStateOf<SpineSdGlSurfaceView?>(null) }

    AndroidView(
        factory = { ctx ->
            SpineSdGlSurfaceView(
                ctx = ctx,
                dirPath = dirPath,
                assetName = assetName,
                extraLayerDirs = extraLayerDirs,
                scaleMultiplier = scaleMultiplier,
                touchEnabled = touchEnabled,
                onTap = onTap,
                onDragStart = onDragStart,
                onDrag = onDrag,
                onDragEnd = onDragEnd,
                panZoomEnabled = panZoomEnabled,
                contentAlpha = contentAlpha,
                targetFrameRate = targetFrameRate,
                renderingEnabled = renderingEnabled,
                onContentAspect = onContentAspect
            ).also { viewRef.value = it }
        },
        update = { view ->
            // 实时更新缩放倍率（无需重建 GLSurfaceView）
            view.scaleMultiplier = scaleMultiplier
            // 退场淡出：GL 侧内容 alpha（Surface 图层不受 Compose alpha 影响）
            view.contentAlpha = contentAlpha
            // 实时更新触摸开关（应用内触摸穿透模式切换）
            view.touchEnabled = touchEnabled
            // 帧率档位与渲染开关：切换时立即改变出帧节拍 / 停帧，不重建 GLSurfaceView
            view.targetFrameRate = targetFrameRate
            view.renderingEnabled = renderingEnabled
            // 回调引用可能随重组变化（lambda 捕获了外部状态），保持最新
            view.onContentAspect = onContentAspect
            // 检测 Spine 资源路径变化（切换皮肤）：热重载，不重建 GLSurfaceView
            if (dirPath != lastDirPath || assetName != lastAssetName ||
                extraLayerDirs != lastExtraLayerDirs
            ) {
                lastDirPath = dirPath
                lastAssetName = assetName
                lastExtraLayerDirs = extraLayerDirs
                view.reloadAsset(dirPath, assetName, extraLayerDirs)
            }
            // 复位：切回初始平移/缩放（查看器「适应屏幕」按钮）
            if (resetSignal != lastResetSignal) {
                lastResetSignal = resetSignal
                view.resetTransform()
            }
        },
        modifier = modifier
    )

    DisposableEffect(lifecycleOwner) {
        val observer = object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) { viewRef.value?.onResume() }
            override fun onPause(owner: LifecycleOwner) { viewRef.value?.onPause() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // ZOrderOnTop 的 SurfaceView 是独立图层，比 Compose 视图晚一步销毁：不主动隐藏的话
            // 页面已经切走、模型还留在屏幕上（「退出后残留」）。
            //
            // 顺序很关键：先 visibility=GONE 让 SurfaceFlinger 立刻撤掉这一层（同步、不阻塞），
            // 再 onPause()（内部要等 GL 线程停到安全点，会阻塞主线程约一帧）。
            // 反过来先 onPause 的话，那次阻塞正好压在退场动画的最后一帧上，就是肉眼可见的顿挫。
            viewRef.value?.let { view ->
                view.visibility = View.GONE
                view.onPause()
            }
        }
    }
}

/**
 * Spine 渲染容器。继承 [GLSurfaceView]，配置 GLES2 + RGBA8888 + 透明 Surface。
 *
 * 使用 [setZOrderOnTop] 把 GL Surface 提到窗口顶部，配合 alpha=0 的 clear color
 * 实现透明背景，避免被同窗口的 ComposeView 遮挡。
 *
 * 点击视图时通过 [queueEvent] 在 GL 线程触发随机 action 动画，同时在 UI 线程
 * 调用 [onTap] 回调通知外部播放语音等。
 */
private class SpineSdGlSurfaceView(
    ctx: Context,
    dirPath: String,
    assetName: String,
    extraLayerDirs: List<String>,
    scaleMultiplier: Float,
    touchEnabled: Boolean,
    private val onTap: (() -> Unit)?,
    private val onDragStart: (() -> Unit)?,
    private val onDrag: ((Float, Float) -> Unit)?,
    private val onDragEnd: (() -> Unit)?,
    /** 查看器模式：拖动平移 + 双指缩放 + 双击复位 */
    private val panZoomEnabled: Boolean = false,
    /** 内容不透明度（0..1）：GL 侧顶点 alpha，用于退场淡出；每帧取值，故用函数而非快照 */
    contentAlpha: () -> Float = { 1f },
    /** 可见内容宽高比回调（GL 线程 → post 到 UI 线程） */
    onContentAspect: ((Float) -> Unit)? = null,
    /** 目标渲染帧率，见 [ChibiFrameRate] */
    targetFrameRate: Int = ChibiFrameRate.FPS_DEFAULT,
    /** 渲染总开关：false 时停止出帧（息屏 / 宿主不可见） */
    renderingEnabled: Boolean = true
) : GLSurfaceView(ctx) {

    /**
     * 可见内容宽高比回调（可随时更新，随重组变化）。
     *
     * GL 线程加载完资源后通过 [post] 切回 UI 线程调用，避免在 GL 线程触碰 Compose 状态。
     */
    @Volatile var onContentAspect: ((Float) -> Unit)? = onContentAspect

    /** 缩放倍率，可实时更新（由 AndroidView update 回调设置），每帧由 SpineRenderer 读取 */
    @Volatile var scaleMultiplier: Float = scaleMultiplier

    /**
     * 触摸交互开关（由 AndroidView update 回调设置）。
     *
     * - true：正常处理点击/拖动/长按，且只在「可见内容」几何范围内命中
     *   （[SpineHitTest] 逐部件判定，透明留白处的事件穿透到下层）
     * - false：OnTouchListener 直接返回 false，所有触摸事件穿透到下层
     *   （触摸穿透模式：桌面悬浮窗与应用内共用同一个开关）
     *
     * 系统悬浮窗场景下除本字段外还有窗口级 FLAG_NOT_TOUCHABLE 双保险，
     * 两者由 SecretaryOverlayService 同步设置。
     */
    @Volatile var touchEnabled: Boolean = touchEnabled

    /**
     * 内容不透明度取值函数（0..1），由 [SpineSdView] 的 `contentAlpha` 驱动。
     *
     * 每帧由 [SpineRenderer] 调用并写入 `Skeleton.color.a`。之所以不用 `View.alpha`：
     * GLSurfaceView 的 Surface 是独立图层，`View.alpha` 在低版本不生效且会干扰
     * SurfaceControl 合成，只有 GL 侧顶点 alpha 才是跨版本可靠的真淡出。
     */
    @Volatile var contentAlpha: () -> Float = contentAlpha

    /**
     * 目标渲染帧率（可实时更新，见 [ChibiFrameRate]）。
     *
     * 出帧节拍由 [frameCallback] 按 vsync 驱动，这里只决定「每几个 vsync 出一次帧」。
     * 切换档位后清空 [lastRenderNanos]，让新节拍从下一帧立刻生效，不必等一个旧周期。
     */
    @Volatile
    var targetFrameRate: Int = ChibiFrameRate.normalize(targetFrameRate)
        set(value) {
            val normalized = ChibiFrameRate.normalize(value)
            if (field == normalized) return
            field = normalized
            lastRenderNanos = 0L
        }

    /**
     * 渲染总开关。false 时移除 vsync 回调、GL 线程休眠（不再 requestRender）。
     *
     * 与 [onPause] 的区别：[onPause] 是 GLSurfaceView 的线程级暂停（会丢弃 EGL surface），
     * 这里只是「不出帧」，EGL context 与已上传纹理全部保留，恢复时无重建开销。
     */
    @Volatile
    var renderingEnabled: Boolean = renderingEnabled
        set(value) {
            if (field == value) return
            field = value
            updateRenderLoop()
        }

    // ---------- vsync 驱动的按需出帧 ----------
    //
    // 原先 renderMode = RENDERMODE_CONTINUOUSLY，GL 线程无条件跟随屏幕刷新率绘制：
    // 悬浮窗常驻桌面时即使小人静止也在跑骨骼 + 蒙皮，熄屏后同样满负荷（系统悬浮窗
    // 的 LifecycleOwner 恒 RESUMED，拿不到 onPause）。改为 WHEN_DIRTY 后，由本 View
    // 在 UI 线程按目标帧率调用 requestRender()，其余时间 GL 线程阻塞在条件变量上。
    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }
    private var renderLoopActive = false

    /** 上一次实际出帧的 vsync 时间戳；0 表示「无历史」，下一帧必须出 */
    private var lastRenderNanos = 0L

    /** 宿主生命周期是否已暂停（由 [onPause]/[onResume] 维护） */
    private var pausedByLifecycle = false

    /** 视图所在窗口是否可见（由 [onWindowVisibilityChanged] 维护） */
    private var windowVisible = true

    /**
     * 屏幕是否点亮（由 [onScreenStateChanged] 维护）。
     *
     * 熄屏时系统不再产生 vsync，出帧回调本来就会停摆；但要真正做到「GL 线程休眠」，
     * 必须在熄屏那一刻主动移除回调 —— 否则唤醒后可能积压一次补帧，且状态判断会失真。
     * 这条路径对应用内小人、资产查看器与系统悬浮窗同时生效，不依赖 Service 广播。
     */
    private var screenOn = true

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!renderLoopActive) return
            val interval = ChibiFrameRate.intervalNanos(targetFrameRate)
            if (ChibiFrameRate.shouldRenderFrame(frameTimeNanos, lastRenderNanos, interval)) {
                lastRenderNanos = frameTimeNanos
                requestRender()
            }
            if (renderLoopActive) choreographer.postFrameCallback(this)
        }
    }

    /** 是否需要出帧：可见 + 已挂载 + 未被生命周期暂停 + 开关打开 + 屏幕点亮 */
    private fun shouldDriveRenderLoop(): Boolean =
        renderingEnabled && !pausedByLifecycle && windowVisible && screenOn && isAttachedToWindow

    /**
     * 按当前状态启停出帧循环（幂等，UI 线程调用）。
     *
     * 任一前提被打破就彻底移除 vsync 回调（而不是在回调里空转），
     * 这样熄屏后 UI 线程也不再每帧被唤醒，才是真正省电。
     */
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
        // 恢复出帧时重置时间基：否则可能因「距上次出帧不足一个间隔」而白等一帧
        lastRenderNanos = 0L
        choreographer.postFrameCallback(frameCallback)
    }

    /**
     * GLSurfaceView 最新尺寸缓存（px），由 [onSizeChanged] 在 UI 线程更新，
     * 供 GL 线程的 SpineRenderer 通过 [viewSizeProvider] 读取。
     *
     * 用 @Volatile 保证 UI 线程写入对 GL 线程立即可见，避免读到部分更新的值。
     * 首次 layout 前为 0，SpineRenderer 会回退到 onSurfaceChanged 的缓存值。
     */
    @Volatile private var liveWidth: Int = 0
    @Volatile private var liveHeight: Int = 0

    // 长按检测 Handler：在 init 块中调度长按回调，onDetachedFromWindow 中清理
    private val longPressHandler = Handler(Looper.getMainLooper())
    private var longPressRunnable: Runnable? = null

    /** 拖动平移基准点（查看器模式） */
    private var lastPanX = 0f
    private var lastPanY = 0f

    // SpineRenderer 通过 lambda 每帧读取最新的 scaleMultiplier 和 view 尺寸，
    // 无需重建 GLSurfaceView 即可实时缩放且骨骼始终居中（绕过 onSurfaceChanged 异步延迟）
    private val spineRenderer = SpineRenderer(
        context.applicationContext,
        dirPath,
        assetName,
        extraLayerDirs,
        scaleProvider = { scaleMultiplier },
        viewSizeProvider = { liveWidth to liveHeight },
        zoomProvider = { zoom },
        panProvider = { panX to panY },
        alphaProvider = { contentAlpha() },
        contentAspectListener = { aspect ->
            // GL 线程 → UI 线程：Compose 状态只能在主线程写
            post { onContentAspect?.invoke(aspect) }
        }
    )

    /** 查看器交互：平移（GL 坐标系，y 轴向上）与缩放倍率 */
    @Volatile private var panX = 0f
    @Volatile private var panY = 0f
    @Volatile private var zoom = 1f

    /** 复位：平移归零、缩放归 1（双击或顶栏按钮触发） */
    fun resetTransform() {
        panX = 0f
        panY = 0f
        zoom = 1f
    }

    /**
     * View 尺寸变化时缓存最新尺寸（UI 线程），供 GL 线程 SpineRenderer 实时读取。
     *
     * 覆盖此方法而非直接读 width/height 是为了：
     * 1. 用 @Volatile 字段保证跨线程可见性（View.width/height 本身非 volatile）
     * 2. 在尺寸变化瞬间立即更新，不依赖 GL 线程的 onSurfaceChanged 异步回调
     */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        liveWidth = w
        liveHeight = h
        // 尺寸变化后主动补一帧：WHEN_DIRTY 模式下没有持续的绘制请求，
        // 若恰好错过 vsync 回调，会有一帧停留在旧尺寸的画面（拉伸/错位）。
        if (isAttachedToWindow) requestRender()
    }

    /**
     * 热重载 Spine 资源（切换皮肤时由 AndroidView update 回调调用）。
     *
     * 在 GL 线程执行 [SpineRenderer.reloadAsset]，复用现有 GLSurfaceView / EGL context，
     * 仅重新加载 Spine 三件套资源，避免重建 GLSurfaceView 的开销（EGL context 重建 ~100ms）。
     */
    fun reloadAsset(
        newDirPath: String,
        newAssetName: String,
        newExtraLayerDirs: List<String>
    ) {
        queueEvent { spineRenderer.reloadAsset(newDirPath, newAssetName, newExtraLayerDirs) }
    }

    init {
        setEGLContextClientVersion(2)
        // RGBA8888 + 无 depth/stencil（2D 渲染用不到深度）
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderOnTop(true)
        setRenderer(spineRenderer)
        // 按需出帧：由 vsync 回调按目标帧率调用 requestRender()（见 frameCallback）。
        // 不用 RENDERMODE_CONTINUOUSLY —— 那会让 GL 线程无条件跟随刷新率空转，
        // 悬浮窗常驻桌面 / 熄屏时都是纯耗电。
        renderMode = RENDERMODE_WHEN_DIRTY
        // 暂停时保留 EGL 上下文：切到别的应用（尤其是全屏游戏）再回来时，
        // 不重建上下文就不会重新解包/上传纹理，避免「回来先黑一下再亮起来」的闪烁
        preserveEGLContextOnPause = true

        // 触摸处理：区分点击、快速拖动与长按拖动。
        // GLSurfaceView 设置 OnTouchListener 后会消费整个触摸序列，
        // 父级 Compose 的 pointerInput(detectDragGestures) 收不到事件，
        // 因此拖动必须在 GLSurfaceView 内部识别并回调外部，否则 SD 小人无法拖动。
        //
        // 【关键 1】必须使用 event.rawX / rawY（屏幕绝对坐标）计算位移，不能用 event.x / y。
        // 原因：event.x/y 是相对于 GLSurfaceView 自身的坐标。拖动时 onDrag 回调会更新
        // localOffsetX/Y，导致 GLSurfaceView 跟随手指移动。下一帧 ACTION_MOVE 时，
        // event.x/y 是相对于【已移动后的 GLSurfaceView】的坐标，而 lastX/lastY 是上一帧
        // 相对【旧位置】的坐标，两者参考系不同，dx = event.x - lastX 会接近 0，
        // 导致小人"卡住"——手指移动但小人不动或移动很慢。
        // rawX/rawY 始终是屏幕绝对坐标，参考系不变，dx/dy 能正确反映手指实际移动量。
        //
        // 【关键 2】ACTION_DOWN 时必须调用 parent.requestDisallowInterceptTouchEvent(true)，
        // 否则父容器（如可滚动的 NavHost 页面、verticalScroll 列表）会在手指移动时
        // 调用 onInterceptTouchEvent 拦截整个触摸序列，导致 GLSurfaceView 收到
        // ACTION_CANCEL 而非 ACTION_MOVE，拖动功能完全失效。
        // ACTION_UP/CANCEL 时恢复父容器拦截能力，避免影响其他交互。
        //
        // 【tuozhuai 动画统一触发】无论快速拖动（touchSlop 内启动）还是长按拖动（500ms 超时），
        // 进入拖动状态时（onDragStart 触发、显示"拖动调整位置"提示）都同步调用
        // triggerDragAnimation()，确保拖动反馈动画与 UI 提示同步出现，
        // 避免"直接拖动功能未触发 tuozhuai"的问题。
        // 拖动结束（ACTION_UP/CANCEL）统一调用 returnToIdle() 回到 idle 循环。
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downRawX = 0f
        var downRawY = 0f
        var lastRawX = 0f
        var lastRawY = 0f
        var dragging = false
        var isLongPressTriggered = false

        // 统一的拖动入口：通知外部 + 触发 tuozhuai 动画
        // 无论快速拖动还是长按拖动，都通过此函数进入拖动状态，确保 UI 提示与动画同步。
        fun enterDragState(longPress: Boolean) {
            if (dragging) return
            dragging = true
            isLongPressTriggered = longPress
            // 触觉反馈
            performHapticFeedback(
                if (longPress) HapticFeedbackConstants.LONG_PRESS
                else HapticFeedbackConstants.VIRTUAL_KEY
            )
            // 通知外部进入拖动状态（UI 显示"拖动调整位置"标签等）
            onDragStart?.invoke()
            // 在 GL 线程触发 tuozhuai 动画（循环播放）
            // 与"拖动调整位置"提示同步出现，避免直接拖动时无动画反馈
            queueEvent { spineRenderer.triggerDragAnimation() }
        }

        // 统一的拖动退出：回到 idle 动画 + 通知外部
        fun exitDragState() {
            if (!dragging) return
            // 拖动结束：在 GL 线程回到 idle 动画
            queueEvent { spineRenderer.returnToIdle() }
            onDragEnd?.invoke()
        }

        // 查看器交互：缩放（双指）与双击复位
        val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val previous = zoom
                    zoom = (zoom * detector.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
                    if (width <= 0 || height <= 0) return true
                    val ratio = zoom / previous
                    // 以双指中心为锚点缩放：中心点下的内容保持不动
                    val centerX = width / 2f
                    val centerY = height / 2f
                    val focusX = detector.focusX
                    val focusY = height - detector.focusY // 转成 GL 坐标（y 向上）
                    panX = panX * ratio + (focusX - centerX) * (1f - ratio)
                    panY = panY * ratio + (focusY - centerY) * (1f - ratio)
                    return true
                }
            }
        ).apply { isQuickScaleEnabled = false }

        val doubleTapDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                // GestureDetector 约定：onDown 必须返回 true，否则后续双击/单击都不会派发。
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    // 查看器模式（panZoomEnabled）此前吞掉了所有点击，用户点动态皮肤/小人没反应。
                    // 与 4.x 路径统一：不拖动、不缩放时单击仍可随机播放一条互动动作。
                    queueEvent { spineRenderer.triggerRandomAction() }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    resetTransform()
                    return true
                }
            }
        )

        setOnTouchListener { v, event ->
            // 触摸穿透模式：直接返回 false，所有触摸事件穿透到下层 UI。
            // 桌面悬浮窗（窗口级 FLAG_NOT_TOUCHABLE）与应用内共用同一个开关，
            // 窗口级 flags 因系统原因未生效时这里仍是有效兜底。
            // 注意：必须写 this.touchEnabled。构造参数与之同名会遮蔽属性——
            // 直接写 touchEnabled 读到的是「创建时」的构造参数，运行时切换开关不生效
            // （历史 bug：应用内穿透无效、悬浮窗穿透偶发失效）。
            if (!this@SpineSdGlSurfaceView.touchEnabled) return@setOnTouchListener false

            if (panZoomEnabled) {
                scaleDetector.onTouchEvent(event)
                doubleTapDetector.onTouchEvent(event)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        lastPanX = event.x
                        lastPanY = event.y
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (event.pointerCount == 1) {
                            val dx = event.x - lastPanX
                            val dy = event.y - lastPanY
                            // 屏幕 y 向下、GL y 向上，平移量取反
                            panX += dx
                            panY -= dy
                        }
                        lastPanX = event.x
                        lastPanY = event.y
                    }

                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                        // 指针数量变化时重置基准点，避免缩放瞬间跳一下
                        lastPanX = event.x
                        lastPanY = event.y
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return@setOnTouchListener true
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 触摸穿透：仅当触摸点真正落在「小人画出来的地方」时才消费事件。
                    //
                    // 【演进】
                    // 1) 最初用 touchAreaRatio 中心矩形，粗糙且仍含大量透明区域；
                    // 2) 改为骨骼 AABB（getBounds）矩形判断——矩形把小人的空隙
                    //    （两腿之间、举手下方、腋下）也算成可交互区域，且 AABB 往往远大于
                    //    可见形体，导致「窗口透明处照样吞触摸」；
                    // 3) 现在改为 [SpineRenderer.isContentTouch]：逐 slot 用真实的四边形 /
                    //    三角网做命中测试（并跳过 alpha≈0 的隐藏层与纯透明占位贴图），
                    //    交互区域与显示区域一致，窗口内空隙不再拦截下层触摸。
                    //
                    // 未渲染就绪（bounds 未生成）时同样不消费，避免窗口刚出现的几帧
                    // 整块透明区域拦截下层触摸。
                    if (width <= 0 || height <= 0) return@setOnTouchListener false
                    if (!spineRenderer.isContentTouch(event.x, event.y)) {
                        return@setOnTouchListener false
                    }
                    // 阻止父容器拦截后续 MOVE/UP 事件，确保拖动序列完整送达 GLSurfaceView
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    downRawX = event.rawX; downRawY = event.rawY
                    lastRawX = event.rawX; lastRawY = event.rawY
                    dragging = false
                    isLongPressTriggered = false
                    // 调度长按检测：500ms 后未移动则触发长按拖动 + tuozhuai 动画
                    longPressRunnable = Runnable {
                        if (!dragging) {
                            enterDragState(longPress = true)
                        }
                    }
                    longPressHandler.postDelayed(longPressRunnable!!, longPressTimeout)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && (abs(event.rawX - downRawX) > touchSlop ||
                            abs(event.rawY - downRawY) > touchSlop)) {
                        // 在长按超时前检测到移动：取消长按，进入快速拖动模式
                        longPressRunnable?.let { longPressHandler.removeCallbacks(it) }
                        longPressRunnable = null
                        // 同步触发 tuozhuai 动画（与"拖动调整位置"提示同步）
                        enterDragState(longPress = false)
                    }
                    if (dragging) {
                        onDrag?.invoke(event.rawX - lastRawX, event.rawY - lastRawY)
                    }
                    lastRawX = event.rawX; lastRawY = event.rawY
                }
                MotionEvent.ACTION_UP -> {
                    // 清除长按计时器
                    longPressRunnable?.let { longPressHandler.removeCallbacks(it) }
                    longPressRunnable = null
                    if (!dragging) {
                        // 点击：触发随机 action 动画 + 回调外部 onTap（播放语音等）
                        queueEvent { spineRenderer.triggerRandomAction() }
                        onTap?.invoke()
                        performClick()
                    } else {
                        // 拖动结束：统一回到 idle 动画（无论快速拖动还是长按拖动）
                        exitDragState()
                    }
                    // 恢复父容器拦截能力，避免影响后续其他交互（如页面滚动）
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    dragging = false
                    isLongPressTriggered = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { longPressHandler.removeCallbacks(it) }
                    longPressRunnable = null
                    // 拖动被中断：统一回到 idle 动画
                    exitDragState()
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    dragging = false
                    isLongPressTriggered = false
                }
            }
            true
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateRenderLoop()
    }

    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        screenOn = screenState == View.SCREEN_STATE_ON
        updateRenderLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // 悬浮窗被系统策略隐藏（如 Settings 的 hideOverlayWindows）时会走到这里，
        // 此时窗口不可见，没有必要继续出帧。
        windowVisible = visibility == View.VISIBLE
        updateRenderLoop()
    }

    override fun onResume() {
        super.onResume()
        pausedByLifecycle = false
        updateRenderLoop()
    }

    override fun onPause() {
        // 先停出帧回调，再走 GLSurfaceView 的线程暂停（后者会等待 GL 线程到安全点）
        pausedByLifecycle = true
        updateRenderLoop()
        super.onPause()
    }

    override fun onDetachedFromWindow() {
        // 先摘掉 vsync 回调，避免 GL 线程已退出后仍有 requestRender 打进来
        renderLoopActive = false
        choreographer.removeFrameCallback(frameCallback)
        // 视图销毁时清理 Handler 回调，避免内存泄漏
        longPressRunnable?.let { longPressHandler.removeCallbacks(it) }
        longPressRunnable = null
        super.onDetachedFromWindow()
    }
}

/**
 * GLSurfaceView.Renderer 实现：负责初始化 libgdx 静态字段、加载 Spine 资源、每帧推进动画。
 *
 * libgdx 静态字段是 process-global 的，因此用 `if (Gdx.gl == null)` 守卫避免重复初始化。
 *
 * 动画分类策略：
 * - IDLE 动画（循环）：stand / stand2 / normal / sit / sleep — 静态待机动作
 * - ACTION 动画（一次性）：attack / dance / touch / skill / victory 等 — 互动触发动作
 * 点击时随机选一个 ACTION 播放一次，结束后自动回到随机 IDLE 循环。
 */
private class SpineRenderer(
    private val appContext: Context,
    dirPath: String,
    assetName: String,
    extraLayerDirs: List<String>,
    /** 缩放倍率提供者：每帧调用读取最新值，支持运行时动态调整（如用户在设置面板拖动滑块） */
    private val scaleProvider: () -> Float,
    /**
     * View 实时尺寸提供者：每帧调用读取 GLSurfaceView 的最新 width/height（px）。
     *
     * 【时序竞态修复】requiredSize 变化后 GLSurfaceView 在 UI 线程立即 measure/layout，
     * 但 GL 线程的 onSurfaceChanged 是异步触发的，期间 onDrawFrame 若仍用旧的
     * viewWidth/viewHeight 缓存值计算骨骼位置，会导致：
     *   - 新 userScale 已生效（update 回调立即设置）
     *   - 旧 viewWidth 未更新（onSurfaceChanged 未触发）
     *   - scale = min(旧viewW/boundsW, 旧viewH/boundsH) * 0.95 * 新userScale
     *   - 骨骼中心 = 旧viewW/2（相对旧 GLSurfaceView 中心）
     *   - 但 GLSurfaceView 实际尺寸已变大，骨骼偏左上角
     *
     * 通过 viewSizeProvider 在 onDrawFrame 中实时读取 UI 线程最新的 view 尺寸，
     * 绕过 onSurfaceChanged 的异步延迟，确保骨骼始终居中渲染。
     * 返回 (0, 0) 时回退到 onSurfaceChanged 的缓存值（首次渲染前 layout 未完成）。
     */
    private val viewSizeProvider: () -> Pair<Int, Int>,
    /** 查看器缩放倍率（叠加在自适应缩放上） */
    private val zoomProvider: () -> Float = { 1f },
    /** 查看器平移量（GL 坐标，单位像素） */
    private val panProvider: () -> Pair<Float, Float> = { 0f to 0f },
    /**
     * 内容不透明度提供者（0..1，每帧读取）。
     *
     * 写入 `Skeleton.color.a`：SkeletonRenderer 会把 skeleton color 乘进每个顶点的
     * alpha（`alpha = skeletonColor.a * slotColor.a * regionColor.a * 255`），
     * 因此这是整只小人一起淡出的正确入口，且不需要改 draw call。
     */
    private val alphaProvider: () -> Float = { 1f },
    /**
     * 可见内容宽高比回调（w/h）。
     *
     * 资源加载完成、[baseBoundsW]/[baseBoundsH] 由「可见内容测量」刷新后调用一次；
     * 悬浮窗据此把窗口收缩到小人真实显示范围（窗口尺寸 = 内容尺寸 × 显示倍率）。
     */
    private val contentAspectListener: (Float) -> Unit = {}
) : GLSurfaceView.Renderer {

    /** 当前 Spine 资源目录路径（@Volatile 支持 GL 线程热重载时读取最新值） */
    @Volatile private var currentDirPath: String = dirPath
    /** 当前 Spine 资源三件套主名（@Volatile 支持 GL 线程热重载时读取最新值） */
    @Volatile private var currentAssetName: String = assetName
    /** 当前同皮肤分包目录（B/T 分包合成用；GL 线程热重载时读取） */
    @Volatile private var currentExtraLayerDirs: List<String> = extraLayerDirs
    /**
     * 一次性建好、整体替换的资源快照。
     *
     * **为什么要有这个类型**：2026-12-16 的 bug（3.8 资源只显示一帧残影）根因是
     * 加载函数里把 `skeleton` / `atlas` 的**字段赋值漏掉了** —— 只给局部变量赋了值。
     * 这种缺陷既没有编译错误也没有运行时异常，日志照样打印「Loaded」，只能靠人眼比对画面。
     *
     * 现在改成：加载期间所有产物先装进这个 data class，成功后 `installed` 一次性整体替换。
     * 漏掉其中一个字段会在**构造点**就编译不过（必填参数），而不是在渲染时静默失效。
     */
    private data class InstalledAsset(
        val atlas: TextureAtlas,
        val skeleton: Skeleton,
        val state: AnimationState,
        val renderer: SkeletonRenderer,
        val batch: PolygonSpriteBatch
    )

    /** 当前生效的资源（null = 尚未加载成功）。渲染循环只读它，不读零散字段。 */
    @Volatile private var installed: InstalledAsset? = null

    /**
     * 3.8 多图层/分包动态皮肤的一套图层运行时。
     *
     * `zhibojianB`（背景）与 `zhibojianT`（人物）可能分散在两个目录，各自有独立的
     * `.skel/.atlas/页 PNG/AnimationState`。3.8 以前只画一套骨骼，因此只显示其中一半。
     */
    private data class Layer38Asset(
        val dirPath: String,
        val name: String,
        val layer: SpineLayerPolicy.Layer,
        val atlas: TextureAtlas,
        val data: SkeletonData,
        val skeleton: Skeleton,
        val state: AnimationState,
        val premultipliedAlpha: Boolean,
        val idle: String?
    )

    /** 3.8 多图层快照：与单骨骼 [InstalledAsset] 互斥，二者任一时刻只有一份生效。 */
    private data class LayeredInstalled(
        val layers: List<Layer38Asset>,
        val renderer: SkeletonRenderer,
        val batch: PolygonSpriteBatch
    )

    @Volatile private var layeredInstalled: LayeredInstalled? = null

    /** 多图层点击动作的解锁时间（动作结束自动回到 idle；到点解锁避免永久禁用点击） */
    @Volatile private var layeredActionEndNs: Long = 0L

    // 以下五个只是 [installed] 的只读投影：保留原有调用点（onDrawFrame 等）不改，
    // 但**不存在独立赋值** —— 想改其中任何一个都必须整体替换 [installed]，
    // 从类型层面杜绝「漏赋值」。
    private val atlas: TextureAtlas? get() = installed?.atlas
    private val batch: PolygonSpriteBatch? get() = installed?.batch

    /**
     * 预定义的 idle 动画名集合（覆盖碧蓝航线 SD 小人常见命名）。
     *
     * 碧蓝航线 SD 资源的 idle 动画名可能因舰娘/资源版本不同而异，
     * 尽量覆盖所有可能的命名变体。若资源中不包含任何预定义 idle 名，
     * 则回退到第一个动画作为 idle（见采样逻辑）。
     */
    private val idleAnimationNames = setOf(
        "stand", "stand2", "normal", "sit", "sleep", "idle", "idle2",
        "daiji", "daiji2",  // 日语"待機"罗马音
        "wait", "wait2",
        "breath", "breathing"
    )

    /**
     * 碧蓝航线 SD 小人的拖拽动画名（长按拖动时循环播放）。
     *
     * 取自共享规则 [SpineAnimationPolicy.DRAG_NAMES]：**不含 `move`**。
     * `move` / `walk` 带根位移，拖动时循环会让角色一直往一个方向走，
     * 松手回到 idle 时又瞬移回原位 —— 用户看到的就是「一拖就闪/一跳」。
     */
    private val dragAnimationNames = SpineAnimationPolicy.DRAG_NAMES

    /**
     * **绝不能当待机循环**的动画名（死亡/受击/破坏）。
     *
     * 踩过的坑：`char/2b` 这类资源里 `dead` 的 attachment 覆盖率最高（倒地时部件反而全开），
     * 旧逻辑「按覆盖率排序」就会把 `dead` 选成待机 —— 模型一进查看器就是「躺在地上的一团」，
     * 用户看到的是「SD 小人乱成一团/位置错乱」。待机必须优先命中已知待机名，
     * 覆盖率只在同优先级内做参考。
     */
    private val nonIdleAnimationNames = setOf(
        "dead", "die", "death", "broken", "break", "dmg", "damage",
        "hurt", "hit", "down", "fall", "gameover"
    )

    private val skeleton: Skeleton? get() = installed?.skeleton
    private val animState: AnimationState? get() = installed?.state
    private val renderer: SkeletonRenderer? get() = installed?.renderer
    private var stubGraphics: StubGraphics? = null

    /** 所有动画名列表（加载后填充） */
    private var allAnimationNames: List<String> = emptyList()
    /** action 动画名列表（排除 idle 和 drag） */
    private var actionAnimationNames: List<String> = emptyList()
    /**
     * 按「形态完整度」降序排列的待机候选（首选第一个）。
     *
     * 见 [pickFullBodyIdle]：部分皮肤的某些动画会关掉大量 slot。
     */
    private var idleCoverageOrder: List<String> = emptyList()

    /** 可用的 idle 动画名列表（与实际资源交集） */
    private var availableIdleNames: List<String> = emptyList()
    /** 可用的 drag 动画名列表（与实际资源交集） */
    private var availableDragNames: List<String> = emptyList()

    /**
     * 「可见内容」包围盒（setup/idle pose 采样 + 贴图不透明像素收紧），scale=1 时。
     *
     * 【为什么不是 `Skeleton.getBounds()`】
     * getBounds 返回的是所有 attachment 顶点的 AABB，它会：
     * - 忽略贴图里的透明像素（大量占位 region 整块是空的，四边形却很大）
     * - 忽略 slot 颜色 alpha=0 的隐藏层
     * - 把离体武器/特效/装饰层算进包围盒
     * 于是「自适应缩放 = min(视口/包围盒)」把真正可见的躯体压得很小，
     * 表现为「部分 SD 小人即使放到最大仍然很小」。
     *
     * 现在由 [SpineContentProbe] + [ContentBoxTrimmer] 测量真实可见范围
     * （详见 SpineContentMetrics.kt），窗口与取景都按这个盒子计算。
     */
    private var baseBoundsW = 0f
    private var baseBoundsH = 0f
    private var baseBoundsOffsetX = 0f
    private var baseBoundsOffsetY = 0f

    /** 图集 region 名称 → 可见信息（不透明占比 + 不透明子矩形），命中测试与度量共用 */
    @Volatile private var regionAlpha: Map<String, RegionAlpha> = emptyMap()

    /** 上次上报的内容宽高比（避免重复回调触发窗口 resize 抖动） */
    private var lastReportedAspect = 0f

    /**
     * 逐部件命中测试是否可信。
     *
     * 内容度量成功（[applyContentBox]）才置 true；贴图解码失败回退 AABB 时为 false，
     * 此时 [isContentTouch] 只做包围盒判断，避免「整个小人都点不动」。
     */
    @Volatile private var hitTestReliable = false

    private var lastTimeNs = 0L

    /** 诊断日志节流（仅 log.tag.SpineSdView=DEBUG 时用） */
    private var lastFrameDebugMs = 0L
    private var viewWidth = 0
    private var viewHeight = 0
    private var loadFailed = false

    /** 当前是否正在播放 action 动画（防止点击重叠触发） */
    @Volatile private var isPlayingAction = false

    /** 当前是否正在播放 drag 动画（防止与 action 冲突） */
    @Volatile private var isDragging = false

    /**
     * 当前帧骨骼边界框在 view 坐标系中的位置（Android 坐标系，原点左上、Y 朝下）。
     *
     * 由 [onDrawFrame] 每帧更新，供 [SpineSdGlSurfaceView] 的 OnTouchListener 在
     * ACTION_DOWN 时判断触摸点是否落在角色实际范围内：
     * - 在 bounds 内 → 消费事件，正常处理点击/拖动
     * - 在 bounds 外 → 返回 false，事件穿透到下层 App（解决透明区域拦截触摸的问题）
     *
     * 【坐标系转换】SpineRenderer 用 libgdx 坐标系（原点左下、Y 朝上），
     * skel.x/skel.y 是根骨骼世界坐标。骨骼边界框居中在 view 中心：
     *   left = (vw - baseBoundsW * scale) / 2
     *   top = (vh - baseBoundsH * scale) / 2
     *   right = left + baseBoundsW * scale
     *   bottom = top + baseBoundsH * scale
     * （推导：baseBoundsOffsetX/Y 在居中计算中被消去，只剩 baseBoundsW/H × scale）
     *
     * 用 @Volatile 保证 GL 线程写入对 UI 线程立即可见；每帧创建新 RectF 实例，
     * 避免 RectF 内部字段跨线程写入的部分可见性问题。
     *
     * null 表示首次渲染前 bounds 未就绪，调用方应默认消费事件（避免首次点击失效）。
     */
    @Volatile private var _boundsInViewport: RectF? = null
    val boundsInViewport: RectF? get() = _boundsInViewport

    /**
     * 加载 Spine 三件套资源（.skel + .atlas + .png）。
     *
     * 从 [onSurfaceCreated] 和 [reloadAsset] 调用，在 GL 线程执行。
     * 首次加载时 [atlas]/[batch] 为 null，直接创建；
     * 热重载时先 dispose 旧资源（释放 GL 纹理和 GPU 缓冲区）再重新加载。
     *
     * 加载步骤：
     * 1. 释放旧资源（热重载场景）
     * 2. 读取 .skel + .atlas，创建 TextureAtlas / Skeleton / AnimationState
     * 3. 采样 idle 动画边界作为自适应缩放基准
     * 4. 分类动画（idle / action / drag）
     * 5. 创建 PolygonSpriteBatch，默认播放随机 idle 循环
     */
    /**
     * 3.8 多图层 / 分包动态皮肤的加载路径。
     *
     * 与单骨骼 [loadAsset] 互斥：全部图层（各自独立的 atlas/skeleton/AnimationState）
     * 与共享 batch 建好后原子替换；失败释放半成品并保持上一份画面不动。
     * 取景用全部图层 idle 包围盒的并集（背景与人物同一世界坐标系），保证两层对齐合成。
     */
    private fun loadLayeredAsset(sources: List<SpineLayerCandidate>): Boolean {
        val previousSingle = installed
        val previousLayered = layeredInstalled
        val prevPlayingAction = isPlayingAction
        val prevDragging = isDragging
        val prevAllAnimations = allAnimationNames
        val prevActionAnimations = actionAnimationNames
        val prevIdleOrder = idleCoverageOrder
        val prevIdleNames = availableIdleNames
        val prevDragNames = availableDragNames
        val prevBoundsW = baseBoundsW
        val prevBoundsH = baseBoundsH
        val prevOffsetX = baseBoundsOffsetX
        val prevOffsetY = baseBoundsOffsetY
        val prevRegionAlpha = regionAlpha
        val prevHitReliable = hitTestReliable
        val built = ArrayList<Layer38Asset>(sources.size)
        var pendingBatch: PolygonSpriteBatch? = null
        try {
            for (source in sources) {
                val atlasFile = resolveAtlasFileForDir(source.dirPath, source.assetName)
                val skelFile = File(source.dirPath, "${source.assetName}.skel")
                if (!skelFile.isFile) {
                    throw java.io.FileNotFoundException("骨骼文件不存在：${skelFile.absolutePath}")
                }
                val forcePma = Spine38BlendModeProbe.requiresPremultipliedAlpha(skelFile)
                val loadedAtlas = SpineAtlasLoader.load(
                    Gdx.files.absolute(atlasFile.absolutePath),
                    TAG,
                    forcePremultipliedAlpha = forcePma
                )
                val newAtlas = loadedAtlas.atlas
                try {
                    val loader = AtlasAttachmentLoader(newAtlas)
                    val data = SkeletonBinary(loader).apply { scale = 1f }
                        .readSkeletonData(Gdx.files.absolute(skelFile.absolutePath))
                    val skeleton = Skeleton(data).apply {
                        setToSetupPose()
                        updateWorldTransform()
                    }
                    val names = data.animations.map { it.name }
                    val durations = data.animations.associate { it.name to it.duration }
                    val idle = SpineAnimationPolicy.pickIdle(names, durations)
                    val state = AnimationState(AnimationStateData(data).apply { defaultMix = 0.2f })
                    idle?.let { state.setAnimation(0, it, true) }
                    built += Layer38Asset(
                        dirPath = source.dirPath,
                        name = source.assetName,
                        layer = source.layer,
                        atlas = newAtlas,
                        data = data,
                        skeleton = skeleton,
                        state = state,
                        premultipliedAlpha = loadedAtlas.premultipliedAlpha,
                        idle = idle
                    )
                } catch (t: Throwable) {
                    runCatching { newAtlas.dispose() }
                    throw t
                }
            }
            if (built.isEmpty()) throw IllegalStateException("没有任何可用图层：$currentAssetName")

            // 取景：把每层待机动画采样出来的世界包围盒并起来（B/T 共享同一坐标系）
            val frames = ArrayList<Spine4FramingSampler.Box>()
            for (layer in built) {
                val layerFrames = sampleLayerBounds38(layer)
                if (layerFrames.isNotEmpty()) {
                    frames += layerFrames
                } else {
                    frames += Spine4FramingSampler.Box(
                        layer.data.x, layer.data.y, layer.data.width, layer.data.height
                    )
                }
            }
            val canvasW = built.maxOf { it.data.width }
            val canvasH = built.maxOf { it.data.height }
            val rep = Spine4FramingSampler.representative(frames, canvasW, canvasH)
            val boundsW: Float
            val boundsH: Float
            val offsetX: Float
            val offsetY: Float
            if (rep != null) {
                offsetX = rep.left
                offsetY = rep.bottom
                boundsW = rep.width.coerceAtLeast(1f)
                boundsH = rep.height.coerceAtLeast(1f)
            } else {
                val framing = Spine4FramingRule.choose(canvasW, canvasH, 0f, 0f)
                offsetX = 0f
                offsetY = 0f
                boundsW = framing.width
                boundsH = framing.height
            }

            val interact = built.firstOrNull {
                it.dirPath == currentDirPath && it.name.equals(currentAssetName, true)
            } ?: built.firstOrNull { it.name.equals(currentAssetName, true) } ?: built.last()
            val names = interact.data.animations.map { it.name }
            val durations = interact.data.animations.associate { it.name to it.duration }
            val newActions = SpineAnimationPolicy.pickActions(names, durations, interact.idle)
            val newDrags = SpineAnimationPolicy.pickDrags(names, durations)
            val newAllAnimations = built.flatMap { layer ->
                layer.data.animations.map { it.name }
            }.distinct()
            val idleList = built.mapNotNull { it.idle }.distinct()

            val newBatch = PolygonSpriteBatch()
            pendingBatch = newBatch
            val newRenderer = SkeletonRenderer()

            // 元数据与运行时快照一起切换
            layeredInstalled = LayeredInstalled(built, newRenderer, newBatch)
            installed = null
            layeredActionEndNs = 0L
            isPlayingAction = false
            isDragging = false
            allAnimationNames = newAllAnimations
            actionAnimationNames = newActions
            availableIdleNames = idleList
            idleCoverageOrder = listOfNotNull(interact.idle).ifEmpty { idleList.take(1) }
            availableDragNames = newDrags
            baseBoundsOffsetX = offsetX
            baseBoundsOffsetY = offsetY
            baseBoundsW = boundsW
            baseBoundsH = boundsH
            regionAlpha = emptyMap()
            hitTestReliable = false
            lastReportedAspect = 0f
            reportContentAspect()
            loadFailed = false
            lastTimeNs = System.nanoTime()
            pendingBatch = null
            // 旧快照到这里才释放
            if (previousSingle != null) {
                runCatching { previousSingle.atlas.dispose() }
                runCatching { previousSingle.batch.dispose() }
            }
            if (previousLayered != null) {
                runCatching { previousLayered.batch.dispose() }
                previousLayered.layers.forEach { runCatching { it.atlas.dispose() } }
            }
            Log.i(
                TAG,
                "Loaded layered Spine asset=$currentAssetName layers=" +
                    built.joinToString { "${it.layer}:${it.name}@${File(it.dirPath).name}" } +
                    " bounds=${boundsW.toInt()}x${boundsH.toInt()} idle=${interact.idle} " +
                    "actions=${newActions.size}"
            )
            return true
        } catch (e: Exception) {
            pendingBatch?.let { runCatching { it.dispose() } }
            built.forEach { layer -> runCatching { layer.atlas.dispose() } }
            isPlayingAction = prevPlayingAction
            isDragging = prevDragging
            allAnimationNames = prevAllAnimations
            actionAnimationNames = prevActionAnimations
            idleCoverageOrder = prevIdleOrder
            availableIdleNames = prevIdleNames
            availableDragNames = prevDragNames
            baseBoundsW = prevBoundsW
            baseBoundsH = prevBoundsH
            baseBoundsOffsetX = prevOffsetX
            baseBoundsOffsetY = prevOffsetY
            regionAlpha = prevRegionAlpha
            hitTestReliable = prevHitReliable
            loadFailed = previousSingle == null && previousLayered == null
            if (previousSingle != null || previousLayered != null) {
                lastReportedAspect = 0f
                reportContentAspect()
                Log.e(TAG, "Failed to load layered Spine asset=$currentAssetName，已保留上一个资源", e)
            } else {
                Log.e(TAG, "Failed to load layered Spine asset=$currentAssetName", e)
            }
            return false
        }
    }

    private fun resolveAtlasFileForDir(dirPath: String, assetName: String): File {
        val primary = File(dirPath, "$assetName.atlas")
        if (primary.isFile) return primary
        val fallback = File(dirPath, "${File(dirPath).name}.atlas")
        if (fallback.isFile) return fallback
        throw java.io.FileNotFoundException(
            "图集文件不存在：尝试 $assetName.atlas 与 ${fallback.name}，目录=$dirPath"
        )
    }

    /** 采样一个 3.8 图层的 idle 世界包围盒（独立 probe，不扰动正在渲染的骨骼） */
    private fun sampleLayerBounds38(layer: Layer38Asset): List<Spine4FramingSampler.Box> {
        val idleName = layer.idle ?: return emptyList()
        val animation = layer.data.animations.firstOrNull { it.name == idleName } ?: return emptyList()
        val probe = Skeleton(layer.data)
        val offset = Vector2()
        val size = Vector2()
        val temp = FloatArray()
        val samples = Spine4FramingSampler.SAMPLE_COUNT
        val frames = ArrayList<Spine4FramingSampler.Box>(samples)
        for (i in 0 until samples) {
            val t = if (animation.duration > 0f) animation.duration * i / samples else 0f
            probe.setToSetupPose()
            val ok = runCatching {
                animation.apply(
                    probe, 0f, t, false, null, 1f,
                    Animation.MixBlend.first, Animation.MixDirection.`in`
                )
                probe.updateWorldTransform()
                offset.setZero()
                size.setZero()
                probe.getBounds(offset, size, temp)
            }.isSuccess
            if (!ok) continue
            frames += Spine4FramingSampler.Box(offset.x, offset.y, size.x, size.y)
        }
        layer.skeleton.setToSetupPose()
        runCatching { layer.state.update(0f) }
        return frames
    }

    private fun loadAsset(): Boolean {
        // 先看是否属于多图层/分包皮肤（B/M/T）。有 2 种以上图层走多骨骼叠加渲染；
        // 普通单骨骼 SD 小人保持原路径不变。
        val layerSources = SpineLayerComposer.resolve(
            currentDirPath,
            currentAssetName,
            currentExtraLayerDirs
        )
        if (layerSources.size > 1) return loadLayeredAsset(layerSources)

        // 【不能先释放再加载】旧实现开头就 atlas?.dispose() + skeleton = null，
        // 而 loadAsset 在 GL 线程执行一次可能要几十~上百毫秒（解 .skel、建纹理、
        // 采样待机边界）。这段时间里 onDrawFrame 看到 skeleton == null 只会清屏，
        // Surface 就是全透明 —— 用户看到的是「切皮肤时闪一下白/黑」。
        // 现在改成：先把新资源完整建好，再原子替换 + 释放旧资源（见下方 swap），
        // 失败时直接抛，旧资源原封不动（连「切坏了变空白」都不会发生）。
        // 旧资源快照：加载成功前一律不释放，失败时原样保留（见 catch）
        val previous = installed
        val previousLayered = layeredInstalled
        val prevPlayingAction = isPlayingAction
        val prevDragging = isDragging
        val prevAllAnimations = allAnimationNames
        val prevActionAnimations = actionAnimationNames
        val prevIdleOrder = idleCoverageOrder
        val prevIdleNames = availableIdleNames
        val prevDragNames = availableDragNames
        val prevBoundsW = baseBoundsW
        val prevBoundsH = baseBoundsH
        val prevOffsetX = baseBoundsOffsetX
        val prevOffsetY = baseBoundsOffsetY
        val prevRegionAlpha = regionAlpha
        val prevHitReliable = hitTestReliable
        // 新资源在成功前只暂存在这里；中途抛异常时由 catch 释放，避免纹理/缓冲区泄漏
        var pendingAtlas: TextureAtlas? = null
        var pendingBatch: PolygonSpriteBatch? = null

        try {
            isPlayingAction = false
            isDragging = false
            val skelFile: FileHandle = Gdx.files.absolute("$currentDirPath/$currentAssetName.skel")
            if (!skelFile.exists()) {
                throw java.io.FileNotFoundException("骨骼文件不存在：$currentDirPath/$currentAssetName.skel")
            }
            // atlas 优先用 assetName.atlas（如 boge_g.atlas），
            // 不存在则回退到目录名同名 atlas（如 boge.atlas，改造/换皮皮肤复用默认皮肤 atlas）
            val dirName = currentDirPath.substringAfterLast('/')
            val primaryAtlas = Gdx.files.absolute("$currentDirPath/$currentAssetName.atlas")
            val atlasFile: FileHandle = if (primaryAtlas.exists()) primaryAtlas
                else Gdx.files.absolute("$currentDirPath/$dirName.atlas")
            if (!atlasFile.exists()) {
                throw java.io.FileNotFoundException(
                    "图集文件不存在：尝试 $currentAssetName.atlas 与 $dirName.atlas，目录=$currentDirPath"
                )
            }

            // 统一图集加载入口：自动做分区 RGBA 外扩（旧资源无须重新导入也能消除
            // 透明接缝），并且只按图集 pma 声明决定混合公式，不再做容易误判的像素抽样。
            val forcePma = Spine38BlendModeProbe.requiresPremultipliedAlpha(
                File(currentDirPath, "$currentAssetName.skel")
            )
            val loadedAtlas = SpineAtlasLoader.load(
                atlasFile, TAG, forcePremultipliedAlpha = forcePma
            )
            val newAtlas = loadedAtlas.atlas
            pendingAtlas = newAtlas
            // 注意：这里**刻意先不写 atlas 字段**。新 atlas 建好、骨骼图集都还是局部变量；
            // 全部成功后才在末尾一次性换上（原子替换），中途任何一步抛异常都不会让渲染器
            // 看到「skeleton 有值但 atlas 已废」的半成品状态（那会画出空纹理 → 闪）。
            val loader = AtlasAttachmentLoader(newAtlas)
            val skelReader = SkeletonBinary(loader).apply { scale = 1f }
            val skeletonData = skelReader.readSkeletonData(skelFile)

            // 【完整性自检】AtlasAttachmentLoader 找不到 region 时会抛
            // RuntimeException（"Region not found in atlas"），但只覆盖被 skin
            // 实际引用的 attachment。这里额外核一遍「加载后每个 slot 的 attachment
            // 是否都绑到了真实 region」，因为空 region 会让部件整块消失，
            // 表现为「部分缺失」而不是报错。
            val newSkeleton = Skeleton(skeletonData).apply {
                setToSetupPose()
                updateWorldTransform()
            }
            val missingRegions = mutableListOf<String>()
            newSkeleton.slots.forEach { slot ->
                val attachment = slot.attachment ?: return@forEach
                val path = when (attachment) {
                    is com.esotericsoftware.spine.attachments.RegionAttachment -> attachment.path
                    is com.esotericsoftware.spine.attachments.MeshAttachment -> attachment.path
                    else -> null
                }
                if (path != null && newAtlas.findRegion(path) == null) missingRegions += path
            }
            if (missingRegions.isNotEmpty()) {
                Log.w(
                    TAG,
                    "图集缺 ${missingRegions.size} 个 region（部件会整块缺失）：" +
                        missingRegions.take(12) + "，atlas=${atlasFile.name()}"
                )
            }

            // 计算「可见内容」边界：采样待机动画关键帧，逐部件测量真实可见范围。
            //
            // 【为什么不用 Skeleton.getBounds】
            // 它返回所有 attachment 顶点的 AABB，会忽略贴图透明像素、alpha=0 的隐藏层，
            // 并把离体武器/特效算进包围盒；SD 资源里大量 region 是透明占位块，
            // AABB 因此远大于可见形体，「自适应缩放 = min(视口/AABB)」把小人压得很小
            // （部分导入资源即使放大到最大仍然很小）。
            // 这里改用 SpineContentProbe + ContentBoxTrimmer 测量可见内容（见 baseBoundsW 注释）。
            //
            // 仍然只采样 idle 动画：attack/dance 等动作肢体伸展远大于待机，
            // 用它们做基准会让待机时的小人缩得更小。
            val idleAnimNames = idleAnimationNames.filter { name ->
                skeletonData.animations.any { it.name == name }
            }.ifEmpty {
                skeletonData.animations.maxByOrNull { it.duration }?.let { listOf(it.name) }
                    ?: skeletonData.animations.take(1).map { it.name }
            }

            // 图集不透明像素扫描只做一次：命中测试与内容度量共用同一份结果
            regionAlpha = runCatching { SpineAtlasAlpha.read(newAtlas, loadedAtlas.pageFiles) }
                .onFailure { Log.w(TAG, "图集 alpha 扫描失败，回退为整块可见", it) }
                .getOrDefault(emptyMap())

            val idleContent = measureContentBox(skeletonData, idleAnimNames)
            if (idleContent != null) {
                applyContentBox(idleContent)
                Log.i(TAG, "Idle content bounds (sampled from $idleAnimNames): " +
                    "offset=($baseBoundsOffsetX, $baseBoundsOffsetY), " +
                    "size=($baseBoundsW, $baseBoundsH), regions=${regionAlpha.size}")
            } else {
                // 度量失败（空骨骼/贴图无法解码）→ 退回骨骼 AABB，保证至少能显示
                fallbackToSkeletonBounds(skeletonData, idleAnimNames)
            }

            // 分类动画
            allAnimationNames = skeletonData.animations.map { it.name }

            // 【关键】待机动画名各皮肤不统一，且有些动画会**关掉大量部位**
            // （实测 `aersasi` 的 normal 只保留 197/218 个 attachment，动作 1~8 保留 218）。
            // 【关键】挑一条「真正会动 + 形态完整」的待机动画。
            //
            // 碧蓝动态皮肤（spinepainting）的动画名与 SD 小人完全不同：
            // 实测 zhezhi_2 / zhaohe_4 / zhuzi_2_DOA / aersasi 的动态皮肤都是
            //   1(0.00) 2(0.00) …… normal(18.67)
            // 也就是前面若干条**时长为 0 的占位动画**（有些版本还带 drag/ex 等真实动画），
            // 真正的循环待机只有最后那条长动画。
            //
            // 旧逻辑只按「名字命中 idleAnimationNames」+「attachment 覆盖率高」排序，
            // 两条动画覆盖率打平时 sortedByDescending 稳定排序会保留原始顺序，
            // 于是可能选到时长 0 的占位动画 → 画面完全静止，
            // 用户看到的就是「动态立绘没有动态、被当成静态图加载」。
            //
            // 新逻辑把「时长为 0」作为硬性降级条件：有真实时长的动画永远优先。
            val coverage = mutableMapOf<String, Int>()
            val probe = Skeleton(skeletonData)
            skeletonData.animations.forEach { anim ->
                probe.setToSetupPose()
                anim.apply(
                    probe, 0f, minOf(0.1f, anim.duration / 2f), false, null, 1f,
                    Animation.MixBlend.first, Animation.MixDirection.`in`
                )
                probe.updateWorldTransform()
                coverage[anim.name] = probe.slots.count { it.attachment != null }
            }
            val bestCoverage = coverage.values.maxOrNull() ?: 0
            val fullBodyNames = coverage.filterValues { it >= bestCoverage - 2 }.keys

            /** 有实际时长的动画（>0.1s 才算「会动」） */
            val animatedNames = skeletonData.animations
                .filter { it.duration > 0.1f }
                .map { it.name }
                .toSet()

            // 待机候选：只从「会动」的动画里挑；若整包全是 0 秒动画才退回全部
            val idlePool = allAnimationNames.filter { it in animatedNames }
                .ifEmpty { allAnimationNames.toList() }
            // 待机候选的四级优先：
            //   1) 命中已知待机名（stand/normal/sit…）且形态完整；
            //   2) 命中已知待机名（形态可以差一点，但绝不能是死亡/受击）；
            //   3) 排除死亡/受击后的形态完整动画；
            //   4) 排除死亡/受击后的任意动画；
            //   5) 兜底：全部（极端资源里只有 dead 一条有名字时仍要能出图）。
            val knownIdles = idleAnimationNames.filter { it in idlePool }
            val safePool = idlePool.filter { it !in nonIdleAnimationNames }
            availableIdleNames = knownIdles.filter { it in fullBodyNames }
                .ifEmpty { knownIdles }
                .ifEmpty { safePool.filter { it in fullBodyNames } }
                .ifEmpty { safePool }
                .ifEmpty { idlePool }
                .ifEmpty { allAnimationNames.take(1) }
            // 排序：已知待机名的原始优先级（stand → stand2 → normal → sit …）最硬，
            // 之后才是形态完整度与时长 —— 否则 `dead` 会靠覆盖率反超。
            val durationOf = skeletonData.animations.associate { it.name to it.duration }
            val idlePriority = idleAnimationNames.withIndex().associate { it.value to it.index }
            idleCoverageOrder = availableIdleNames.sortedWith(
                compareBy<String> { idlePriority[it] ?: Int.MAX_VALUE }
                    .thenByDescending { coverage[it] ?: 0 }
                    .thenByDescending { durationOf[it] ?: 0f }
            )
            // 【取景精修】上面先用「所有 idle 名的并集」当缩略边界，`sit`/`sleep` 这类姿态
            // 会把包围盒撑得很大（实测 2B 并集高 829，而 `stand` 只有 ~600），
            // 结果模型被缩到很小、还因为并集重心偏下而整体偏右下。
            // 真正会循环播放的是 idleCoverageOrder.first()，用它重新测一次可见内容边界。
            run {
                val chosen = idleCoverageOrder.firstOrNull() ?: return@run
                val refined = measureContentBox(skeletonData, listOf(chosen), sampleCount = 12)
                if (refined != null) {
                    applyContentBox(refined)
                    Log.i(
                        TAG,
                        "取景边界改用待机动画 $chosen：offset=(" +
                            "${baseBoundsOffsetX}, ${baseBoundsOffsetY})，" +
                            "size=($baseBoundsW, $baseBoundsH)"
                    )
                }
            }

            availableDragNames = dragAnimationNames.filter { it in idlePool }
            // action 动画排除 idle 和 drag，且排除 0 秒占位（点了也不动）
            actionAnimationNames = allAnimationNames.filter {
                it !in idleAnimationNames && it !in dragAnimationNames &&
                    it !in nonIdleAnimationNames && it in animatedNames
            }
            Log.i(
                TAG,
                "Loaded Spine asset=$currentAssetName, all=${allAnimationNames.size} " +
                    "(animated=${animatedNames.size}), idle=$availableIdleNames, " +
                    "drag=$availableDragNames, action=$actionAnimationNames"
            )

            // 创建 AnimationState，设置默认混合过渡（0.2s 平滑切换）
            val stateData = AnimationStateData(skeletonData).apply {
                defaultMix = 0.2f
            }
            val newState = AnimationState(stateData).apply {
                // 默认播放随机 idle 动画（循环）
                val initialIdle = pickFullBodyIdle()
                setAnimation(0, initialIdle, true)
                Log.i(TAG, "Started idle animation: $initialIdle")
            }

            // 混合约定由图集显式 pma 声明决定（碧蓝资源都没有声明 → 直通 alpha）；
            // 分区边界已由 SpineAtlasLoader 做 RGBA 外扩，透明接缝不再出现。
            val premultiplied = loadedAtlas.premultipliedAlpha
            val newRenderer = SkeletonRenderer().apply {
                premultipliedAlpha = premultiplied
            }
            Log.i(TAG, "SkeletonRenderer.premultipliedAlpha=$premultiplied")
            val newBatch = PolygonSpriteBatch().apply {
                if (premultiplied) {
                    // 初始值（首帧 draw 会再设一次，保持一致避免首帧闪烁）
                    setBlendFunction(
                        com.badlogic.gdx.graphics.GL20.GL_ONE,
                        com.badlogic.gdx.graphics.GL20.GL_ONE_MINUS_SRC_ALPHA
                    )
                }
            }
            pendingBatch = newBatch
            // ── 原子替换：一次性装好整份资源快照 ──────────────────────────────────
            //
            // `InstalledAsset` 的 5 个字段都是必填参数，漏一个就编译不过 ——
            // 这是对「2026-12-16 只给局部变量赋值、字段漏更新」那个 bug 的结构性防御：
            // 那次没有编译错误、没有异常，日志照样打印「Loaded」，画面却只出残影。
            installed = InstalledAsset(
                atlas = newAtlas,
                skeleton = newSkeleton,
                state = newState,
                renderer = newRenderer,
                batch = newBatch
            )
            pendingAtlas = null
            pendingBatch = null
            layeredInstalled = null
            layeredActionEndNs = 0L
            // 旧资源到这里才释放（顺序反了会在加载期间露出空帧 → 闪）
            if (previous != null) {
                runCatching { previous.atlas.dispose() }
                runCatching { previous.batch.dispose() }
            }
            if (previousLayered != null) {
                runCatching { previousLayered.batch.dispose() }
                previousLayered.layers.forEach { runCatching { it.atlas.dispose() } }
            }
            loadFailed = false
            lastTimeNs = System.nanoTime()
            return true
        } catch (e: Exception) {
            // 新资源释放；旧资源快照与所有动画/取景/命中元数据一起回滚。
            pendingBatch?.let { runCatching { it.dispose() } }
            pendingAtlas?.let { runCatching { it.dispose() } }
            isPlayingAction = prevPlayingAction
            isDragging = prevDragging
            allAnimationNames = prevAllAnimations
            actionAnimationNames = prevActionAnimations
            idleCoverageOrder = prevIdleOrder
            availableIdleNames = prevIdleNames
            availableDragNames = prevDragNames
            baseBoundsW = prevBoundsW
            baseBoundsH = prevBoundsH
            baseBoundsOffsetX = prevOffsetX
            baseBoundsOffsetY = prevOffsetY
            regionAlpha = prevRegionAlpha
            hitTestReliable = prevHitReliable
            loadFailed = previous == null && previousLayered == null
            if (previous != null || previousLayered != null) {
                // 失败期间可能已把新宽高比上报给悬浮窗；恢复旧资源后把旧比例再发一次
                lastReportedAspect = 0f
                reportContentAspect()
                Log.e(TAG, "Failed to load Spine asset=$currentAssetName，已保留上一个资源", e)
            } else {
                Log.e(TAG, "Failed to load Spine asset=$currentAssetName", e)
            }
            return false
        }
    }

    // ───────────────────────────────────────────────────────────────────────────
    // 可见内容度量（替代 Skeleton.getBounds 的 AABB）
    // ───────────────────────────────────────────────────────────────────────────

    /** 把测量结果写入取景基准，并把内容宽高比上报给悬浮窗尺寸计算 */
    private fun applyContentBox(box: ContentBox) {
        baseBoundsOffsetX = box.left
        baseBoundsOffsetY = box.bottom
        baseBoundsW = box.width.coerceAtLeast(50f)
        baseBoundsH = box.height.coerceAtLeast(75f)
        hitTestReliable = true
        reportContentAspect()
    }

    /**
     * 采样一组动画，测量「可见内容」包围盒。
     *
     * 采样分两级，避免把运动轨迹算进取景框：
     * 1. **帧内**：逐 slot 取真实几何（见 [SpineContentProbe]），先筛掉特效/道具件
     *    （[FrameBoxSelector]），得到这一帧的角色框（身体 + 武器/舰装）；
     * 2. **帧间**：取面积中位数的那一帧当「典型姿态」（[representativeBox]），四周各留
     *    6% 余量。**不能**把各帧并起来当取景框——`char/2b_2` 的 `stand` 单帧 487×366，
     *    整段动画的包络却是 419×724 的骨架尺度（角色在动画里大幅位移），按包络定框
     *    会让小人常态只有 1/3 大小。
     *
     * @return null 表示没有任何可测量部件（调用方回退到骨骼 AABB）
     */
    private fun measureContentBox(
        skeletonData: SkeletonData,
        animNames: List<String>,
        sampleCount: Int = 10
    ): ContentBox? {
        val sampler = Skeleton(skeletonData)
        val alphaOf: (String?, String?) -> RegionAlpha = { name, path ->
            regionAlpha[name] ?: regionAlpha[path] ?: RegionAlpha.FULL
        }
        val namesOf = namesLookup(sampler)
        val frameBoxes = ArrayList<ContentBox>(sampleCount * animNames.size)
        // 跨帧 slot 并集只为诊断日志服务（默认关闭时不收集，零开销）
        val debugSlotBoxes = if (Log.isLoggable(TAG, Log.DEBUG)) LinkedHashMap<Int, ContentBox>() else null
        var legacyFrames = 0

        animNames.forEach { name ->
            val anim = skeletonData.animations.firstOrNull { it.name == name } ?: return@forEach
            val duration = anim.duration
            val frames = if (duration > 0f) sampleCount else 1
            for (i in 0 until frames) {
                val t = if (duration > 0f) duration * i / frames else 0f
                sampler.setToSetupPose()
                anim.apply(
                    sampler, 0f, t, false, null, 1f,
                    Animation.MixBlend.first, Animation.MixDirection.`in`
                )
                sampler.updateWorldTransform()
                val parts = SpineContentProbe.frameParts(sampler, alphaOf)
                if (parts.isEmpty()) continue
                val bodyBox = FrameBoxSelector.select(parts, namesOf)
                if (bodyBox == null) legacyFrames++
                val box = bodyBox ?: ContentBoxTrimmer.trim(parts) ?: continue
                frameBoxes += box
                debugSlotBoxes?.let { map ->
                    parts.forEach { part ->
                        map[part.slot] = map[part.slot]?.union(part.box) ?: part.box
                    }
                }
            }
        }
        if (frameBoxes.isEmpty()) return null

        if (debugSlotBoxes != null) {
            // 诊断用：`adb shell setprop log.tag.SpineSdView DEBUG` 后逐 slot 打印跨帧并集，
            // 用来定位「内容盒被离体道具/特效或运动轨迹撑大」的问题。
            val slots = sampler.slots
            debugSlotBoxes.entries.sortedByDescending { it.value.width * it.value.height }
                .forEach { (index, box) ->
                    val slot = if (index in 0 until slots.size) slots[index] else null
                    Log.d(
                        TAG,
                        "  slot[$index] ${slot?.data?.name}?${slot?.attachment?.name ?: "-"} " +
                            "a=${slot?.color?.a} union=(${box.left},${box.bottom},${box.right},${box.top}) " +
                            "size=${box.width}x${box.height}"
                    )
                }
            Log.d(
                TAG,
                "  measure frames=${frameBoxes.size} legacyFrames=$legacyFrames " +
                    "boxes=" + frameBoxes.joinToString("; ") {
                        "${it.width.toInt()}x${it.height.toInt()}"
                    }
            )
        }

        val trimmed = representativeBox(frameBoxes)
        // 合理性兜底：只在回退到旧的权重裁剪时才检查 —— 那时测出的框可能只剩下
        // 表情/局部特效，直接采用会把模型放大到异常尺寸。身体优先路径得到的框
        // 天然比骨骼 AABB（含离体特效）小，不能用同一个比例去卡。
        if (legacyFrames > 0 && legacyFrames * 2 >= frameBoxes.size) {
            val skeletonSpan = setupPoseSpan(skeletonData, sampler)
            val contentSpan = maxOf(trimmed.width, trimmed.height)
            if (skeletonSpan > 0f && contentSpan < skeletonSpan * MIN_CONTENT_SPAN_RATIO) {
                Log.w(
                    TAG,
                    "内容盒异常偏小（content=$contentSpan，skeleton=$skeletonSpan），回退骨骼 AABB"
                )
                return null
            }
        }
        return trimmed
    }

    /** slot 索引 → slot/attachment 名的查询闭包（分类器两个名字都会看） */
    private fun namesLookup(skeleton: Skeleton): (Int) -> PartNames = { index ->
        val slots = skeleton.slots
        if (index in 0 until slots.size) {
            val slot = slots[index]
            PartNames(slot.data.name, slot.attachment?.name)
        } else {
            PartNames(null, null)
        }
    }

    /**
     * 各帧框按边取分位：`keep` 越小越贴近"典型姿态"、越容易被极端帧裁到。
     *
     * 逐边独立取分位得到的框不一定是某一帧的真实轮廓，但作为取景框足够稳，
     * 而且保证了绝大多数帧能完整落在框内。
     */
    /**
     * 取「大部分姿态都装得下」的那一帧当典型姿态（面积 [keep] 分位），四周各留 [slack]。
     *
     * 用分位帧而不是并集，是因为碧蓝的 `stand` 里角色会大幅位移：`char/2b_2` 采样 12 帧
     * 得到 434×372 ~ 560×366 的常态、外加一帧 950×777 的"武器展开"极值；若按包络
     * （681×839 全 slot 并集）缩放，小人常态只有 1/3 大小。取 80% 分位 + 6% 余量，
     * 常态姿态完整可见，最极端的那一两帧溢出容器一点——游戏里 SD 也是这么裁的。
     */
    private fun representativeBox(frames: List<ContentBox>, keep: Float = 0.8f, slack: Float = 0.06f): ContentBox {
        if (frames.size <= 2) return frames.first()
        val sorted = frames.sortedBy { it.width * it.height }
        val index = ((sorted.size - 1) * keep).roundToInt().coerceIn(0, sorted.size - 1)
        val pick = sorted[index]
        val padX = pick.width * slack
        val padY = pick.height * slack
        return ContentBox(
            left = pick.left - padX,
            bottom = pick.bottom - padY,
            right = pick.right + padX,
            top = pick.top + padY
        )
    }

    /** setup pose 的骨骼 AABB 跨度（用于判断内容盒是否合理，只取较大边） */
    private fun setupPoseSpan(skeletonData: SkeletonData, sampler: Skeleton): Float {
        return runCatching {
            val offset = Vector2()
            val size = Vector2()
            val temp = FloatArray()
            sampler.setToSetupPose()
            sampler.updateWorldTransform()
            sampler.getBounds(offset, size, temp)
            maxOf(size.x, size.y)
        }.getOrDefault(0f)
    }

    /** 度量失败时回退到骨骼 AABB（旧行为），保证任何资源至少能渲染出来 */
    private fun fallbackToSkeletonBounds(skeletonData: SkeletonData, animNames: List<String>) {
        hitTestReliable = false
        val offset = Vector2()
        val size = Vector2()
        val temp = FloatArray()
        val sampler = Skeleton(skeletonData)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        animNames.forEach { name ->
            val anim = skeletonData.animations.firstOrNull { it.name == name } ?: return@forEach
            val duration = anim.duration
            val frames = if (duration > 0f) 10 else 1
            for (i in 0 until frames) {
                val t = if (duration > 0f) duration * i / frames else 0f
                sampler.setToSetupPose()
                anim.apply(
                    sampler, 0f, t, false, null, 1f,
                    Animation.MixBlend.first, Animation.MixDirection.`in`
                )
                sampler.updateWorldTransform()
                sampler.getBounds(offset, size, temp)
                if (size.x > 0f && size.y > 0f) {
                    if (offset.x < minX) minX = offset.x
                    if (offset.y < minY) minY = offset.y
                    if (offset.x + size.x > maxX) maxX = offset.x + size.x
                    if (offset.y + size.y > maxY) maxY = offset.y + size.y
                }
            }
        }
        if (minX > maxX || minY > maxY) {
            // 连 setup pose 都量不出来：给一个安全的最小盒，避免除零
            baseBoundsOffsetX = 0f
            baseBoundsOffsetY = 0f
            baseBoundsW = 50f
            baseBoundsH = 75f
        } else {
            baseBoundsOffsetX = minX
            baseBoundsOffsetY = minY
            baseBoundsW = (maxX - minX).coerceAtLeast(50f)
            baseBoundsH = (maxY - minY).coerceAtLeast(75f)
        }
        Log.w(
            TAG,
            "可见内容度量不可用，回退骨骼 AABB：offset=($baseBoundsOffsetX, $baseBoundsOffsetY)，" +
                "size=($baseBoundsW, $baseBoundsH)"
        )
        reportContentAspect()
    }

    /** 内容宽高比有实质变化时才上报，避免窗口反复 resize */
    private fun reportContentAspect() {
        if (baseBoundsW <= 0f || baseBoundsH <= 0f) return
        val aspect = baseBoundsW / baseBoundsH
        if (!aspect.isFinite() || aspect <= 0f) return
        if (lastReportedAspect > 0f && abs(aspect - lastReportedAspect) < 0.005f) return
        lastReportedAspect = aspect
        contentAspectListener(aspect)
    }

    /**
     * 触摸命中：view 坐标（左上原点，y 向下）→ 骨骼坐标，再用真实部件几何判断。
     *
     * 与窗口内透明区域的穿透配合：命中 false 时 OnTouchListener 返回 false，
     * 事件不会被 GLSurfaceView 消费。
     */
    fun isContentTouch(viewX: Float, viewY: Float): Boolean {
        val bounds = _boundsInViewport ?: return false
        if (baseBoundsW <= 0f || baseBoundsH <= 0f) return false
        // 包围盒粗筛（先排除绝大多数明显在外的点，避免每次构造顶点数组）
        if (viewX < bounds.left || viewX > bounds.right ||
            viewY < bounds.top || viewY > bounds.bottom
        ) {
            return false
        }
        // 度量不可用（贴图解码失败）时只做包围盒判断，保证小人仍然可点击
        if (!hitTestReliable) return true
        val skel = skeleton ?: return true
        val scale = skel.scaleX
        if (!scale.isFinite() || scale <= 0f) return true
        // 【坐标系】[SpineHitTest] 内部用 computeWorldVertices 取顶点，得到的是
        // 「世界坐标」：已经包含 skel.scaleX/Y 与 skel.x/y 平移，原点在左下（GL 投影空间）。
        // 因此必须把 view 坐标（原点左上、y 向下）换算到同一空间再比较。
        // 历史 bug：这里曾把 view 点反算成「骨骼局部坐标」再传进去，两套坐标系混用，
        // 命中恒为 false → ACTION_DOWN 永远不被消费 → 悬浮窗内既点不中也拖不动。
        val vh = viewHeight.takeIf { it > 0 } ?: viewSizeProvider().second
        val worldX = viewX
        val worldY = vh - viewY
        val alphaOf: (String?, String?) -> RegionAlpha = { name, path ->
            regionAlpha[name] ?: regionAlpha[path] ?: RegionAlpha.FULL
        }
        return SpineHitTest.hit(skel, worldX, worldY, alphaOf)
    }


    /**
     * 热重载 Spine 资源（切换皮肤时调用，在 GL 线程执行）。
     *
     * 与 [onSurfaceCreated] + 重建 GLSurfaceView 的方案相比，热重载复用现有
     * GLSurfaceView / EGL context / GL 线程，仅重新加载 Spine 三件套资源：
     * - dispose 旧 TextureAtlas（释放 GL 纹理）和 PolygonSpriteBatch（释放 GPU 缓冲区）
     * - 用新路径重新加载 .skel + .atlas + .png
     * - 重新采样 idle 边界、分类动画、创建 AnimationState
     *
     * 优势：无需重建 EGL context（耗时 ~100ms），仅资源加载（~20ms），皮肤切换几乎无延迟。
     */
    fun reloadAsset(
        newDirPath: String,
        newAssetName: String,
        newExtraLayerDirs: List<String> = currentExtraLayerDirs
    ) {
        if (newDirPath == currentDirPath && newAssetName == currentAssetName &&
            newExtraLayerDirs == currentExtraLayerDirs
        ) return
        val oldDirPath = currentDirPath
        val oldAssetName = currentAssetName
        val oldExtraLayerDirs = currentExtraLayerDirs
        currentDirPath = newDirPath
        currentAssetName = newAssetName
        currentExtraLayerDirs = newExtraLayerDirs
        loadFailed = false
        if (!loadAsset()) {
            // 失败回滚时把路径也还原，避免「旧资源还画着，current 却指向加载失败的新资源」，
            // 也保证再次切回/重试同一资源不会被 reloadAsset 的 same-path 早退吞掉。
            currentDirPath = oldDirPath
            currentAssetName = oldAssetName
            currentExtraLayerDirs = oldExtraLayerDirs
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // 1. 初始化 libgdx 静态桥接（GLES20 在 GLSurfaceView 创建 GLContext 后才可用）
        if (Gdx.gl == null) {
            val gl20 = AndroidGL20()
            Gdx.gl = gl20
            Gdx.gl20 = gl20
        }
        if (Gdx.files == null) {
            val ctxWrapper = appContext as? ContextWrapper
            if (ctxWrapper != null) {
                Gdx.files = DefaultAndroidFiles(appContext.assets, ctxWrapper, false)
            } else {
                Log.w(TAG, "appContext is not a ContextWrapper, Gdx.files not initialized")
            }
        }

        // 2. 加载 libgdx native 库
        GdxNativesLoader.load()

        // 3. 初始化 Gdx.graphics stub
        if (Gdx.graphics == null) {
            val density = appContext.resources.displayMetrics.density
            stubGraphics = StubGraphics(density).also { Gdx.graphics = it }
            Log.i(TAG, "Injected StubGraphics into Gdx.graphics (density=$density)")
        } else {
            Log.i(TAG, "Gdx.graphics already set, reusing existing instance")
        }

        // 4. 初始化 Gdx.app stub
        if (Gdx.app == null) {
            Gdx.app = StubApplication()
            Log.i(TAG, "Injected StubApplication into Gdx.app")
        }

        // 5. 加载 Spine 三件套资源（抽取到 loadAsset，支持热重载复用）
        loadAsset()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
        stubGraphics?.setSize(width, height)
        Gdx.gl.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (loadFailed) return
        val layered = layeredInstalled
        if (layered != null) {
            drawLayered(layered)
            return
        }
        val skel = skeleton ?: return
        val state = animState ?: return
        val rend = renderer ?: return
        val b = batch ?: return

        // 【时序竞态修复】实时读取 GLSurfaceView 的 width/height（UI 线程最新值），
        // 绕过 onSurfaceChanged 的异步延迟。requiredSize 变化后 GLSurfaceView layout
        // 立即更新 width/height，但 onSurfaceChanged 在 GL 线程异步触发，期间若用旧的
        // viewWidth/viewHeight 计算骨骼位置会导致放大时小人偏左上角。
        // 回退：首次渲染前 layout 未完成，viewSizeProvider 返回 (0,0)，用 onSurfaceChanged 缓存值。
        val (liveW, liveH) = viewSizeProvider()
        val vw = if (liveW > 0) liveW else viewWidth
        val vh = if (liveH > 0) liveH else viewHeight
        if (vw == 0 || vh == 0) return

        // view 尺寸变化时同步更新 viewport 和缓存（应对 onSurfaceChanged 未及时触发的场景）
        if (vw != viewWidth || vh != viewHeight) {
            viewWidth = vw
            viewHeight = vh
            stubGraphics?.setSize(vw, vh)
            Gdx.gl.glViewport(0, 0, vw, vh)
        }

        val now = System.nanoTime()
        val delta = if (lastTimeNs > 0) ((now - lastTimeNs) / 1_000_000_000f).coerceAtMost(0.1f) else 0.016f
        lastTimeNs = now
        stubGraphics?.updateDeltaTime(delta)
        stubGraphics?.nextFrame()

        // 自适应缩放：把「可见内容」贴边铺满视口（CONTENT_FIT_FILL），再叠加用户倍率与查看器缩放
        val userScale = scaleProvider().coerceIn(SECRETARY_SD_SCALE_MIN, SECRETARY_SD_SCALE_MAX)
        val viewerZoom = zoomProvider().coerceIn(MIN_ZOOM, MAX_ZOOM)
        val (panX, panY) = panProvider()
        val scale = (min(vw / baseBoundsW, vh / baseBoundsH) * CONTENT_FIT_FILL) *
            userScale * viewerZoom

        // 投影矩阵：左下(0,0) - 右上，Y 轴朝上
        b.projectionMatrix.setToOrtho2D(0f, 0f, vw.toFloat(), vh.toFloat())

        // 骨骼定位：边界框中心对齐到 view 中心
        // skel 的 (x, y) 是根骨骼世界坐标，getBounds 返回的 offset 是边界左下角相对于根骨骼的偏移
        // 要让边界水平居中：skel.x = viewW/2 - (offsetX + boundsW/2) * scale
        // 要让边界垂直居中：skel.y = viewH/2 - (offsetY + boundsH/2) * scale
        //
        // 配合外层 SecretaryChibiOverlay 的 offset 居中放置（renderOffset = (baseSize - renderSize)/2），
        // GLSurfaceView 中心 = 外层 Box 中心 = 小人中心，缩放时位置不移动。
        // 实时读取 vw/vh 确保缩放瞬间骨骼位置立即正确，不会因 onSurfaceChanged 延迟而偏移。
        skel.scaleX = scale
        skel.scaleY = scale
        skel.x = vw / 2f - (baseBoundsOffsetX + baseBoundsW / 2f) * scale + panX
        skel.y = vh / 2f - (baseBoundsOffsetY + baseBoundsH / 2f) * scale + panY

        // Spine 3.8 的 Skeleton.x/y/scale 在 updateWorldTransform 时写入根骨骼世界变换；
        // 必须先设置缩放/位置再 apply/update，否则拖动、缩放和首帧都慢一拍。
        state.update(delta)
        state.apply(skel)
        skel.updateWorldTransform()

        // 更新骨骼边界框在 view 坐标系中的位置（Android 坐标系，原点左上、Y 朝下），
        // 供 OnTouchListener 判断触摸点是否落在角色实际范围内（触摸穿透透明区域）。
        //
        // 骨骼边界框居中在 view 中心（上方 skel.x/skel.y 计算保证），因此：
        //   left = (vw - baseBoundsW * scale) / 2
        //   top  = (vh - baseBoundsH * scale) / 2
        // baseBoundsOffsetX/Y 在居中计算中被消去，只剩 baseBoundsW/H × scale。
        //
        // 注意：baseBounds 是 idle 动画的可见内容边界，action 动画时肢体可能略超出此范围，
        // 但触摸判断只在 ACTION_DOWN（idle 状态）执行，所以用 idle bounds 是精确的；
        // 真正决定命中与否的是 [isContentTouch] 里的逐部件几何判定，这里只是粗筛。
        val renderedBoundsW = baseBoundsW * scale
        val renderedBoundsH = baseBoundsH * scale
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastFrameDebugMs > 1000L) {
                lastFrameDebugMs = nowMs
                val alphaOf: (String?, String?) -> RegionAlpha = { name, path ->
                    regionAlpha[name] ?: regionAlpha[path] ?: RegionAlpha.FULL
                }
                val liveParts = SpineContentProbe.frameParts(skel, alphaOf)
                val liveBox = ContentBox.of(liveParts.map { it.box })
                Log.d(
                    TAG,
                    "frame vw=$vw vh=$vh boxOffset=($baseBoundsOffsetX,$baseBoundsOffsetY) " +
                        "box=${baseBoundsW}x$baseBoundsH scale=$scale " +
                        "rendered=${renderedBoundsW}x$renderedBoundsH " +
                        "liveBox=(${liveBox?.left},${liveBox?.bottom},${liveBox?.right},${liveBox?.top}) " +
                        "liveSize=${liveBox?.width}x${liveBox?.height} parts=${liveParts.size} " +
                        "relScale=${scaleProvider()} viewport=$viewWidth x$viewHeight"
                )
            }
        }
        val boundsLeft = (vw - renderedBoundsW) / 2f + panX
        val boundsTop = (vh - renderedBoundsH) / 2f - panY
        _boundsInViewport = RectF(
            boundsLeft,
            boundsTop,
            boundsLeft + renderedBoundsW,
            boundsTop + renderedBoundsH
        )

        // 内容不透明度（退场淡出）：写进 Skeleton.color.a，由 SkeletonRenderer 乘进每个顶点的
        // alpha。每帧重设，避免被 AnimationState.apply 或实例复用的其他路径残留旧值。
        val contentAlpha = alphaProvider().coerceIn(0f, 1f)
        skel.color.a = contentAlpha

        // 清屏 + 绘制
        Gdx.gl.glClearColor(0f, 0f, 0f, 0f)
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT)

        // 已完全透明：不再提交 draw call。退场动画最后一段的 GPU 开销归零，
        // 同时 Surface 保持「清空后的全透明」，不会残留上一帧模型。
        if (contentAlpha <= 0.004f) return

        b.begin()
        rend.draw(b, skel)
        b.end()
    }

    /** 多图层绘制：背景/中景/人物按同一条时间轴推进，一层绘制失败不影响其它层。 */
    private fun drawLayered(layered: LayeredInstalled) {
        val (liveW, liveH) = viewSizeProvider()
        val vw = if (liveW > 0) liveW else viewWidth
        val vh = if (liveH > 0) liveH else viewHeight
        if (vw == 0 || vh == 0) return
        if (vw != viewWidth || vh != viewHeight) {
            viewWidth = vw
            viewHeight = vh
            stubGraphics?.setSize(vw, vh)
            Gdx.gl.glViewport(0, 0, vw, vh)
        }
        val now = System.nanoTime()
        val delta = if (lastTimeNs > 0) ((now - lastTimeNs) / 1_000_000_000f).coerceAtMost(0.1f) else 0.016f
        lastTimeNs = now
        stubGraphics?.updateDeltaTime(delta)
        stubGraphics?.nextFrame()
        if (isPlayingAction && layeredActionEndNs > 0L && now >= layeredActionEndNs) {
            isPlayingAction = false
            layeredActionEndNs = 0L
        }

        val userScale = scaleProvider().coerceIn(SECRETARY_SD_SCALE_MIN, SECRETARY_SD_SCALE_MAX)
        val viewerZoom = zoomProvider().coerceIn(MIN_ZOOM, MAX_ZOOM)
        val scale = (min(vw / baseBoundsW, vh / baseBoundsH) * CONTENT_FIT_FILL) * userScale * viewerZoom
        val (panX, panY) = panProvider()
        val b = layered.batch
        b.projectionMatrix.setToOrtho2D(0f, 0f, vw.toFloat(), vh.toFloat())

        val contentAlpha = alphaProvider().coerceIn(0f, 1f)
        val renderedW = baseBoundsW * scale
        val renderedH = baseBoundsH * scale
        val boundsLeft = (vw - renderedW) / 2f + panX
        val boundsTop = (vh - renderedH) / 2f - panY
        _boundsInViewport = RectF(boundsLeft, boundsTop, boundsLeft + renderedW, boundsTop + renderedH)

        Gdx.gl.glClearColor(0f, 0f, 0f, 0f)
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT)
        if (contentAlpha <= 0.004f) return

        b.begin()
        for (layer in layered.layers) {
            val skel = layer.skeleton
            skel.scaleX = scale
            skel.scaleY = scale
            skel.x = vw / 2f - (baseBoundsOffsetX + baseBoundsW / 2f) * scale + panX
            skel.y = vh / 2f - (baseBoundsOffsetY + baseBoundsH / 2f) * scale + panY
            layer.state.update(delta)
            layer.state.apply(layer.skeleton)
            layer.skeleton.updateWorldTransform()
            skel.color.a = contentAlpha
            layered.renderer.premultipliedAlpha = layer.premultipliedAlpha
            layered.renderer.draw(b, skel)
        }
        b.end()
    }

    /**
     * 选一条「形态完整」的待机动画。
     *
     * 碧蓝部分皮肤的某些动画会关闭大量 slot（`aersasi` 的 normal 比动作 1~8 少 21 个
     * attachment），随机挑到它就会表现为「部位缺失」。这里只在覆盖率最高的那批里取，
     * 稳定优先，不再随机到缺部位的动画。
     */
    private fun pickFullBodyIdle(): String {
        idleCoverageOrder.firstOrNull()?.let { return it }
        return availableIdleNames.firstOrNull() ?: allAnimationNames.firstOrNull() ?: ""
    }

    /**
     * 随机触发一个 action 动画（GL 线程调用）。
     *
     * 如果当前正在播放 action 或 drag 则忽略（防止重叠）。
     * action 播放完毕后自动回到随机 idle 循环（通过 addAnimation 排队）。
     */
    /**
     * 随机触发一个 action 动画（GL 线程调用）。
     *
     * 如果当前正在播放 action 或 drag 则忽略（防止重叠）。
     * action 播放完毕后自动回到 idle 循环（通过 addAnimation 排队）。
     *
     * 【健壮性】`complete` 事件依赖动画真的播完才会触发。若某条 action 的轨道被
     * `interrupt`（例如用户马上又拖拽/切皮肤），`isPlayingAction` 会永久停留在
     * true，之后点击全部失效——表现为「动态皮肤点不动 / 卡在某个姿势」。
     * 这里改为：同时监听 `complete` 与 `end`，并且在排下一轮前用
     * 「当前 track 是否还有 action」做兜底判断，不再单靠一个布尔量。
     */
    fun triggerRandomAction() {
        if (isPlayingAction || isDragging) return
        val layered = layeredInstalled
        if (layered != null) {
            if (actionAnimationNames.isEmpty()) return
            val actionName = actionAnimationNames.random()
            var maxDuration = 0f
            var applied = false
            for (layer in layered.layers) {
                val animation = layer.data.animations.firstOrNull { it.name == actionName } ?: continue
                layer.state.setAnimation(0, actionName, false)
                layer.idle?.let { layer.state.addAnimation(0, it, true, 0f) }
                if (animation.duration > maxDuration) maxDuration = animation.duration
                applied = true
            }
            if (!applied) return
            isPlayingAction = true
            layeredActionEndNs = System.nanoTime() + (maxDuration * 1_000_000_000f).toLong() + 150_000_000L
            Log.i(TAG, "Layered action: $actionName (${layered.layers.size} layers, ${maxDuration}s)")
            return
        }
        val state = animState ?: return
        if (actionAnimationNames.isEmpty()) return

        val actionName = actionAnimationNames.random()
        val idleName = pickFullBodyIdle()

        // 播放 action 一次（不循环），完成后自动回到 idle 循环
        val entry = state.setAnimation(0, actionName, false)
        state.addAnimation(0, idleName, true, 0f)
        isPlayingAction = true
        Log.i(TAG, "Trigger action: $actionName → return to idle: $idleName")

        // 监听 action 完成，重置标志位（complete 与 end 都要覆盖）
        state.addListener(object : AnimationState.AnimationStateListener {
            override fun start(entry: AnimationState.TrackEntry?) {}
            override fun interrupt(entry: AnimationState.TrackEntry?) {
                // 被别的动画抢占：立即解锁，避免永久卡住
                isPlayingAction = false
                state.removeListener(this)
            }

            override fun end(entry: AnimationState.TrackEntry?) {
                isPlayingAction = false
                state.removeListener(this)
            }

            override fun dispose(entry: AnimationState.TrackEntry?) {}
            override fun event(entry: AnimationState.TrackEntry?, event: com.esotericsoftware.spine.Event?) {}

            override fun complete(entry: AnimationState.TrackEntry?) {
                // action 动画播放完成，回到 idle
                isPlayingAction = false
                state.removeListener(this)
            }
        })
        // 兜底：极短动画（<0.05s）可能在同一帧内就被 complete，
        // 若事件因实现差异没来，这里保证下一帧不会永久锁定。
        if (entry != null && entry.animation.duration <= 0.05f) {
            isPlayingAction = false
        }
    }

    /**
     * 触发拖拽动画（GL 线程调用）。
     *
     * 长按 SD 小人时调用，循环播放 "tuozhuai" / "drag" 等拖拽动画。
     * 如果 Spine 资源中不包含拖拽动画，则保持当前 idle 不变（视觉上小人仍可拖动，只是没有特殊动画），
     * 且不设置 isDragging 标志，避免 returnToIdle 误重置 idle 动画导致视觉闪烁。
     */
    fun triggerDragAnimation() {
        if (isDragging) return
        val layered = layeredInstalled
        if (layered != null) {
            if (availableDragNames.isEmpty()) return
            val dragName = availableDragNames.first()
            var applied = false
            for (layer in layered.layers) {
                if (layer.data.animations.none { it.name == dragName }) continue
                layer.state.setAnimation(0, dragName, true)
                applied = true
            }
            if (!applied) return
            isDragging = true
            isPlayingAction = false
            layeredActionEndNs = 0L
            Log.i(TAG, "Layered drag animation: $dragName (looping)")
            return
        }
        val state = animState ?: return
        if (availableDragNames.isEmpty()) {
            Log.i(TAG, "No drag animation available (tuozhuai/drag/move), keeping current animation")
            // 不设置 isDragging，避免 returnToIdle 误重置 idle 动画
            return
        }

        val dragName = availableDragNames.first()
        state.setAnimation(0, dragName, true)  // 循环播放拖拽动画
        isDragging = true
        isPlayingAction = false
        Log.i(TAG, "Trigger drag animation: $dragName (looping)")
    }

    /**
     * 回到 idle 动画（GL 线程调用）。
     *
     * 拖拽结束后调用，随机选一个 idle 动画循环播放。
     * 仅在 isDragging=true 时执行，避免非拖动场景误调用导致 idle 动画重启。
     */
    fun returnToIdle() {
        if (!isDragging) return  // 非拖动状态不处理，避免误重置 idle
        val layered = layeredInstalled
        if (layered != null) {
            for (layer in layered.layers) {
                layer.idle?.let { layer.state.setAnimation(0, it, true) }
            }
            isDragging = false
            isPlayingAction = false
            layeredActionEndNs = 0L
            return
        }
        val state = animState ?: return
        if (availableIdleNames.isEmpty()) {
            isDragging = false
            return
        }

        val idleName = pickFullBodyIdle()
        state.setAnimation(0, idleName, true)  // 循环播放 idle
        isDragging = false
        isPlayingAction = false
        Log.i(TAG, "Return to idle: $idleName")
    }
}

/**
 * libgdx [com.badlogic.gdx.Graphics] 的最小 stub 实现。
 *
 * 本项目用裸 [GLSurfaceView] 渲染 Spine，没有走 [com.badlogic.gdx.backends.android.AndroidApplication]
 * 生命周期，因此 libgdx 不会自动注入 [Gdx.graphics]。而 libgdx 的 GLTexture 在加载纹理时会调
 * `Gdx.graphics.supportsExtension("GL_EXT_texture_filter_anisotropic")` 判断是否支持各向异性过滤，
 * 若 Gdx.graphics 为 null 则抛 NPE 闪退。
 *
 * 这里只提供 libgdx 内部（TextureAtlas / Texture / PolygonSpriteBatch）会用到的最小实现：
 * - [supportsExtension] 返回 false（禁用各向异性过滤，对 SD 小人渲染无影响）
 * - [getGL20] / [setGL20] 代理到 [Gdx.gl]
 * - [getWidth] / [getHeight] / [getBackBufferWidth] / [getBackBufferHeight] 由 [setSize] 更新
 * - 其余方法返回合理默认值（0 / false / null / 空数组），不被 libgdx 内部调用
 *
 * 如果未来 libgdx 内部调用更多 Graphics 方法导致崩溃，在此补全对应实现即可。
 */
internal class StubGraphics(private val density: Float) : AbstractGraphics() {
    @Volatile private var viewW: Int = 1
    @Volatile private var viewH: Int = 1

    private var frameId: Long = 0
    private var deltaTime: Float = 0.016f
    private val glVersion = GLVersion(
        com.badlogic.gdx.Application.ApplicationType.Android,
        "OpenGL ES 2.0", "", ""
    )

    fun setSize(w: Int, h: Int) {
        viewW = if (w > 0) w else 1
        viewH = if (h > 0) h else 1
    }

    fun updateDeltaTime(dt: Float) { deltaTime = dt }
    fun nextFrame() { frameId++ }

    // --- libgdx 内部关键方法 ---
    override fun supportsExtension(extension: String?): Boolean = false
    override fun getGL20(): GL20? = Gdx.gl
    override fun setGL20(gl20: GL20?) { Gdx.gl = gl20; Gdx.gl20 = gl20 }
    override fun getWidth(): Int = viewW
    override fun getHeight(): Int = viewH
    override fun getBackBufferWidth(): Int = viewW
    override fun getBackBufferHeight(): Int = viewH
    override fun getSafeInsetLeft(): Int = 0
    override fun getSafeInsetTop(): Int = 0
    override fun getSafeInsetBottom(): Int = 0
    override fun getSafeInsetRight(): Int = 0
    override fun getFrameId(): Long = frameId
    override fun getDeltaTime(): Float = deltaTime
    override fun getFramesPerSecond(): Int = 60
    override fun getType(): com.badlogic.gdx.Graphics.GraphicsType =
        com.badlogic.gdx.Graphics.GraphicsType.AndroidGL
    override fun getGLVersion(): GLVersion = glVersion
    override fun getPpiX(): Float = 160f * density
    override fun getPpiY(): Float = 160f * density
    override fun getPpcX(): Float = 160f * density / 2.54f
    override fun getPpcY(): Float = 160f * density / 2.54f

    // --- 其余方法返回合理默认值，libgdx 内部不会调用 ---
    override fun isGL30Available(): Boolean = false
    override fun isGL31Available(): Boolean = false
    override fun isGL32Available(): Boolean = false
    override fun getGL30() = null as com.badlogic.gdx.graphics.GL30?
    override fun getGL31() = null as com.badlogic.gdx.graphics.GL31?
    override fun getGL32() = null as com.badlogic.gdx.graphics.GL32?
    override fun setGL30(gl: com.badlogic.gdx.graphics.GL30?) {}
    override fun setGL31(gl: com.badlogic.gdx.graphics.GL31?) {}
    override fun setGL32(gl: com.badlogic.gdx.graphics.GL32?) {}
    override fun supportsDisplayModeChange(): Boolean = false
    override fun getPrimaryMonitor() = null as com.badlogic.gdx.Graphics.Monitor?
    override fun getMonitor() = null as com.badlogic.gdx.Graphics.Monitor?
    override fun getMonitors(): Array<com.badlogic.gdx.Graphics.Monitor> = emptyArray()
    override fun getDisplayModes(): Array<com.badlogic.gdx.Graphics.DisplayMode> = emptyArray()
    override fun getDisplayModes(monitor: com.badlogic.gdx.Graphics.Monitor?): Array<com.badlogic.gdx.Graphics.DisplayMode> = emptyArray()
    override fun getDisplayMode() = null as com.badlogic.gdx.Graphics.DisplayMode?
    override fun getDisplayMode(monitor: com.badlogic.gdx.Graphics.Monitor?) = null as com.badlogic.gdx.Graphics.DisplayMode?
    override fun setFullscreenMode(mode: com.badlogic.gdx.Graphics.DisplayMode?): Boolean = false
    override fun setWindowedMode(width: Int, height: Int): Boolean = false
    override fun setTitle(title: String?) {}
    override fun setUndecorated(undecorated: Boolean) {}
    override fun setResizable(resizable: Boolean) {}
    override fun setVSync(vsync: Boolean) {}
    override fun setForegroundFPS(fps: Int) {}
    override fun getBufferFormat() = com.badlogic.gdx.Graphics.BufferFormat(8, 8, 8, 8, 0, 0, 0, false)
    override fun setContinuousRendering(isContinuous: Boolean) {}
    override fun isContinuousRendering(): Boolean = true
    override fun requestRendering() {}
    override fun isFullscreen(): Boolean = false
    override fun newCursor(pixmap: com.badlogic.gdx.graphics.Pixmap?, xHotspot: Int, yHotspot: Int) = null as com.badlogic.gdx.graphics.Cursor?
    override fun setCursor(cursor: com.badlogic.gdx.graphics.Cursor?) {}
    override fun setSystemCursor(systemCursor: com.badlogic.gdx.graphics.Cursor.SystemCursor?) {}
}

/**
 * libgdx [com.badlogic.gdx.Application] 的最小 stub 实现。
 *
 * 本项目用裸 [GLSurfaceView] 渲染 Spine，没有走 [com.badlogic.gdx.backends.android.AndroidApplication]
 * 生命周期，因此 libgdx 不会自动注入 [Gdx.app]。而 libgdx 的
 * [com.badlogic.gdx.graphics.glutils.ShaderProgram.addManagedShader] 用 `Gdx.app` 作为
 * [com.badlogic.gdx.utils.ObjectMap] 的 key 来区分不同 Application 实例的 shader 资源，
 * `Gdx.app` 为 null 时 `ObjectMap.get(null)` 抛 `IllegalArgumentException: key cannot be null`，
 * 导致 `PolygonSpriteBatch` 创建默认 Shader 时闪退。
 *
 * 这里只提供 libgdx 内部会用到的最小实现：
 * - [getGraphics] / [getFiles] / [getGL20] 代理到 [Gdx] 已注入的字段
 * - [log] / [error] / [debug] 转发到 [android.util.Log]
 * - [getType] 返回 [com.badlogic.gdx.Application.ApplicationType.Android]
 * - [getJavaHeap] / [getNativeHeap] 返回 [Runtime] 内存使用
 * - [postRunnable] 直接同步执行（GL 线程已就绪，无需排队）
 * - 其余方法返回合理默认值，libgdx 内部不会调用
 */
internal class StubApplication : com.badlogic.gdx.Application {
    private val lifecycleListeners = java.util.Collections.synchronizedList(mutableListOf<com.badlogic.gdx.LifecycleListener>())

    override fun getGraphics(): com.badlogic.gdx.Graphics = Gdx.graphics
        ?: throw IllegalStateException("Gdx.graphics not initialized")
    override fun getAudio(): com.badlogic.gdx.Audio = throw UnsupportedOperationException("Audio not supported in Spine SD view")
    override fun getInput(): com.badlogic.gdx.Input = throw UnsupportedOperationException("Input not supported in Spine SD view")
    override fun getFiles(): com.badlogic.gdx.Files = Gdx.files
        ?: throw IllegalStateException("Gdx.files not initialized")
    override fun getNet(): com.badlogic.gdx.Net = throw UnsupportedOperationException("Net not supported in Spine SD view")
    override fun getApplicationListener(): com.badlogic.gdx.ApplicationListener? = null

    override fun log(tag: String?, message: String?) { Log.i(tag ?: TAG, message ?: "") }
    override fun log(tag: String?, message: String?, throwable: Throwable?) { Log.i(tag ?: TAG, message ?: "", throwable) }
    override fun error(tag: String?, message: String?) { Log.e(tag ?: TAG, message ?: "") }
    override fun error(tag: String?, message: String?, throwable: Throwable?) { Log.e(tag ?: TAG, message ?: "", throwable) }
    override fun debug(tag: String?, message: String?) { Log.d(tag ?: TAG, message ?: "") }
    override fun debug(tag: String?, message: String?, throwable: Throwable?) { Log.d(tag ?: TAG, message ?: "", throwable) }

    override fun setLogLevel(level: Int) {}
    override fun getLogLevel(): Int = com.badlogic.gdx.Application.LOG_INFO
    override fun setApplicationLogger(logger: com.badlogic.gdx.ApplicationLogger?) {}
    override fun getApplicationLogger(): com.badlogic.gdx.ApplicationLogger? = null

    override fun getType(): com.badlogic.gdx.Application.ApplicationType =
        com.badlogic.gdx.Application.ApplicationType.Android
    override fun getVersion(): Int = 0

    override fun getJavaHeap(): Long = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
    override fun getNativeHeap(): Long = getJavaHeap()

    override fun getPreferences(name: String?): com.badlogic.gdx.Preferences = throw UnsupportedOperationException("Preferences not supported in Spine SD view")
    override fun getClipboard(): com.badlogic.gdx.utils.Clipboard = throw UnsupportedOperationException("Clipboard not supported in Spine SD view")

    override fun postRunnable(runnable: java.lang.Runnable?) {
        // GL 线程已就绪，直接同步执行
        runnable?.run()
    }

    override fun exit() {}

    override fun addLifecycleListener(listener: com.badlogic.gdx.LifecycleListener?) {
        listener?.let { lifecycleListeners.add(it) }
    }

    override fun removeLifecycleListener(listener: com.badlogic.gdx.LifecycleListener?) {
        listener?.let { lifecycleListeners.remove(it) }
    }
}
