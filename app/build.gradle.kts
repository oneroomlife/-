import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * 发布签名：从 keystore.properties（已 gitignore）读取，缺失时回退到环境变量。
 * 密钥库 D:/Android/1 为 PKCS12，alias key0。
 */
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun signingProp(key: String, fallback: String?): String? =
    keystoreProps.getProperty(key) ?: System.getenv(key) ?: fallback

/**
 * 由 versionName 推导 versionCode（唯一事实来源 = versionName）。
 *
 * 为什么不手写常量：此前 `versionCode = 1` 恒定不变，`versionName` 却一路走到 3.0.1，
 * 导致 ① 无法用 versionCode 做灰度/回滚判定；② 应用商店/部分 ROM 的包管理器会拒绝
 * 或误判升级；③ 崩溃与埋点里拿不到"到底是第几个包"。
 *
 * 编码规则（十进制，肉眼可读）：
 *   major * 1_000_000 + minor * 10_000 + patch * 100
 *   3.0.1  -> 3_000_100
 *   3.1.0  -> 3_010_000
 *   3.1.12 -> 3_011_200
 * 末两位留给"同版本热修"（例如 3.0.1 的第二个包可手改为 3_000_101）。
 */
fun versionCodeOf(versionName: String): Int {
    val numeric = versionName.trim().substringBefore('-').substringBefore('+')
    val parts = numeric.split('.').map { it.toIntOrNull() ?: 0 }
    val major = parts.getOrElse(0) { 0 }
    val minor = parts.getOrElse(1) { 0 }
    val patch = parts.getOrElse(2) { 0 }
    require(major in 0..2000) { "versionName 主版本号越界: $versionName" }
    require(minor in 0..99 && patch in 0..99) { "versionName 次/修订号需 ≤ 99: $versionName" }
    return major * 1_000_000 + minor * 10_000 + patch * 100
}

val appVersionName = "3.1.0"
val appVersionCode = versionCodeOf(appVersionName)

android {
    namespace = "com.azurlane.blyy"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.azurlane.blyy"
        minSdk = 24
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // 凭据齐全才创建簓名：CI（无 keystore.properties/环境变量）不注册 signingConfig，
    // release 走 AGP 默认未签名路径（产出 *-unsigned.apk），构建不再红
    val hasSigningCredentials = signingProp("storePassword", null) != null &&
        signingProp("keyPassword", null) != null

    signingConfigs {
        if (hasSigningCredentials) {
            create("release") {
                // 绝对路径直接用；keystore.properties 里统一写正斜杠
                storeFile = rootProject.file(signingProp("storeFile", "D:/Android/1")!!)
                storePassword = signingProp("storePassword", null)
                keyAlias = signingProp("keyAlias", "key0")
                keyPassword = signingProp("keyPassword", null)
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            if (hasSigningCredentials) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    //noinspection WrongGradleMethod
    kotlin {
        jvmToolchain(17)
    }

    compileOptions {
        // java.time（生日日历/小组件）在 minSdk 24 < API 26 的设备上需要脱糖到字节码
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
        // Shizuku UserService 需要 AIDL 生成 IInterface.Stub
        aidl = true
    }

    lint {
        baseline = file("lint-baseline.xml")
    }

    testOptions {
        unitTests {
            // android.util.Log 等 android.jar stub 方法在本机单元测试中返回默认值
            // 而非抛 "not mocked" 异常——VoiceViewModel 装配回调里有调试 Log
            isReturnDefaultValues = true
        }
    }

    // 把 extractGdxNatives 任务生成的 libgdx.so 目录加入 jniLibs 源集，
    // AGP 会把这里的 .so 打入 APK 的 lib/<abi>/ 下。
    // ⚠️ AGP 9.x 默认禁止在 srcDir() 中传 Provider，已在 gradle.properties 中
    // 设置 android.sourceset.disallowProvider=false 重新启用。
    sourceSets {
        getByName("main") {
            jniLibs.srcDir(layout.buildDirectory.dir("generated/gdxNatives"))
        }
    }
}

/**
 * 从 gdx-platform:natives-* classifier JAR 中提取 libgdx.so 到 generated jniLibs/<abi>/。
 *
 * 原因：gdx-platform JAR 的 .so 在 jar 根目录（非 jni/<abi>/ 结构），AGP 不会自动
 * 从 JAR 依赖提取 .so 到 APK 的 lib/ 下。而 SharedLibraryLoader 在 Android 上调用
 * System.loadLibrary("gdx")，要求 libgdx.so 必须在 APK 的 lib/<abi>/ 中。
 * 详见 dependencies 块中的注释。
 */
val gdxNativesDir = layout.buildDirectory.dir("generated/gdxNatives")

val extractGdxNatives by tasks.registering {
    val gdxVersion = libs.versions.libgdx.get()
    val abiClassifiers = listOf(
        "arm64-v8a" to "natives-arm64-v8a",
        "armeabi-v7a" to "natives-armeabi-v7a",
        "x86" to "natives-x86",
        "x86_64" to "natives-x86_64"
    )
    inputs.property("gdxVersion", gdxVersion)
    outputs.dir(gdxNativesDir)
    doLast {
        val cp = configurations.getByName("debugRuntimeClasspath").resolve()
        abiClassifiers.forEach { (abi, classifier) ->
            val jarName = "gdx-platform-$gdxVersion-$classifier.jar"
            val jarFile = cp.find { it.name == jarName } ?: return@forEach
            val abiOutDir = gdxNativesDir.get().asFile.resolve(abi).apply { mkdirs() }
            zipTree(jarFile).matching { include("*.so") }.files.forEach { soFile ->
                soFile.copyTo(File(abiOutDir, soFile.name), overwrite = true)
            }
            logger.lifecycle("Extracted libgdx.so from $jarName → ${abiOutDir.relativeTo(rootDir)}")
        }
    }
}

tasks.matching { it.name.startsWith("merge") && it.name.contains("JniLibFolders") }.configureEach {
    dependsOn(extractGdxNatives)
}

ksp {
    arg("room.generateKotlin", "false")
    // 导出 schema 快照到 app/schemas/：未来写 Migration 时可基于快照做回归测试
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    /** ---------------- 基础核心 ---------------- */
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.guava)

    /** ---------------- Compose (BOM 管理) ---------------- */
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.animation)

    /** ---------------- Hilt ---------------- */
    implementation(libs.hilt.android)
    implementation(libs.androidx.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    /** ---------------- Room ---------------- */
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    /** ---------------- DataStore ---------------- */
    implementation(libs.androidx.datastore.preferences)

    /** ---------------- 网络 & 解析 ---------------- */
    implementation(libs.jsoup)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    /** ---------------- 图片 & 媒体 ---------------- */
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)

    /** ---------------- Spine SD 小人动画（碧蓝航线 3.8.99 二进制格式） ----------------
     *  spine-libgdx 3.8.99.1 → 解析 .skel/.atlas 骨骼与动画
     *  gdx 1.13.5 → 提供 TextureAtlas / PolygonSpriteBatch / GL20 抽象
     *  gdx-backend-android 1.13.5 → 提供 AndroidGL20 / AndroidFiles，桥接 GLES20 与 assets
     *
     *  ⚠️ gdx.jar 与 gdx-backend-android.aar 都不含 native .so，libgdx 的 Gdx2DPixmap
     *  JNI 实现在 gdx-platform:natives-* classifier jar 中（每个 ABI 一个 jar，~75KB）。
     *  必须显式声明 4 个 ABI 的 natives，否则 TextureAtlas 加载 PNG 时抛
     *  UnsatisfiedLinkError: Gdx2DPixmap.load(long[], byte[], int, int) 闪退。
     *  version catalog 不支持 classifier 字段，沿用 zstd-jni 的字符串声明模式。
     *
     *  ⚠️ gdx-platform JAR 把 libgdx.so 放在 jar 根目录（不是 jni/<abi>/ 结构），
     *  AGP 不会自动从 JAR 依赖提取 .so 到 APK 的 lib/ 下。
     *  而 SharedLibraryLoader.load() 在 Android 上调用 System.loadLibrary("gdx")
     *  要求 libgdx.so 必须在 APK 的 lib/<abi>/ 中。
     *  因此用 extractGdxNatives 任务在 build 时把 .so 解压到 generated jniLibs 源集。 */
    implementation(libs.spine.libgdx)
    // Spine 4.x 运行时（重定位到 spine4.* 的 spine-libgdx 4.3.5，见 tools/spine4/README.md）：
    // 游戏 2026-12 客户端开始下发 Spine 4.3.23 的 SD 小人与动态皮肤，3.8 运行时读不了，
    // 且两套运行时同包名无法共存，因此这份 jar 的类全部在 `spine4.` 包下。
    implementation(files("libs/spine4-libgdx-4.3.5.jar"))
    implementation(libs.libgdx.core)
    implementation(libs.libgdx.backend.android)
    implementation("com.badlogicgames.gdx:gdx-platform:${libs.versions.libgdx.get()}:natives-arm64-v8a")
    implementation("com.badlogicgames.gdx:gdx-platform:${libs.versions.libgdx.get()}:natives-armeabi-v7a")
    implementation("com.badlogicgames.gdx:gdx-platform:${libs.versions.libgdx.get()}:natives-x86")
    implementation("com.badlogicgames.gdx:gdx-platform:${libs.versions.libgdx.get()}:natives-x86_64")

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)

    /** ---------------- UI 扩展 ---------------- */
    implementation(libs.compose.shimmer)

    /** ---------------- 桌面小组件（Glance） ----------------
     *  版本已在 libs.versions.toml 声明（glance = "1.1.1"）。
     *  声明式 AppWidget：GlanceAppWidget + GlanceAppWidgetReceiver，
     *  数据全部来自 DataStore / Room，无独立进程。 */
    implementation(libs.androidx.glance.appwidget)
    // java.time 脱糖运行时（配合 compileOptions.isCoreLibraryDesugaringEnabled）
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    /** ---------------- 水印相机 ----------------
     *  拍照走系统相机（ACTION_IMAGE_CAPTURE + FileProvider），无需 CameraX 依赖。
     *  ExifInterface：API 24-27 无 ImageDecoder 时手动处理图片 EXIF 旋转。 */
    implementation(libs.androidx.exifinterface)

    /** ---------------- 拼音转换（SD 资源中文名→拼音目录名匹配） ----------------
     *  pinyin4j 用于将舰娘中文名（如"博格"）转换为无声调拼音（如"boge"），
     *  与用户导入的 SD 资源目录名匹配。轻量纯 Java 实现，无 native 依赖。 */
    implementation("com.belerweb:pinyin4j:2.5.1")

    /** ---------------- Shizuku（读取游戏私有目录） ----------------
     *  碧蓝航线把 Live2D 资源包放在 Android/data/com.bilibili.azurlane/files/AssetBundles 下，
     *  普通应用无权限读取；通过 Shizuku（ADB 身份）绑定 UserService 后即可列出目录、
     *  并以 shell 身份把资源包写入本应用目录。
     *  api：Shizuku 静态入口；provider：权限授权所需的 ContentProvider（Manifest 注册）。 */
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    /** ---------------- 测试 ---------------- */
    testImplementation(libs.junit)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
