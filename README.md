# BiliDeck

BiliDeck 是 [sdy-17/blbl](https://github.com/sdy-17/blbl) 维护的家庭自用版第三方哔哩哔哩客户端，基于 [cat3399/blbl](https://github.com/cat3399/blbl) 修改。支持 Android 5.0 及以上设备，可用遥控器或触屏操作。

**1.0.1 已于 2026-12-13 发布到家庭更新通道。** [查看更新记录](CHANGELOG.md) · [操作与验证指南](OPTIMIZATIONS.md)

## 家庭使用

- **安装与更新**　首次安装家庭正式包后，默认在启动时检查更新。也可打开「设置 → 关于应用 → 检查更新」。电视端无需填写地址或配对，发现新版本后由用户确认下载安装。能否取得新版本取决于家庭后台是否已发布。
- **播放内核**　ExoPlayer 和 IjkPlayer 随安装包提供，无需另行下载插件。在「设置 → 关于应用 → 播放器内核检测」检查本机能否加载内核。IjkPlayer 不可用时会回退到 ExoPlayer。
- **搜索与追看**　输入关键词后，中间显示联想词，右侧显示热搜。长按词条可继续编辑。在「我的 → 追番 / 追剧」按片名查找，或筛选「有新集未看」。
- **定位与复看**　按章节、字幕或已加载的弹幕跳转。长按字幕或弹幕保存书签，常看的片段可以命名并保存为 A-B 循环。
- **遥控与直播**　支持手选片单、局域网手机遥控点播、直播收藏与换台。常用按键可在「设置 → 其他设置 → 自定义播放快捷键」调整。

BiliDeck 使用独立包名，与原版 blbl 分开安装。原应用的账号、历史和本机设置不会自动迁移。

## 本地构建

使用 JDK 17 和 Android SDK 36，在项目根目录运行对应的 Gradle 任务。

| 用途 | 应用 ID | 构建命令 |
| --- | --- | --- |
| 本机预览 | `io.github.sdy17.bilideck.preview` | `./gradlew :app:assemblePreview` |
| 开发调试 | `io.github.sdy17.bilideck.debug` | `./gradlew :app:assembleDebug` |
| 家庭正式包 | `io.github.sdy17.bilideck` | `./gradlew :app:assembleRelease -PversionName=1.0.1 -PversionCode=1000100` |

预览包和调试包使用调试签名，不启用家庭更新。仅试用或开发时，直接构建这两种包即可。

构建家庭正式包时，维护者需在本地准备 `keystore/release.keystore`，通过私有构建环境或被忽略的本地配置提供签名参数及本应用专用的更新凭据。缺少更新凭据时，Gradle 会阻止生成可安装的正式包。请勿提交凭据、签名文件或公开分发家庭安装包。

正式包输出到 `app/build/outputs/apk/release/app-release.apk`。后续升级须使用相同签名和更大的 `versionCode`。例如，1.0.2 使用版本码 1000200。构建完成后，在家庭后台「应用管理 → 版本中心」选择 **BiliDeck** 上传发布。Gradle 构建本身不会发布版本。

[Android checks](.github/workflows/android-checks.yml) 运行单测、Lint、调试及预览打包和 R8 检查。[正式包工作流](.github/workflows/android-release.yml) 仅在私有仓库生成签名 APK，公开仓库只校验压缩构建。[内核检查](.github/workflows/ijkplayer-kernel.yml) 验证 AAR 校验值、JNI 接口、四种 CPU 架构和 ELF 的 16 KB 页对齐。

## 上游与致谢

- [blbl](https://github.com/cat3399/blbl) 提供原始客户端。感谢原作者、其他开源客户端贡献者和参与测试的用户。
- [BBLL](https://github.com/xiaye13579/BBLL) 和 [PiliPlus](https://github.com/bggRGjQaUbCoE/PiliPlus) 提供界面、操作和功能参考。[bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect) 整理了相关接口。
- 播放组件使用 AndroidX Media3 / ExoPlayer 和包含 FFmpeg 的 IjkPlayer。随附 AAR 来自 [cat3399/ijkplayer](https://github.com/cat3399/ijkplayer)，基于 [debugly/ijkplayer](https://github.com/debugly/ijkplayer) 与 [bilibili/ijkplayer](https://github.com/bilibili/ijkplayer)。各组件保留其上游许可与版权声明。

## 使用约定

沿用上游的使用限制。本项目仅供个人学习交流，禁止牟利、违法使用、干扰哔哩哔哩正常运营或传播恶意软件。禁止在哔哩哔哩、其官方账号区域及微信公众号宣传本项目。第三方盈利行为与本项目无关。

<details>
<summary>上游界面截图 · 仅供参考</summary>

![推荐页](./example-pic/推荐页.png)
![分类页](./example-pic/分类页.png)
![动态页](./example-pic/动态页.png)
![直播页](./example-pic/直播页.png)
![我的页](./example-pic/我的页.png)
![搜索页](./example-pic/搜索页.png)
![追番](./example-pic/追番.png)
![视频播放页](./example-pic/视频播放页.png)

</details>
