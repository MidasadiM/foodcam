# 食光（FoodCam）

拍完照立刻调成"能看"的食物照片。开 App 先看自己拍过的，再决定拍不拍。

**下载**：[最新安装包](https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk)（debug 包，装的时候系统会拦一下，选「仍要安装」）。这个链接永远指向最新一版，不用管 tag。

**想帮忙测？** 看 [TESTING.md](TESTING.md)，那里面只列模拟器验不出来的东西。

- Kotlin，minSdk 29 / targetSdk 34
- CameraX 拍照 → 本地调色 → 存进相册 `Pictures/食光`
- 权限只有 `CAMERA`，不声明 `INTERNET`，全程离线
- 从系统相册导入照片调色，走 Photo Picker，**不需要存储权限**

## 一、三个界面

**主界面（MainActivity）**：3 列网格展示 `Pictures/食光` 里的照片，底部居中一个大圆形相机按钮，右上角「选张照片」从系统相册导入。读不到自己的相册时显示空状态，不崩、不申请读图权限。

**拍摄页（CameraActivity）**：全屏取景，顶部一行 8 个滤镜 + 一个构图按钮，底部是当前滤镜的拍摄提示。另外有：

- 曝光滑条（太阳图标，0 在中间，默认降半档保高光）
- 双指捏合变焦，倍数在右上角闪一下
- 点按对焦，落点画个框
- 俯角提示，到当前滤镜建议的角度就变橙
- 构图引导框：俯拍（九宫格）／斜拍（斜线）／特写（小方框）
- 拍摄角度示意图：快门左边（横屏在快门上方），跟着滤镜换，画出手机该摆多斜、视锥有多宽

**调色页（EditActivity）**：顶栏（返回 + 当前滤镜）／大图预览（按住看原图）／底部（一行滤镜卡片 → 适合的菜 + 滤镜效果 → 强度滑杆 → 保存）。

## 二、八个滤镜

按"照片最后长什么样"分，不按菜谱。名字都是食物的质感，看一眼知道该点哪个，又不锁定某一道具体的菜。

| 滤镜 | 适用 | warmth | sat | contrast | vignette | tint | highlights | shadows |
|---|---|---|---|---|---|---|---|---|
| 酱色 | 红烧肉、卤味、酱鸭 | 0.55 | 1.10 | 0.98 | 0.10 | 0.05 | −0.30 | 0.12 |
| 焦香 | 烤鸡翅、蛋挞、可颂 | 0.60 | 1.08 | 1.06 | 0.10 | 0.03 | −0.35 | 0.15 |
| 锅香 | 青椒肉丝、干炒牛河 | 0.52 | 1.14 | 1.04 | 0.06 | 0.06 | −0.32 | 0.10 |
| 奶白 | 白米饭、蒸蛋、白切鸡 | 0.10 | 1.00 | 1.01 | 0.02 | 0.08 | −0.40 | 0 |
| 清爽 | 白灼虾、刺身、凉拌 | 0.02 | 1.02 | 1.00 | 0.02 | 0.02 | −0.20 | 0 |
| 冰镇 | 冰淇淋、冷饮、凉菜 | −0.15 | 1.12 | 0.98 | 0.02 | 0 | −0.28 | 0 |
| 原图 | 不调 | 0 | 1.00 | 1.00 | 0 | 0 | 0 | 0 |
| 提亮 | 拍暗了的图 | 0.05 | 1.00 | 0.92 | 0 | 0 | −0.15 | 0.18 |

参数范围：warmth −0.15..0.60，saturation 1.00..1.14，contrast 0.92..1.06，
vignette 0..0.10，tint 0..0.08，highlights −0.15..−0.40，shadows 0..0.18；
sharpen 是调色页可选后置锐化，默认关，开启强度 0.18，上限 0.30；按钮直接显示「已开启 / 已关闭」。

`冰镇` 是唯一用负 warmth 的，把画面往冷里推一点，对应冰淇淋和冷饮。

`tint` 正数压绿往品红走，白饭、白瓷、青菜最容易偏绿，靠它拉回来。
`highlights` 是负数，压高光：油光、酱汁反光、白瓷盘受光面在手机直出里经常
烧成死白，纹理没了就只剩"脏"。压的量不大，起点卡在亮度 0.78，白盘子不动。
`shadows` 是正数，只从亮度 0.42 往下提暗部，避免酱色、焦香和锅底层次被压没。
`neutralProtect` 按通道差保护白/灰等中性色：通道差低于 0.02 全保护，高于 0.08 不保护，
避免暖调把白饭、白瓷盘和灰色阴影染成黄或绿。

**角度口径**：界面上显示的是手机倾斜读数，**放平俯拍 = 0°，立起来平视 = 90°**，换算关系 读数 = 90° − 俯拍角度。拍摄提示里的角度都用这个读数。

每个滤镜有两套文案，分工不同：拍摄页讲怎么拍（带建议俯角），调色页讲这个滤镜把照片变成什么样。都在 `FoodPreset.kt` 和 `strings.xml` 里。

## 三、构建

需要 JDK 17。Android SDK 路径写进 `local.properties`：

```properties
sdk.dir=/path/to/android-sdk
```

然后：

```bash
./gradlew :app:assembleDebug
```

产物在 `app/build/outputs/apk/debug/app-debug.apk`。

跑单测（调色链的纯数学部分，不需要设备）：

```bash
./gradlew :app:testDebugUnitTest
```

Gradle wrapper 指向腾讯镜像，国内直连会快一些。

## 四、图片与文档

- 滤镜缩略图：`app/src/main/res/drawable-nodpi/preset_<id>.webp`（8 张，512×512 WebP）
- 压图脚本：`python tools/make_thumbnails.py <原图目录>`，按文件名序号对应 8 个 id
- 图片生成提示词：`docs/foodcam-preset-prompts.docx`（8 条，含规格和命名对照）
- 重新生成文档：`python tools/make_prompts_docx.py`
- 离线调色预览：`python tools/preview_pipeline.py`，用 Python 复刻同一条处理链，
  把八个滤镜铺在真实照片上出对比图。不开 Android 也能先看参数改得对不对，
  改 Kotlin 那边时记得同步改它

`FoodPreset.imageRes` 显式引用 `R.drawable.preset_<id>`，release 构建不会被 shrink 掉。缺图不会崩：`PresetAdapter` 找不到就退回一块单色。

## 五、已知限制

- 预览用长边 1200 的缩小图，保存用 2048 重跑，两边会有细微色差
- 取景器实时滤镜分层：**API 33+** 走 AGSL（RuntimeShader），完整调色链；
  **31–32** 退回 4×5 矩阵：保留 warmth、tint、contrast、saturation，不做高光、阴影滚降和逐像素中性色保护；暗角仍由独立图层叠加，预览会比成片淡一点；
  **29–30** 预览是原始画面，成片照常套色
- 轻度锐化只在调色页作为可选后置处理，取景器实时预览不做锐化
- 相册主界面固定竖屏，拍摄页和调色页跟随手机横竖
- 拍摄页自己处理转屏（清单里声明了 configChanges），布局在代码里调，相机不用重绑、不会黑一下
- 调色页靠 `layout-land` 换布局，图存在 `EditViewModel` 里，重建也不重新解码
- 主界面不带权限读自己的照片，重装后如果系统认为归属变了，会显示空状态而不是报错

## 六、工程结构

```
app/src/main/java/com/foodcam/
├── MainActivity.kt      相册主界面 + 从系统相册导入
├── CameraActivity.kt    拍摄页：滤镜选项 + 提示 + 曝光 + 变焦 + 对焦 + 俯角
├── EditActivity.kt      调色页：卡片 + 适用菜 + 强度 + 保存
├── EditViewModel.kt     转屏时留住原图，不重新解码
├── ColorPipeline.kt     调色链：色温 / tint / 对比 / 高光阴影 / 饱和 + 暗角
│                        预览走 AGSL，成片走 CPU 逐像素，两边同一套公式
├── FoodPreset.kt        8 个滤镜
├── PhotoRepository.kt   读 Pictures/食光
├── ImageStore.kt        写 MediaStore
├── Prefs.kt             记住上次滤镜与强度
└── ui/
    ├── CompositionOverlay.kt  构图引导框
    ├── PhotoAdapter.kt        网格缩略图
    ├── PresetAdapter.kt       滤镜卡片
    └── SquareImageView.kt
```

## 协议

MIT，见 [LICENSE](LICENSE)。
