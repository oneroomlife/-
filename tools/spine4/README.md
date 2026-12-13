# Spine 4.x 运行时重定位（spine4-libgdx-4.3.5.jar）

## 为什么需要

游戏 2026-12 客户端开始下发 **Spine 4.3.23** 的 SD 小人 / 动态皮肤，而 App 原来的
`spine-libgdx 3.8.99.1` 读不了 4.x 数据；反过来 `spine-libgdx 4.3.5` 也读不了 3.8
（实测在读动画时抛 `SerializationException`）。Spine 运行时不跨大版本兼容，
所以必须**两套并存**。

两套运行时的类包名完全相同（`com.esotericsoftware.spine.*`），打进同一个 APK 会
重复类。解决办法：把 4.3.5 的包名整体重定位成 `spine4.com.esotericsoftware.spine.*`，
产物 `app/libs/spine4-libgdx-4.3.5.jar` 入库（342KB），构建期不再需要联网。

`libs.versions.toml` 里 `libgdx = 1.14.2` 是为了这次升级一起抬的：spine 4.3.5 的
`Animation.setTimelines` 用到 `com.badlogic.gdx.utils.LongSet`，1.13.5 没有这个类，
解析 4.x 骨骼时会 `NoClassDefFoundError`。

## 怎么重新生成（换 4.3.x / 4.4.x 时）

```bash
# 1) 依赖：ASM（重定位用）+ spine-libgdx 4.3.5
curl -LO https://repo1.maven.org/maven2/org/ow2/asm/asm/9.7.1/asm-9.7.1.jar
curl -LO https://repo1.maven.org/maven2/org/ow2/asm/asm-commons/9.7.1/asm-commons-9.7.1.jar
curl -LO https://repo1.maven.org/maven2/org/ow2/asm/asm-tree/9.7.1/asm-tree-9.7.1.jar
curl -LO https://repo1.maven.org/maven2/com/esotericsoftware/spine/spine-libgdx/4.3.5/spine-libgdx-4.3.5.jar

# 2) 编译 + 运行重定位（javac 17）
javac -encoding UTF-8 -cp "asm-9.7.1.jar;asm-commons-9.7.1.jar;asm-tree-9.7.1.jar" -d . tools/spine4/Relocate.java
java -cp ".;asm-9.7.1.jar;asm-commons-9.7.1.jar;asm-tree-9.7.1.jar" \
     Relocate spine-libgdx-4.3.5.jar spine4-libgdx-4.3.5.jar

# 3) 放进 app/libs，然后确认类名真的换了
javap -classpath app/libs/spine4-libgdx-4.3.5.jar spine4.com.esotericsoftware.spine.SkeletonBinary | head -3
# → public class spine4.com.esotericsoftware.spine.SkeletonBinary extends spine4...SkeletonLoader
```

## 坑（都踩过）

- **别用 `SimpleRemapper` 做包重定位**：它是「整名精确匹配」，只改 jar 里的路径、
  不改 `this_class` 与引用，编译期会看到 `spine4.*` 与 `com.esotericsoftware.spine.*`
  混在一起，运行期直接重复类。必须自己重写 `Remapper.map(name)` 做前缀替换。
- 重定位后必须**去掉 META-INF 下的签名文件**（`.SF/.DSA/.RSA`），否则打包报签名无效。
- `RegionAttachment` / `MeshAttachment` 在 4.x 构造函数要 `Sequence`，传 `null` 会抛
  `IllegalArgumentException("sequence cannot be null.")`（写桩 loader 时容易踩）。
- 4.x 的 `Skeleton` 没有无参 `updateWorldTransform()`，要传 `Physics.update`；
  `setupPose()` 取代了 3.8 的 `setToSetupPose()`。

## 验证

`app/src/test/.../Spine4RuntimeTest.kt`（真机 4.3 骨骼，JVM）：

- 重定位后的 4.3 运行时能解析真机 SD 骨骼与动态皮肤骨骼（version=4.3.23，骨骼/动画/皮肤均非空）；
- 3.8 运行时读同一份数据必须失败 —— 这正是必须并存的原因。
