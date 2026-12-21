# 双匣 · 双屏文件管理器（DualFile）

专为 **双屏安卓掌机** 做的文件管理器：**上屏展示、下屏操作**，选中即预览。带双栏、网页共享、ZIP、批量重命名、20 步撤销重做等能力。

- 包名：`com.gamma.dualfile`
- 当前版本：**v1.56（versionCode 57）**
- 实测设备：Retroid Pocket Duo Lite / GammaOS（小雕：上屏 1920×1080 + 下屏 1280×960；中雕：副屏 `displayId=2`）

## 功能

**双屏分工**
- 下屏（`ConsoleView`）是整块操作台：左目录列表 + 右常用按钮 + 底栏快捷胶囊（收藏 + `＋ 收藏` + 设置）。
- 上屏（`ShowView`）永远展示焦点内容：目录概览、图片九宫格 / 全屏、文本正文、ZIP 内容、APK 信息等，选中即预览。
- 触摸拖动带惯性、点一下选中、再点一下进目录；兼容实体按键。

**浏览**
- 排序（名称 / 大小 / 时间）、升序降序、隐藏文件开关、自动刷新（每 1.4 秒）、手动刷新目录、搜索实时过滤（如 `png`）。

**多选与操作面板**
- `X` 标记 / `Y` 全选 / 反选；`L2` 操作面板 **22 项**（新建文件夹、新建文本、复制、移动、删除、解压、压缩、属性、校验、批量重命名、找大文件等）。
- 屏幕键盘输入名称；文本编辑器支持编码探测（UTF-16 / GBK / UTF-8）并**保持原编码保存**，撤销重做 / 粘贴 / 全选。

**搬运（复制 / 移动）**
- `L3` 复制、`R3` 移动（`L2` 面板内亦可）；选择目标目录 → 摘要确认页（项数、大小、同名冲突）→ 进度（项/秒、剩余时间）→ 结果页。
- 同名冲突三选一：自动改名保留两者（如 `相册备份 (2)`）/ 跳过 / 覆盖。
- 并行复制 / 删除 / 解压；`SELECT` 一步撤销。

**删除**
- 两段确认（点「删除」→ 变红色「确认删除」，8 秒不确认自动解除）→ 上屏实时进度（当前文件、已删项数、速度、剩余时间）→ 结果页。

**ZIP**
- 解压二级菜单：解压到当前、解压到同名文件夹、解压到自选位置等；自动统计同名冲突，结果页写明成功 / 跳过 / 位置 / 用时。
- 压缩为 ZIP：自动命名，同名触发冲突自动改名另存（`图片 (2).zip`）；解压 / 压缩均可撤销。
- 未解压也可直接预览 ZIP 内容。

**撤销重做**
- 20 步撤销 / 重做（`SELECT`），覆盖新建、复制、移动、删除、解压、压缩、重命名等。

**收藏 · 快捷跳转 · 最近访问（v1.52 重点更新）**
- 底栏蓝色「**＋ 收藏**」：收藏当前目录 / 选择文件夹收藏（左右切存储、进目录收藏）/ 管理快捷跳转。
- 顶栏容量胶囊（内部存储 / TF 卡）**可点按直接切换存储**。
- 收藏最多 6 条：别名、`L1 / R1` 调序、`X` 移除、`A` 跳转；`SELECT` 两次恢复默认；最近访问 tab 自动记录去过的目录。

**属性与校验**
- 属性面板：名称、类型、大小、修改时间、权限、完整路径。
- 后台流式计算 **MD5 / SHA-1**（带进度）。

**找大文件**
- 范围三选一（内部存储 / TF 卡 / 全部），限时 8 秒、最多 100 项、默认大于 50MB，结果直接列在下屏。

**批量重命名**
- 模板 `{name}`（原名）/ `{n}`（序号）或前缀，如 `album` → `album_1.png … album_4.png`；同名自动避让；一步撤销。

**网页共享（HTTP 文件服务器）**
- 右栏「网页共享」开启后，上屏显示访问地址 `http://<IP>:8080`、二维码与 4 位随机 PIN。
- 同一 WiFi 下电脑浏览器打开 → 输入 PIN → 上传文件；下屏实时 HUD（进度、速度、剩余时间、暂停 / 继续 / 取消），完成后变绿「已保存」并自动刷新目标目录。

**其它**
- 安装 APK（解析图标 / 名称 / 版本 / 大小 / 权限数，交系统安装器确认）。
- 打开方式：为视频 / 音频 / 图片 / PDF / APK / ZIP 等选择应用，可交给「双览」双屏播放器播放。
- 帮助：`MENU` 上屏九组按键速查；设置九项；`START` 两段确认退出（3.5 秒自动解除）。
- 双栏、收藏 / 最近访问、编码探测编辑、`ApkProvider` 等。

## 按键

| 按键 | Android KeyCode | 说明 |
|---|---|---|
| A / B | 23 / 4 | 确认 / 返回上一级（长按回根） |
| X / Y | 99 / 100 | 标记选中 / 全选（编辑态：移除 / 确认） |
| L1 / R1 | 102 / 103 | 收藏调序 / 切换收藏、最近访问 |
| L2 / R2 | 104 / 105 | 操作面板 / 开关或设置项 |
| L3 / R3 | 106 / 107 | 复制 / 移动 |
| START / SELECT / MENU | 108 / 109 / 110 | 两段确认退出 / 撤销重做 / 帮助 |

（触摸同样可用：列表拖动带惯性、底栏胶囊、顶栏存储胶囊、＋ 收藏 均为触摸命中区。）

## 构建

不依赖 Gradle，直接用 `aapt2 + javac + d8 + apksigner`：

```bash
./build_fm.sh            # 输出 ./DualFile.apk
```

依赖（体积较大，未提交到仓库）：

- `tools/android-sdk/platforms/android-34/android.jar`
- `tools/android-sdk/build-tools/<ver>/`（`aapt2`、`d8`、`zipalign`、`apksigner`）
- `tools/jdk`（`javac`、`keytool`）
- `python3`（用于把 `classes.dex` 打进 APK）

两者默认按 `build_fm.sh` 顶部的 `SDK` / `JDK` 路径读取，可按本机环境修改。首次构建会自动生成 `tools/debug.keystore`（口令 `android`，仅供调试，勿用于正式发布）。

## 语言（中 / 英自动）

- 界面语言按系统地区语言自动识别：系统语言为中文（`zh-*`）时显示中文；其它语言自动显示英文。
- 界面文案通过 `L.t("中文原文")` 取词，词表集中在 `fm/src/com/gamma/dualfile/L.java`（903 条）。
- 内嵌网页共享同步跟随系统语言：上传单页（`page-zh.html` / `page-en.html`）与登录页按 `L.isEn()` 输出中文或英文。

## 目录结构

```
fm/
  AndroidManifest.xml
  assets/                 网页共享前端模板 page-zh.html / page-en.html、点阵字体 pix.ttf
  res/                    图标资源
  src/com/gamma/dualfile/
    FileMainActivity.java 主界面（上屏 ShowView + 下屏 ConsoleView 的调度、收藏菜单、选择器等）
    FileBottomActivity.java 下屏承载
    ConsoleView.java      下屏操作台（列表、右栏按钮、底栏胶囊、触摸/按键）
    ShowView.java         上屏展示
    VolStrip.java         顶栏容量胶囊（内部存储 / TF 卡，可点击）
    Favorites.java / FavoritesView.java / FolderPickerView.java  收藏 / 最近访问 / 选择器
    ActionView.java       操作面板（22 项）
    ChoiceView.java / ConflictView.java / FolderPickerView.java   菜单 / 冲突三选一 / 目录选择
    TransferView.java     复制 / 移动进度与结果
    EditorView.java / EditTopView.java / TextInputView.java / TextEditor.java  编辑器 / 键盘 / 编码
    ZipOps.java / ZipView.java / ZipMenuView.java   ZIP 解压 / 压缩 / 二级菜单 / 预览
    WebServer.java / WebShare.java / WebShareView.java / WebRoot.java / WebRoots.java / WebPage.java / WebQr.java / WebNet.java / WebAwake.java  网页共享
    PropView.java / HelpView.java / SettingsView.java / OpenWithView.java / QuitConfirm.java / ApkProvider.java
    FileOps.java / Enc.java / Batt.java / Pix.java / Nano.java / Ui.java
    L.java                界面语言（中 / 英自动识别 + 词表）
build_fm.sh              构建脚本
release/
  双匣-v1.56.apk
  双匣-v1.56-测试记录.txt
  双匣-v1.55.apk
  双匣-v1.55-测试记录.txt
  双匣-v1.54.apk
  双匣-v1.54-测试记录.txt
```

## 版本与测试

- **v1.53（vc54）**：界面中 / 英自动识别——系统语言为中文时保持中文，其它语言自动切英文；`L.java` 收录 903 条界面文案英译；网页共享上传页与登录页、错误提示同步双语。两机（小雕 / 中雕）英文与中文界面实测通过。
- **v1.52（vc53）**：底栏新增蓝色「＋ 收藏」入口（收藏当前目录 / 选择文件夹收藏 / 管理快捷跳转）；顶栏容量胶囊可点按切换内部存储 / TF 卡；`openFavorites(-1)` 修复从底栏进收藏管理后按 B 错跳设置页。真机验证（小雕 `eca40338` + 中雕 `b339d9dd`）见 `release/双匣-v1.52-测试记录.txt`。
- **v1.54（vc55）**：修复从下屏桌面启动 / 再点上屏图标时主界面被投到下屏、或卡在「正在启动双屏…」——主界面离开上屏会自动搬回 display 0 重开；新主界面会补接下屏操作台（不再等 onBottomCreated）；下屏操作台被压后台时自动提回前台。中雕实测（全新安装、下屏二次启动、上屏复用、强制重建、常规启动）见 `release/双匣-v1.54-测试记录.txt`。
- **v1.56（vc57）**：① 上屏「局域网网页共享」页左列纵向自适应——传输时「最近日志 / 上传中 / 进度条 / 已传·速度·剩余」四行按卡片可用高度等比压紧（高度不足时最多压到 0.62 倍），修复上屏窗口被系统手势条 / 三键导航占掉一截时最下面一行压在卡片底边框并被屏幕下缘切掉的问题（全高屏 vk=1 与旧版逐像素一致）；② 传输期间目录自动刷新触发的 `onSelect` 不再把上屏从共享页顶回文件预览（`FileBottomActivity.isWebShareOpen()` 守卫）。小雕 + 中雕 48MB 上传 25% / 67% / 完成三态实测通过，详见 `release/双匣-v1.56-测试记录.txt`。
- 历史版本（v1.0 → v1.56）测试记录与 APK 在工作区 `release/`。

APK（v1.56）MD5：`e0deac51073361ea00c39f3342429037`

> 个人自用项目，仅在两台双屏掌机上实测；不同机型副屏分辨率 / 存储挂载路径差异请自行适配。APK 为 debug 签名。

## License

本项目基于 [MIT License](LICENSE) 开源，© 2026 Bugfreebutlie。
