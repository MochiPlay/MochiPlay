<div align="center">
  <img src="launchers/desktop/src/main/resources/mochiplay.png" width="112" height="112" alt="MochiPlay 奶杏色音符图标">
  <h1>MochiPlay</h1>
  <p>一款为 Android 和桌面设计的音乐播放器。</p>
  <p>
    <a href="launchers/android"><img src="design/brand/badges/android.svg" alt="Android 6.0+" height="26"></a>
    <a href="launchers/desktop"><img src="design/brand/badges/desktop.svg" alt="桌面版 · JVM" height="26"></a>
    <a href="launchers/windows"><img src="design/brand/badges/windows.svg" alt="Windows 原生版 · x64" height="26"></a>
  </p>
</div>

## 听歌时

- **跟着歌词听**：点一句歌词，回到那一刻。歌曲有译文或发音标注时，可以分别打开，也可以只看原文。
- **安排下一首**：把想听的歌放到下一首，或者追加到队列末尾，不打断正在播放的歌。
- **调整阅读体验**：单独调节歌词字号，切换浅色、深色，或让界面跟随系统。

## 从源码运行

准备好 JDK 21，在项目根目录运行以下命令。使用 Windows PowerShell 时，将 `./gradlew` 换成 `.\gradlew.bat`。

### 桌面版

```sh
./gradlew :launchers:desktop:run
```

### Android

安装 Android SDK Platform 37，配置 `ANDROID_HOME` 或在 `local.properties` 中填写 `sdk.dir`。连接开启 USB 调试的设备或启动模拟器后执行：

```sh
./gradlew :launchers:android:installDebug
```

### Windows 原生版

在 Windows x64 上安装 CMake 和 Visual Studio Build Tools（选择“使用 C++ 的桌面开发”，包含 MSVC 和 Windows 10/11 SDK），用于构建系统媒体控件。解压生成的 ZIP，运行其中的 `MochiPlay.exe`。

```powershell
.\gradlew.bat :launchers:windows:packageWindowsNative
```

输出位置：`build/distributions/MochiPlay-Windows-x64-Native.zip`。

## 项目导航

基于 Kotlin Multiplatform 和 Compose Multiplatform 构建。[应用界面与播放逻辑](app)由各平台共享，[歌词组件](mochiplay-lyrics)负责歌词展示，[语言资源](localization)集中管理界面文案。
