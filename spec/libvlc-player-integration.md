# LiteTV LibVLC 播放核心替换技术方案

- 状态：已实施，待小米盒子实机验收
- 日期：2026-12-04
- 工作分支：`feat/libvlc-player`
- 实施仓库：LiteTV fork
- 首阶段边界：只修改 LiteTV；使用 VideoLAN 发布的 LibVLC Android SDK，不修改 `rtp2httpd`、VLC Core 或 `libvlcjni`

## 1. 需求目标

### 1.1 用户目标

保留 LiteTV 的频道列表、遥控器交互、HUD、EPG、回看和设置界面，将媒体加载、解复用、音视频解码和播放时钟改为 VLC 的 LibVLC 核心。目标设备是小米盒子 4S Max，Amlogic S905X3，MiBox OS 2.5；部署 APK 必须包含可用的 `armeabi-v7a` 原生库。

已知现象：有线网络下 Media3/ExoPlayer 仍有部分 4K 卡顿、慢动作、音画同步不佳和部分频道无声；VLC Android 应用在同一盒子、同一网络、同一播放源下均能正常播放。当前排查重点因此放在客户端播放器内核、硬解路径、音轨和渲染 Surface，不再改 RTP 转 HTTP 服务或 Wi-Fi 网络链路。

### 1.2 可验证目标

- UI 和 M3U/EPG/回看业务不重做，播放器可通过现有 `VideoView` API 驱动。
- 使用 LibVLC 处理 MPEG-TS/HTTP 等现有直播源，保留每频道请求头和多源切换。
- 4K 与非 4K、带声与多音轨频道在盒子上可稳定播放；无持续掉帧、慢动作或明显音画漂移。
- `armeabi-v7a` APK 可以安装、启动并加载 LibVLC 所需全部 native `.so`。
- 发生流错误时，仍由 LiteTV 当前的备用源和重连策略接管；播放器不重复实现业务重试。
- 使用同一播放源、同一网络、同一设备与 VLC Android 应用作对照。测试前记录 VLC Android 应用版本以及本次 LibVLC SDK 版本，避免把不同 VLC 版本差异误判成适配器差异。

本阶段不先承诺具体 FPS、首帧时长或同步误差阈值；先形成逐频道实测记录，再按用户体验确定量化门槛。

## 2. 范围与非目标

### 2.1 本次范围

- 在 LiteTV `player` 模块新增 LibVLC 播放器和工厂，适配现有 `AbstractPlayer`。
- 将 `MainActivity` 的播放器工厂切换到 LibVLC，保留 `VideoView`、控制器和 UI。
- 复用频道 URL、headers、换台、回看、错误回调、重连与 Activity 生命周期流程。
- 把当前解码设置映射到 LibVLC 可支持的行为；不能一一映射的设置不得显示成“已生效”。
- 加入围绕选项映射、事件转换、媒体释放和状态边界的自动化测试，并在盒子上做播放对照。
- 已移除 ExoPlayer/Media3 播放实现和依赖，避免同时打包两套播放器增加 APK 体积。

### 2.2 非目标

- 修改 LiteTV 的频道列表、EPG 数据、M3U 解析器或回看 URL 模板。
- 改造 VLC Android 官方应用界面或复制其 GPL UI 代码。
- 修改 VLC Core、LibVLC JNI/native 实现，除非 SDK 暴露的配置经过实测仍无法满足目标。
- 修改 `rtp2httpd`、家庭网络、交换机、路由或组播接入。
- 首阶段新增用户可见的音轨选择界面。先验证 LibVLC 默认音轨选择并记录无声频道的音轨信息；若确认需要手动切轨，再另立 UI 设计。

## 3. LiteTV 源码分析

### 3.1 核心定位

LiteTV 是面向 Android TV 的 IPTV 播放应用。业务层负责播放列表导入、频道管理、EPG/回看与遥控器操作；`player` 模块提供通用 `VideoView`、抽象播放器和渲染视图。改造前的媒体内核是 Media3/ExoPlayer；本次接入后由 LibVLC 实现 `AbstractPlayer`，业务 UI 继续依赖通用播放层。

关键代码：

| 职责 | 当前实现 | 对本次工作的影响 |
|---|---|---|
| 应用级渲染/解码配置 | `app/src/main/java/com/cabletv/player/App.java`、`AppConfig.java`、`player/.../VideoViewConfig.java` | Surface/Texture 与 LibVLC 解码偏好集中配置；Media3 tunneling 设置已移除。 |
| 播放页入口 | `app/src/main/java/com/cabletv/player/ui/MainActivity.java` | `onCreate()` 注入 `VlcMediaPlayerFactory`；正常播放、回看和换源仍通过 `VideoView`。 |
| 播放器契约 | `player/.../player/AbstractPlayer.java` | 定义数据源、Surface、播放控制、查询和事件回调。LibVLC 适配器实现该契约即可维持 UI 调用。 |
| 播放器生命周期与状态 | `player/.../player/VideoView.java` | 创建播放器、添加 render view、准备数据源、接收事件并转换成 `STATE_*`。是内核与业务的主要边界。 |
| 播放内核 | `player/.../vlc/VlcMediaPlayer.java`、`VlcMediaPlayerFactory.java` | 实现 `AbstractPlayer`，负责 LibVLC native 生命周期与事件映射；原 Exo 实现已删除。 |
| 视频输出 | `player/.../render/SurfaceRenderView.java`、`TextureRenderView.java` | Surface 创建、销毁会调用 `setDisplay()` / `setSurface()`；LibVLC 必须跟随视图生命周期 attach/detach。 |
| 频道和播放列表 | `app/.../config/ChannelRepository.java`、`util/M3uParser.java`、`model/Channel.java`、`ChannelGroup.java` | 加载 M3U/TXT、缓存回退、分组及合并多源；播放器收到已解析 URL 和共享 headers。 |
| 频道导航/收藏 | `app/.../config/ChannelNavigator.java` | 按分组、全部频道和收藏索引导航；不应被播放器替换影响。 |
| EPG | `app/.../epg/EpgManager.java`、`EpgCache.java` | XMLTV/DIYP 数据及节目缓存独立于媒体内核。 |
| 回看 | `app/.../util/CatchupUrlBuilder.java`、`MainActivity.java` | 将节目时间转换成回看 URL；拖动时移轴实际重建 playseek URL 并切换数据源，不依赖播放器内部直播缓冲 seek。 |
| 错误与重连 | `MainActivity.java`、`ui/ReconnectPolicy.java` | MainActivity 管理备用 URL、固定退避序列和状态提示；内核只报告错误/完成/缓冲事件。 |

### 3.2 现有播放链路

```mermaid
flowchart LR
    A[AppConfig / 本地或网络 M3U] --> B[ChannelRepository]
    B --> C[M3uParser]
    C --> D[ChannelGroup / Channel]
    D --> E[MainActivity 选中频道和 URL]
    E --> F[VideoView.setUrl / switchUrl]
    F --> G[PlayerFactory]
    G --> H[VlcMediaPlayer]
    H --> I[LibVLC 数据源、解复用、解码]
    I --> J[SurfaceRenderView 或 TextureRenderView]
    J --> K[Android 显示输出]
    H --> L[AbstractPlayer.PlayerEventListener]
    L --> M[VideoView STATE_*]
    M --> N[MainActivity 状态提示、回看或重连]
```

播放页不直接操作 LibVLC。`MainActivity` 通过 `VideoView` 请求播放；`VideoView` 根据 `PlayerFactory` 构建实现 `AbstractPlayer` 的对象，再把事件转成播放状态。本次保留了该播放器抽象边界和业务 UI。

### 3.3 核心业务功能流程与影响分析

#### A. 播放列表加载与启动续播

```mermaid
flowchart TD
    A[启动应用] --> B[读取 AppConfig 播放列表配置]
    B --> C{本地 M3U 文件存在?}
    C -- 是 --> D[读取本地文件]
    C -- 否 --> E{配置了网络 URL?}
    E -- 是 --> F[下载并解析 M3U/TXT]
    E -- 否 --> G[显示未配置提示]
    F --> H{下载成功?}
    H -- 否 --> I{缓存可用?}
    I -- 是 --> J[加载缓存播放列表]
    I -- 否 --> K[报告加载错误]
    H -- 是 --> L[保存原始缓存]
    D --> M[生成分组与扁平频道列表]
    J --> M
    L --> M
    M --> N[恢复上次频道或选中首频道]
    N --> O[VideoView.start]
    O --> P[PlayerFactory 创建 LibVLC 适配器]
    P --> Q[播放流]
```

分析：播放列表缓存和最近频道恢复属于业务层。LibVLC 不参与 M3U 下载、解析或频道身份判断；新内核只消费 URL 与请求头。

#### B. 单路媒体准备与音视频输出

```mermaid
sequenceDiagram
    participant UI as MainActivity
    participant VV as VideoView
    participant Factory as VlcMediaPlayerFactory
    participant Adapter as VlcMediaPlayer
    participant Vout as LibVLC IVLCVout
    participant Stream as HTTP/IPTV Stream
    UI->>VV: setUrl(url, headers); start()
    VV->>Factory: createPlayer(context)
    Factory-->>VV: VlcMediaPlayer
    VV->>Adapter: initPlayer()
    VV->>Adapter: attach render view / setDisplay or setSurface
    Adapter->>Vout: setVideoSurface(...); setWindowSize(...); attachViews()
    VV->>Adapter: setDataSource(url, headers)
    VV->>Adapter: prepareAsync()
    Adapter->>Adapter: create Media, apply headers/decode/cache options
    Adapter->>Stream: MediaPlayer.setMedia(media); play()
    Stream-->>Adapter: Opening / Buffering / Playing / Vout / error events
    Adapter-->>VV: onPrepared / onInfo / onVideoSizeChanged / onError
    VV-->>UI: STATE_PREPARING / PLAYING / BUFFERING / ERROR
```

分析：使用当前 `SurfaceRenderView` 或 `TextureRenderView`，不把 VLC 的 `VLCVideoLayout` 或控制 UI 引入播放页。Surface 必须先设置再 attach。小米盒子日志发现 LiteTV 没有独立字幕 Surface，却注册了布局 listener，因此本轮改用 LibVLC 的无 listener `attachViews()` GLES 输出路径，并由渲染视图同步窗口尺寸；需要在盒子上验证窗口比例、裁切和 4K 性能。

LibVLC Android 的 `IVLCVout` 文档说明，无 listener 的 `attachViews()` 使用 OpenGL ES2 vout；注册布局 listener 的路径可能使用 `android-display`，但需要配套 surface。当前方案先避免缺失字幕 surface 的路径，后续如 GLES 4K 性能不足，再增加透明字幕 surface 并按 VLC Android 的 `VideoHelper` 接入 `android-display`。

#### C. 换台、手动切源与自动 failover

```mermaid
flowchart TD
    A[用户手动切频道或切源] --> B[MainActivity 选定 Channel 和 URL index]
    B --> C[清理回看状态并取消旧重连]
    C --> D[VideoView.switchUrl(url, headers)]
    D --> E[AbstractPlayer.switchDataSource]
    E --> F[VlcMediaPlayer 替换 Media 并复用 MediaPlayer/Vout]
    F --> G{Playing 或错误事件}
    G -- Playing --> H[刷新频道信息和 HUD]
    G -- EncounteredError --> I[MainActivity 按当前源序号尝试备用源]
    I --> J{还有备用源?}
    J -- 是 --> K[restartPlayer: release 后重新 start]
    K --> L[新建 LibVLC/MediaPlayer 并播放备用 URL]
    L --> G
    J -- 否 --> M[按 ReconnectPolicy 退避重试]
```

分析：`Channel.urls` 的顺序及自动/手动切换仍由 MainActivity 决定。LibVLC 适配器不得自行遍历 URL，否则会与 UI 的源序号、提示和重连计数重复。当前手动切台调用 `switchUrl()`，可通过 `switchDataSource()` 复用 `MediaPlayer` 并替换 `Media`；自动 failover 和重连走 `restartPlayer()`，会释放并重新创建播放器。首阶段按此既有行为实现；确认创建 LibVLC 对重连耗时有明显影响后，再单独评估让 failover 也复用实例。API 复用不等同于无缝切换保证。

#### D. EPG 回看、快退/快进与返回直播

```mermaid
flowchart TD
    A[用户选择节目或直播中按回看] --> B[EpgManager 查找节目时间]
    B --> C[CatchupUrlBuilder 用 Channel.catchup 属性生成 URL]
    C --> D[MainActivity 设置 CatchupState]
    D --> E[VideoView.switchUrl(url, channel.headers)]
    E --> F[LibVLC 播放回看 HTTP 流]
    F --> G[播放位置 = streamStartMs + VideoView 当前相对位置]
    G --> H{用户 seek?}
    H -- 是 --> I[限制在节目/回看时间窗]
    I --> J[生成新的 playseek URL]
    J --> E
    H -- 否 --> K[刷新时移条和节目标题]
    F --> L{播完或返回直播}
    L --> M[清理 CatchupState]
    M --> N[切换到当前频道直播 URL]
```

分析：回看定位是 HTTP URL 级别，不以 `MediaPlayer.setTime()` 作为主要操作。适配器 `getCurrentPosition()` 必须返回相对播放流起点的毫秒值；直播流若 LibVLC 返回 `-1` 或不可 seek，需按现有 `VideoView` 契约安全返回 0，不能让 HUD 或回看计算出现负数。

#### E. 缓冲、错误、完成与重连

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Preparing: start / prepareAsync
    Preparing --> Buffering: LibVLC Buffering < 100%
    Buffering --> Playing: Buffering 100% 或 Playing
    Preparing --> Playing: Playing / 首次 ready
    Playing --> Buffering: 再缓冲
    Buffering --> Playing: 缓冲恢复
    Preparing --> Error: EncounteredError
    Playing --> Error: EncounteredError
    Playing --> Completed: EndReached
    Error --> Preparing: MainActivity 备用源 / 退避重连
    Completed --> Preparing: 回看结束后切回直播
    Error --> Idle: release
    Completed --> Idle: release
```

分析：LibVLC 的 `Opening`、`Buffering`、`Playing`、`EncounteredError`、`EndReached` 和视频布局事件应映射到现有 listener，不改变 MainActivity 的重连策略。初次 `Playing` 触发一次 `onPrepared()` 和 `MEDIA_INFO_RENDERING_START`；之后的 Buffering 事件映射为 `MEDIA_INFO_BUFFERING_START/END`。对直播流的 `EndReached` 需保持当前业务语义并实测；不能误将正常直播持续播放状态当成节目完成。

#### F. Surface 与 Activity 生命周期

```mermaid
flowchart TD
    A[VideoView 创建渲染视图] --> B[attachToPlayer]
    B --> C{渲染模式}
    C -- SurfaceView --> D[绑定视频和字幕视图并 attachViews]
    D --> P[LibVLC 等待两个 Surface 就绪]
    C -- TextureView --> E[等待 SurfaceTexture 并绑定单个 Surface]
    E --> F[播放中]
    P --> F
    F --> G{surfaceDestroyed / Texture destroyed?}
    G -- 是 --> H[detachViews，清除失效 surface]
    H --> I[播放器实例保留，等待新 Surface]
    I --> C
    F --> J[Activity onPause]
    J --> K[暂停播放并放弃音频焦点]
    K --> L[Activity onResume / VideoView.resume]
    L --> M[恢复绑定并发起播放，LibVLC 等待视图就绪]
    F --> N[Activity onDestroy / VideoView.release]
    N --> O[解绑事件、detachViews、释放 Media/MediaPlayer/LibVLC]
```

分析：在 SurfaceView 模式下，LibVLC 通过视图自身的 holder 回调管理两个 Surface 的就绪和销毁；任一 Surface 重建时，`SurfaceRenderView` 请求重新绑定，但不重复绑定仍处于 attached 状态的输出。系统播放器仍通过 `setDisplay(holder)` 管理单个视频层，TextureView 仍通过 SurfaceTexture 生命周期提供单个 Surface。Vout 的设置和回调都在主线程执行；释放时解除监听、detach Vout、释放 MediaPlayer 和 LibVLC，避免 JNI 回调访问已销毁对象。

## 4. 核心模型设计与 ER 关系

LiteTV 当前没有关系数据库实体图。以下 ERD 表示当前内存业务模型与计划新增的运行时播放器关系；`StreamSource`、`PlaybackSession`、`VlcPlayerInstance` 是逻辑实体，不要求首阶段增加持久化表或重构 `Channel`。

```mermaid
erDiagram
    PLAYLIST_CONFIG ||--o{ CHANNEL_GROUP : parsed_into
    CHANNEL_GROUP ||--|{ CHANNEL : contains
    CHANNEL ||--|{ STREAM_SOURCE : has_ordered_sources
    CHANNEL ||--o{ PROGRAM : matched_epg
    PLAYBACK_SESSION }o--|| CHANNEL : tunes
    PLAYBACK_SESSION }o--|| STREAM_SOURCE : plays
    PLAYBACK_SESSION ||--|| VLC_PLAYER_INSTANCE : owns
    VLC_PLAYER_INSTANCE ||--o| MEDIA_ITEM : loads
    VLC_PLAYER_INSTANCE ||--o| VIDEO_SURFACE : renders_to

    PLAYLIST_CONFIG {
        string url_or_local_path
        string source_type
        string cache_path
    }
    CHANNEL_GROUP {
        string name
        boolean built_in_favorites_or_all
    }
    CHANNEL {
        string name
        string tvg_id
        string logo
        string group
        map request_headers
        string catchup_type
        string catchup_source
        string catchup_replace
    }
    STREAM_SOURCE {
        int source_order
        string url
    }
    PROGRAM {
        string title
        long start_time_ms
        long end_time_ms
    }
    PLAYBACK_SESSION {
        int channel_flat_index
        int selected_source_index
        string mode_live_or_catchup
        long catchup_stream_start_ms
        int reconnect_attempt
    }
    VLC_PLAYER_INSTANCE {
        string state
        int buffering_percent
        long current_position_ms
        long duration_ms
        float playback_rate
    }
    MEDIA_ITEM {
        string uri
        map media_options
    }
    VIDEO_SURFACE {
        string type_surface_or_texture
        boolean valid
    }
```

### 4.1 模型责任与边界

- `ChannelRepository` 持有分组列表和扁平频道列表；`ChannelNavigator` 根据扁平索引处理收藏、全部频道和播放列表分组。
- `Channel` 当前以 `List<String> urls` 表达多个播放源，并在 Channel 上保存一份 headers map；解析器/频道业务保持原样。ERD 的 `StreamSource` 是对该列表的概念展开，不在本次新建业务类。
- `EpgManager` 把节目映射到频道 key 并管理缓存；`Program` 有标题和开始/结束时间，不直接持有播放器资源。
- `MainActivity` 当前持有当前频道索引、URL 索引、回看状态、重连次数及 UI 状态。本次不将这些状态迁移到新数据库或播放器。
- `VlcMediaPlayer` 独占一个 LibVLC、MediaPlayer 和当前 Media 生命周期；不得让 `Channel`、EPG 缓存或 View 持有 native 对象。
- `Media`、Surface 和 callback 均为短生命周期资源。切换源时替换 Media，释放旧引用；销毁播放器时释放所有 LibVLC native 对象。
- URL、headers、是否直播/回看由上层决定；播放器实例只负责执行单个媒体请求和报告状态。

## 5. 核心方法设计

新增 `VlcMediaPlayerFactory extends PlayerFactory<VlcMediaPlayer>` 与 `VlcMediaPlayer extends AbstractPlayer`。下表的方法为现有 `AbstractPlayer` 契约及建议的 LibVLC 映射，实施时需以本地 `libvlcjni/libvlc` API 实际版本编译核实。

| 方法 | 入参 | 出参 | 目标与设计 |
|---|---|---|---|
| `createPlayer(Context)` | Android Context | `VlcMediaPlayer` | 使用 Application Context 创建适配器，避免持有 Activity。 |
| `initPlayer()` | 无 | `void` | 建立 LibVLC、MediaPlayer 和 VLC 事件监听器；不发起网络 I/O。 |
| `setDataSource(String, Map<String,String>)` | URL、请求头 | `void` | 保存待播媒体请求；过滤空键/值并复制 map，避免调用方后续修改。 |
| `setDataSource(AssetFileDescriptor)` | AFD | `void` | 兼容抽象契约中的本地 Asset；正确管理 AFD/native Media 引用。IPTV 首测不以此为重点。 |
| `prepareAsync()` | 无 | `void` | 创建 Media、应用解码/缓存/HTTP 选项、`setMedia()` 并调用异步 `play()`；由事件通知准备成功/失败。 |
| `switchDataSource(String, Map<String,String>)` | 新 URL、请求头 | `void` | 复用 MediaPlayer 和已连接的 Vout，替换当前 Media 并播放；忽略旧 Media 残留回调，验证快速连续换台和错误竞态。 |
| `start()` | 无 | `void` | 恢复或启动播放；未准备时不重复创建第二个 MediaPlayer。 |
| `pause()` | 无 | `void` | 调用 LibVLC 暂停并保持 Media、Surface 和当前时间，供 `VideoView` 生命周期及音频焦点使用。 |
| `stop()` | 无 | `void` | 停止当前播放；之后允许重新 `prepareAsync()`。需要与 `reset()`、`release()` 区分。 |
| `reset()` | 无 | `void` | 清除当前媒体和准备/错误/缓冲状态，保留实例与有效 Vout，保证下一次设置数据源可播放。 |
| `isPlaying()` | 无 | `boolean` | 返回 LibVLC 实际播放状态；对象未初始化、暂停或已释放时返回 `false`。 |
| `seekTo(long)` | 位置毫秒 | `void` | 通过 `MediaPlayer.setTime()` 请求 seek；不支持 seek 的直播流安全 no-op。回看主要由上层重建 playseek URL。 |
| `release()` | 无 | `void` | 幂等释放；解除 listener、detach Vout、release Media、MediaPlayer、LibVLC，清空引用。 |
| `getCurrentPosition()` | 无 | `long` 毫秒 | 通过 LibVLC 当前 time；返回异常/负值时规范化为 0，满足现有 HUD/回看计算契约。 |
| `getDuration()` | 无 | `long` 毫秒 | 通过 LibVLC length；直播或未知长度负值规范化为 0。 |
| `getBufferedPercentage()` | 无 | `int` 0–100 | 缓存最近 Buffering 事件百分比并 clamp；无有效数据时返回 0。 |
| `setSurface(Surface)` | Surface 或 null | `void` | 绑定 TextureRenderView Surface；null 时 detach/清理对应 Vout，禁止继续向失效 Surface 输出。 |
| `setDisplay(SurfaceHolder)` | Holder 或 null | `void` | 绑定 SurfaceRenderView 的 Surface 与 Holder；新 Surface 有效后 attach Vout，销毁后 detach。 |
| `setVolume(float,float)` | 左右声道线性音量 | `void` | 将 LiteTV 0..1 音量语义映射到 LibVLC 音量标度；核实 VLC 标度及双声道行为，静音必须为 0。 |
| `setLooping(boolean)` | 是否循环 | `void` | LiteTV IPTV 主流程不使用循环。首阶段明确保持关闭；若抽象契约需要实际循环，再用 EndReached 重播并补测试。 |
| `setOptions()` | 无 | `void` | 应用初始化后选项（音量、循环、速度等）；不可在此隐式重复启动播放。 |
| `setSpeed(float)` / `getSpeed()` | 倍速 / 无 | `void` / `float` | 使用 `MediaPlayer.setRate()` / `getRate()`；若 LibVLC 拒绝倍速，返回实际速度并保持普通速度默认。 |
| `getTcpSpeed()` | 无 | `long` | 复用现有 `PlayerUtils.getNetSpeed()` 的统计口径；它是设备级流量估计，不作为流级诊断结论。 |
| `setPlayerEventListener(listener)` | `PlayerEventListener` | `void` | 继承基类实现；所有事件须在对象未释放时派发。LibVLC 默认事件派发在 Android 主线程。 |

### 5.1 LibVLC 事件到 LiteTV 状态的映射

| LibVLC 信号 | LiteTV 回调 | 约束 |
|---|---|---|
| 首次 `Playing` | `onPrepared()`，随后 `onInfo(MEDIA_INFO_RENDERING_START, 0)` | 每个 Media 仅触发一次。 |
| `Buffering` 百分比 `< 100` | `onInfo(MEDIA_INFO_BUFFERING_START, percent)` | 首次准备期与播放中再缓冲都要正确覆盖。 |
| `Buffering` 达到 `100` / 恢复 `Playing` | `onInfo(MEDIA_INFO_BUFFERING_END, percent)` | 避免在同一恢复过程中重复通知。 |
| `EncounteredError` | `onError()` | 仅报告；备用 URL 和重连仍由 MainActivity 决策。 |
| `EndReached` | `onCompletion()` | 回看结束返回直播的现有行为需保留。 |
| `Vout` | 输出诊断日志 | 记录输出窗口、vout 数量与当前视频轨 codec、尺寸、SAR、帧率。 |
| `setVideoWindowSize(width,height)` | Surface / Texture 窗口尺寸 | 同步到 `IVLCVout.setWindowSize()`，重置默认 aspect ratio / scale。 |
| `ESAdded` / `ESSelected` | 日志诊断 | 记录音轨数、默认选中轨和音轨 codec/描述；首阶段不新增 UI。 |

### 5.2 媒体选项与设备适配

- Media URL 保持原始 URL，不做未经验证的重写；HTTP 用户代理、Referer 等请求头由适配器转成当前 LibVLC SDK 支持的 Media 选项。
- AAR 与 ARMv7 APK 检查已通过：包含 `armeabi-v7a/libvlc.so`、`libvlcjni.so`、`libc++_shared.so`。设备运行时 ABI 与播放仍待盒子确认。
- `DECODE_AUTO` 遵循 LibVLC Android 默认策略；`DECODE_HARDWARE` 优先 `mediacodec_ndk` 并保留通用 decoder fallback；`DECODE_SOFTWARE` 使用 VLC Android 关闭硬件加速偏好的 `:codec=all` 行为。三者都不保证严格硬解/软解独占。
- `tunneling` 是 Media3 专属设置，没有 LibVLC v3 等价项；已从电视端和 Web 设置移除。
- 起始缓存策略优先采用所选 LibVLC 版本的 Android 默认 Media 选项，与 VLC Android 的同版本行为做对照；不直接把 ExoPlayer 的 12 秒 LoadControl 缓冲照搬到 VLC。若起播/稳定性不满足，再以固定频道对比不同网络缓存值。
- 无声频道优先记录 VLC MediaPlayer 的音轨列表、当前选中音轨、音频输出状态和 codec。默认音轨选择行为先不覆盖；若音轨存在但没有输出，再单独测试 audio track 选择、音频输出格式/透传及音画同步。

## 6. 修改范围与代码文件设计

### 6.1 预计新增

| 文件 | 设计职责 |
|---|---|
| `player/src/main/java/xyz/doikki/videoplayer/vlc/VlcMediaPlayer.java` | 实现 `AbstractPlayer`；持有 LibVLC/MediaPlayer/Media；处理选项、事件、Surface 和释放。 |
| `player/src/main/java/xyz/doikki/videoplayer/vlc/VlcMediaPlayerFactory.java` | 创建 `VlcMediaPlayer`，封装工厂入口。 |
| `app/src/test/java/com/cabletv/player/player/VlcPlayerOptionsTest.java` | 测试解码设置、headers 选项、音量映射、缓冲百分比和边界值。 |
| `app/src/androidTest/java/com/cabletv/player/player/LibVlcPlaybackSmokeTest.java` | 设备侧 smoke test；使用测试 HTTP 媒体确认 native 加载、音视频事件与 Surface 输出。 |

### 6.2 预计修改

| 文件 | 变更 |
|---|---|
| `player/build.gradle` | 使用 `org.videolan.android:libvlc-all:3.7.7`；Media3 runtime 依赖已删除。 |
| `app/src/main/java/com/cabletv/player/ui/MainActivity.java` | 将工厂从 `ExoMediaPlayerFactory` 切换到 `VlcMediaPlayerFactory`；频道、回看和 UI 流程保持不变。 |
| `app/src/main/java/com/cabletv/player/ui/SettingsPanel.java`、`settings_panel.xml`、Web `index.html` | 移除无 LibVLC 等价项的 tunneling 控件，并更新解码模式文案。 |
| `app/src/test/java/com/cabletv/player/player/PlaybackSettingsTest.java` | 将 ExoPlayer codec-selector 断言改为 LibVLC 配置映射测试，保留设置持久化和默认行为测试。 |
| `app/src/test/java/com/cabletv/player/player/ExoBufferingConfigTest.java` | Exo 专属 LoadControl 测试已删除；缓存值与 buffering 百分比边界由 `VlcPlayerOptionsTest` 覆盖。 |
| `player/src/main/java/xyz/doikki/videoplayer/exo/*` | 已删除 Exo 实现；Android MediaPlayer fallback 与当前 UI 无关的公共 `AbstractPlayer` 契约保留。 |
| `build.gradle`、模块 Gradle 文件和 `gradle/wrapper/gradle-wrapper.properties` | 升级到 AGP 8.9.1 / Gradle 8.11.1 / compileSdk 36，以满足 AAR 元数据；minSdk 21、targetSdk 34 不变。 |
| `THIRD-PARTY-NOTICES.md`、`licenses/LGPL-2.1-LibVLC.txt` | 添加 LibVLC 3.7.7 LGPL-2.1 来源说明与许可证正文。 |
| `app/proguard-rules.pro` | 仅在 R8 release 构建证明需要时增加 LibVLC keep rules；先检查 AAR 自带 consumer rules，避免无根据的广泛 keep。 |

无需改动：`Channel`、`ChannelGroup`、`ChannelRepository`、`M3uParser`、`EpgManager`、`CatchupUrlBuilder`、`ChannelNavigator`、`rtp2httpd`。若具体实测暴露模型契约缺口，再另作设计和评审。

### 6.3 依赖版本选择

已选用 `org.videolan.android:libvlc-all:3.7.7`。AAR 完整性检查通过，含 ARMv7 native 库；debug/release APK 也均已核验包含 `libvlc.so`、`libvlcjni.so` 和 `libc++_shared.so`。AAR 元数据要求 compileSdk 36，因此构建工具升至 AGP 8.9.1 / Gradle 8.11.1；minSdk 21 和 targetSdk 34 保持不变。

## 7. 实施计划

1. **依赖与兼容性预检**：已完成 LibVLC 3.7.7 AAR/POM、ARMv7 native entries、minSdk 和 LGPL 检查；AAR 的 compileSdk 36 要求通过构建工具升级满足。
2. **适配器骨架**：已新增 `VlcMediaPlayerFactory` 和 `VlcMediaPlayer`，实现 `AbstractPlayer` 及 native 资源释放。
3. **事件与 Surface 接线**：已实现 VLC 播放/暂停/错误/结束/缓冲/音轨事件映射以及 Surface/Texture attach/detach；设备侧表现待盒子验收。
4. **媒体选项与换源**：已实现常用 HTTP headers、解码偏好、1500 ms 缓存基线、换源时清除旧事件监听。LibVLC v3 对除 UA/Referer 外的通用 header 只记录 warning，不支持透传。
5. **切换 LiteTV 工厂**：已完成。MainActivity 使用 LibVLC；频道 UI、EPG、回看和重连保持原样，电视与 Web 设置不再展示 Media3-only tunneling 选项。
6. **盒子验证与调参**：在有线网络、固定 M3U 和固定 VLC APK 版本下逐频道对照。先记录不加额外 VLC options 的基线，再一次只改变一个参数。
7. **依赖瘦身**：已移除 Media3 runtime 依赖与 Exo 实现；debug/release ABI split 均构建通过。
8. **交付**：输出 ARMv7 debug/release APK，并完成 ABI、签名和 R8 打包检查。目标盒子实测尚未完成，不能据此宣称 4K 已全部修复。

## 8. 打包与测试计划

### 8.1 自动化验证

- `./gradlew testDebugUnitTest`：全量 292 项通过，包括播放器选项和解码配置测试。首次全量运行前需从 Maven Central 缓存 Robolectric 的 Android 7/8 stubs。
- `./gradlew :player:assembleDebug :app:assembleDebug`：验证模块编译和 debug 打包。
- `./gradlew :app:dependencies`：确认只有预期版本的 LibVLC/AndroidX 依赖，没有版本冲突或意外引入 VLC Android App/Medialibrary。
- 检查 release R8：LibVLC native 方法与事件监听可用；若有问题按 AAR consumer rules 或最小 keep rules 修复。
- `./gradlew :app:assembleRelease`：验证 shrink/资源压缩后的正式 APK。签名只使用现有 LiteTV 签名配置，不改用户 keystore。
- `unzip -l <apk>` 或 `apkanalyzer`：检查 APK 有 `lib/armeabi-v7a/` 下 LibVLC 所需全部 native `.so`；若发布 ABI split，还应实际生成并安装 ARMv7 split。

### 8.2 小米盒子实机验证

待执行。记录设备 `ro.product.cpu.abi`、系统 API、APK ABI、LibVLC 与 VLC Android app 版本、网络接入方式、播放源 URL 标识和测试时间。测试期间保持电视盒子有线连接，M3U、HTTP 地址与 VLC 对照组相同。

| 场景 | 验证点 |
|---|---|
| 有线 1080p/H.264 + AAC/常见音频 | 待执行：首帧、画面连续性、音量、换台和暂停/恢复。 |
| 用户已知可播与卡顿的每类 4K 样本 | 待执行：分辨率/编码/帧率、硬解状态、慢动作/掉帧、音画漂移，并与 VLC App 对照。 |
| 已知无声频道 | 待执行：音轨数量、当前轨 ID/描述、audio codec、输出状态及 VLC 选轨对比。 |
| 1080i/隔行视频与 4:3 视频 | Surface/Texture 两种输出、画面比例、去隔行/缩放、黑屏恢复。 |
| URL 带 UA/Referer 或 VLC option | 请求头准确传递，不影响普通 URL。 |
| 多 URL 频道 | 手动切源、自动 failover 顺序、重试状态提示、无陈旧事件误触发。 |
| Catch-up | 节目启动、播放时间计算、拖动/左右 seek 生成新 playseek URL、播完/按键返回直播。 |
| 系统中断 | Settings overlay、Home/返回前后台、onPause/onResume、Surface destroy/recreate、音频焦点丢失和恢复。 |
| 故障恢复 | 暂停 NAS HTTP 服务再恢复、连接短断、错误后退避、Activity 退出时 JNI 资源释放。 |

如系统或 SDK 可可靠提供 dropped-frame 统计，则记录；否则不把设备级 TCP 网速或主观“看起来流畅”冒充为精确解码 FPS。至少保存相同样本 VLC 与 LiteTV 的现场记录及 logcat。

### 8.3 验收标准

- 待盒子验收：安装并运行 `armeabi-v7a` APK；确认没有 `UnsatisfiedLinkError` 或 native crash。
- 频道列表、换台、备用源、EPG、回看、遥控器、前后台和 HUD 功能不回归；盒子实测待执行。
- 用户提供的无声频道有声音；无法出声的例外必须能从音轨/codec 日志定位，而不是静默失败。待盒子实测后判定。
- 目标 4K 样本在同条件下明显达到 VLC App 的稳定性和同步表现；待盒子实测后判定。
- release APK 的 ABI 和 native `.so` 经检查，R8 后能播放；交付物包含适用的开源许可证 notices 与源码获取说明。

## 9. 主要风险与决策点

| 风险 | 处理方式 |
|---|---|
| AAR 与盒子已安装 VLC App 的 LibVLC 版本不同 | 记录两边版本；优先同主版本对照。版本差异可解释行为时再对齐，不盲目追最新版。 |
| 32 位 ABI 缺少某个 native 库 | AAR 和 release APK 均已检查包含 ARMv7 LibVLC native 库；盒子安装验证待执行。 |
| Surface / Texture 接入路径与 VLC Android 不同 | 当前对无字幕 Surface 场景明确使用 GLES vout 并同步窗口尺寸；本轮盒子复测确认画面比例和性能，必要时再实现透明字幕 Surface 并启用 android-display。 |
| Exo 与 LibVLC 解码设置语义不相等 | 已映射为 LibVLC 自动、优先 MediaCodec 和默认 decoder list；文案避免声称硬件或软件独占。 |
| `tunneling` 无等价选项 | 已从电视和 Web 设置中移除 Media3 专属开关；旧配置不再读取。 |
| 切源期间旧事件迟到或旧 Media 未释放 | 换源时先移除 listener 并停止旧媒体，装入新 Media 后重新监听；快速换台和 Surface 竞争仍待盒子测试。 |
| 4K 仍卡顿或无声 | 记录 codec、硬解、音轨、vout、同步和缓存选项；先比较与 VLC App 实际参数，再决定是否需要自定义 LibVLC build。 |
| LibVLC LGPL 与 APK 分发义务 | 检查 AAR 中 LICENSE/NOTICE 和使用说明；不把 VLC Android GPL UI 或代码复制进 LiteTV。 |

## 10. 实施交付与验证结果

- 在 LiteTV fork 的 `feat/libvlc-player` 分支新增 LibVLC 工厂与 `AbstractPlayer` 适配器，并切换播放页工厂。
- 已移除 ExoPlayer/Media3 播放实现和依赖；保留 Android MediaPlayer fallback 类。
- 已移除无 LibVLC 等价实现的 tunneling 开关；频道列表、EPG、回看和重连业务不变。
- `testDebugUnitTest`：292 项通过，0 失败、0 错误。
- `assembleDebug` 与 `assembleRelease`：四种 ABI split 均成功；release 经 R8 shrink。
- ARMv7 APK：`app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk`（约 27 MB）和 `app/build/outputs/apk/release/app-armeabi-v7a-release.apk`（约 21 MB）。两者含 `libvlc.so`、`libvlcjni.so`、`libc++_shared.so` 和 `libconceal.so`；Manifest `minSdk=21`、`targetSdk=34`。
- release 签名验证通过。本次验证 APK 使用本机 Android debug keystore 签名，只能作为测试包；实际发布必须用用户自己的 release keystore 重建。
- `:app:dependencies --configuration releaseRuntimeClasspath` 确认包含 `libvlc-all:3.7.7`，不再包含 Media3/ExoPlayer。
- 初次打包阶段未连接设备；2026-12-06 用户已完成 ADB 鉴权并提供卡顿期 logcat。新一轮 APK 尚未安装到盒子，播放对照待用户复测。

## 11. 实施状态与限制

- `VlcMediaPlayer` 实现播放、暂停/恢复、停止/释放、换源、seek、速度/音量、缓冲状态回调、音视频轨道诊断日志、窗口尺寸同步和 Surface 生命周期；当前使用 GLES vout。
- 网络缓存初值为 1500 ms；实机对比后再调，不照搬 ExoPlayer 的 12 秒 LoadControl。
- Auto 使用 LibVLC Android 默认策略；硬件模式优先 `mediacodec_ndk` 并保留 VLC codec fallback；软件模式采用 VLC Android 关闭硬件加速时的 `:codec=all` 行为。因此 UI 使用“优先硬件”文案，不声称硬件独占；LibVLC 3 的软件模式也不是绝对软件解码保证。
- LibVLC v3 通过媒体选项支持 `User-Agent` 与 `Referer`。通用额外 HTTP headers 没有对应 Media API，适配器会对不支持的 header 名写 warning log，不会静默声称其生效。
- 实机上的连续换台、4K 解码/同步、音轨选择及前后台 Surface 重建仍需在小米盒子 4S Max 上验证；本地构建不能替代该验收。
- 为满足 LibVLC AAR 的 `minCompileSdk=36`，构建升级到 AGP 8.9.1/Gradle 8.11.1/compileSdk 36；应用 targetSdk 和 minSdk 均未改变。`gradle.properties.example` 增加 AndroidX 开关和 3 GB Gradle heap，以支持打包大型原生库。

## 12. 小米盒子 4K 日志后的适配调整（2026-12-06）

用户确认盒子上的 VLC Android 为 3.6.3；本轮不把播放器版本差异或 `rtp2httpd` 队列作为优先修改对象。

### 12.1 日志结论

- 设备日志报告 Android 9 / API 28、`armeabi-v7a`。
- LiteTV 的 LibVLC 识别到 AAC 双声道 48 kHz，并选中了音轨。
- 4K 视频进入 `OMX.amlogic.hevc.decoder.awesome`，输出格式变更到 3840×2160；随后 Amlogic 解码输出 PTS 持续推进。该证据说明硬解在工作，但不证明解码帧已正确呈现在屏幕上。
- 同一启动区间出现 `can't get Subtitles Surface`、`window request ... not implemented`，与 LiteTV 仅传入视频 Surface、却注册 Android display 布局 listener 的接线方式相符。
- 日志里的 MediaCodec 初始化警告之后仍进入 3840×2160 并持续输出，当前不足以判定它是冻结的根因。
- `dumpsys media.codec` 在该盒子不可用；现有 logcat 已包含厂商 MediaCodec 初始化和帧输出信息。

### 12.2 本轮实现

- 无字幕 Surface 的 LiteTV 输出明确调用 `IVLCVout.attachViews()`（不传布局 listener），使用 LibVLC 文档定义的 GLES vout，避免走要求独立字幕 Surface 的 android-display listener 路径。
- `AbstractPlayer` 新增默认空实现的窗口尺寸回调；SurfaceView / TextureView 将可用窗口宽高及尺寸变化通知播放器。
- LibVLC 适配器将尺寸同步到 `IVLCVout.setWindowSize()`，并显式恢复默认 aspect ratio / scale，让 LibVLC 在完整窗口内按视频比例显示。
- 增加 `LiteTV-VLC` 诊断日志，记录窗口尺寸、vout 数、所选视频轨 codec、宽高、SAR、帧率及音轨信息。
- 这轮仍使用 LibVLC 3.7.7，网络缓存保持 1500 ms；未改动 M3U、RTP2HTTP 或流服务。

### 12.3 构建与盒子复测

- `./gradlew :app:assembleDebug` 构建成功。
- ARMv7 Debug APK：`app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk`，包含 `libvlc.so`、`libvlcjni.so`、`libc++_shared.so`、`libconceal.so`；Manifest `minSdk=21`、`targetSdk=34`。
- 本轮只执行 APK 编译和打包，未在盒子上安装或播放；4K 流畅度和画面比例需用户实机复测。
- 复测时重点检查旧的 `can't get Subtitles Surface` / `window request ... not implemented` 是否消失，以及 `Video output` / `Video output window` 日志尺寸是否等于盒子可用播放区域，并记录同一 4K 源的画面是否铺满且无裁切。

## 13. 第二份卡顿日志与双 Surface 输出调整（2026-12-06）

### 13.1 `litetv-4k-logcat-2.txt` 结论

- 日志约 40 KiB、330 行，时间范围 20:19:46–20:21:58；用户当时的过滤条件没有包含 `AmlogicVideoDecoderAwesome`，因此日志没有记录持续解码帧的输出情况。
- 20:19:46 与 20:20:24 的 LiteTV 视频轨记录为 H.264；20:21:07 与 20:21:58 才记录到 HEVC。20:21:58 片段显示 Amlogic HEVC OMX 解码器开始实例化并分配缓冲区，但日志在初始化过程中结束。不能据此声称捕获了两个完整 4K 频道的解码过程。
- 分辨率和 Surface 窗口均记录为 1920×1080，符合盒子当前显示区域；用户也确认画面不适配问题已解决。
- `libvlc window: request 0/1/3 not implemented` 在先前 GLES 路径下仍出现。该日志没有包含逐帧解码 tag，不能区分当前静帧是输入/解码停止还是帧未送到屏幕。
- `rtp2httpd` 当前队列和网页播放器对照可用于排除服务端队列压力，但无法诊断 LiteTV 的本地 vout/surface 输出。

### 13.2 当前源码调整

- `SurfaceRenderView` 改为持有视频 `SurfaceView` 与透明字幕 `SurfaceView` 两个同尺寸 Surface；两者就绪后才 attach。
- LibVLC 适配器通过 `setVideoSurface()`、`setSubtitlesSurface()` 和 `attachViews(layoutListener)` 请求与 VLC Android 一致的 Surface/字幕输出路径，并启用视频轨；TextureView 备用路径继续走 GLES。
- `onNewVideoLayout` 记录原始帧尺寸、可见区域、SAR 和窗口尺寸，并更新 LiteTV 的画面测量；空尺寸会清除旧的画面比例，避免换台沿用前一频道尺寸。
- `IRenderView.onResume()` 重新绑定活动中的视频与字幕 Surface，避免将渲染视图包装成 FrameLayout 后绕过 `VideoView` 原有 SurfaceView 恢复分支。
- 调整后需在盒子日志确认 `Attached LibVLC android-display`、有效的 `LibVLC video layout` 尺寸及 vout count，并采集 `AmlogicVideoDecoderAwesome` 的持续帧日志，以确认画面冻结落在解码还是显示阶段。

### 13.3 本轮打包

- `./gradlew :app:assembleDebug` 成功。
- ARMv7 Debug APK：`app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk`，含 ARMv7 LibVLC 原生库，`minSdk=21`、`targetSdk=34`。
- 未在盒子上安装或播放；修复效果待实机复测。
- A/B 对照可用 VideoLAN 官方 VLC Android 3.7.2 ARMv7 APK；官方 Android 源码该版本使用 LibVLC 3.7.8。注意 app version 与 LibVLC SDK version 是不同编号。

## 14. LibVLC 版本对齐与最终测试包（2026-12-06）

- VideoLAN 官方 VLC Android 3.7.2 的源码配置使用 LibVLC 3.7.8；为排除核心版本差异，本轮 LiteTV 依赖从 3.7.7 对齐到 `org.videolan.android:libvlc-all:3.7.8`。Maven Central 上的 3.7.8 AAR 已确认可获取。
- `README.md` 与 `THIRD-PARTY-NOTICES.md` 已更新为 3.7.8。
- 重新执行 `./gradlew :app:assembleDebug` 成功；ARMv7 Debug 包包含 LibVLC 原生库，目标设备 ABI 与 minSdk 兼容。此包尚未在电视盒上实测。
- 当前对照条件：LiteTV 与 VideoLAN VLC Android 3.7.2 使用相同 LibVLC 3.7.8；UI、Surface 接线和输出策略仍由各自应用实现。

## 15. 用户实机复测与 Release 包（2026-12-06）

### 15.1 完整 logcat 复测结论

- 用户反馈多个 4K 频道已经可以流畅播放。
- 完整日志覆盖 21:03:02–21:09:20；LiteTV 至少经历 H.264 和多次 HEVC 频道输出。LibVLC 布局回调报告 HEVC 视频为 3840×2160，窗口为 1920×1080。
- Amlogic 解码日志在 297 个活动秒内记录 14,161 个输出帧，中位数约 50 帧/秒；无 `AndroidRuntime` 崩溃、ANR 或 `LiteTV-VLC` 错误。
- 少量 `OMX` 不支持扩展参数、切台时 Surface 断开、VLC window request 和 TS discontinuity 记录没有伴随持续解码中止；用户实测播放流畅，暂不作为阻塞项。

### 15.2 ARMv7 Release 构建与签名

- `./gradlew :app:assembleRelease` 使用 R8 与资源压缩成功。
- 由于本地没有配置 LiteTV 发布 keystore，当前 Release 构建由本机 Android debug keystore 签名。该包可用于本机安装验证，不作为正式分发签名包；最终发布需使用用户自己的发布密钥重建。
- ARMv7 APK 已复制到源码根目录：`LiteTV-1.0.0-armeabi-v7a-release.apk`。仓库 `.gitignore` 忽略 `*.apk`，因此该本地交付包不进入 Git 提交。
- 本节记录 Release 构建结果；源码提交、tag 与远程推送状态以第 16 节为准。

## 16. Release 首次启动崩溃修复（2026-12-06）

### 16.1 根因证据

- 在盒子上复现 Release 启动后，logcat 报 `FindClass(org/videolan/libvlc/interfaces/IMedia$Track) failed`，紧接着 `JNI_OnLoad` 返回 `JNI_ERR`，进程退出。
- `libvlcjni` 的 `JNI_OnLoad` 源码在初始化时以固定二进制类名查找 `IMedia$Track` 等 LibVLC wrapper 类型；R8 的 `app/build/outputs/mapping/release/usage.txt` 明确列出 `IMedia$Track` 被裁剪。
- LibVLC 3.7.8 AAR 未提供 consumer ProGuard rules，因此 Release minify 会删除 native 代码按名字引用的类。这是此次闪退的直接原因。

### 16.2 修复与复核

- `app/proguard-rules.pro` 对 `org.videolan.libvlc` Java wrapper 类、接口及成员增加 keep 规则，保留 JNI_OnLoad 的固定名称查找契约。
- 重新构建 Release 后，`usage.txt` 不再裁剪 `IMedia$Track`，`mapping.txt` 保持原始二进制类名。
- 已将修复后的 ARMv7 Release 包覆盖到源码根目录，并通过 `adb install -r` 安装到盒子；启动后进程保持存活，logcat 未再出现 `FindClass(...IMedia$Track) failed` 或 `JNI_ERR`。
- 该修复包仍使用 Android debug keystore 签名；正式分发仍需使用 LiteTV 发布 keystore 重建。
- 修复提交与 `v1.0.0-rc2` tag 已在本地创建。推送到 GitHub 因本机没有可用的 HTTPS/SSH 凭据而失败；远端未收到该分支和 tag。

## 17. VLC fork 发行版本标识（2026-12-07）

- 官方更新清单当前记录 `versionName=1.7.0`、`versionCode=13`；LiteTV 的 `UpdateManifest.isNewerThan()` 使用整数 versionCode 比较，而不按 versionName 排序。
- VLC fork 的默认 `versionName` 设置为 `3.0.0-vlc`，`versionCode` 设置为 `30000`。该值高于当前官方版本 code，官方 1.7.0 不会被 LiteTV 判断为可用升级。
- Release 命令行同样显式传入两个版本参数；已生成源码根目录 ARMv7 Release APK，并从 APK manifest 确认版本字段。
- 后续 VLC fork 的任何自更新包都必须使用高于 30000 的 versionCode；versionName 仅用于显示，不能替代 code 隔离。

## 18. Android 6 小米电视的双 Surface 启动崩溃（3.0.1-vlc）

- 设备：MiTV4-ANSM0，Android 6.0.1（API 23），armeabi-v7a。已有 M3U 配置时，冷启动自动播放可复现 3.0.0-vlc 的闪退。JNI 正常加载后，主线程在 `AWindow.attachViews() → SurfaceHelper.setSurface() → AWindow.onSurfaceCreated()` 抛出 `IllegalArgumentException: invalid state`，与第 16 节的 R8/JNI 故障无关。
- LibVLC 3.7.8 的两个 raw Surface helper 都提前报告就绪。第一路注册时就把 `AWindow` 推到 READY；第二路注册又进入只允许 ATTACHED 状态的回调，因此抛异常。
- LiteTV 向 LibVLC 一起交付视频和透明字幕 `SurfaceView`：先调用 `setVideoView()` 和 `setSubtitlesView()`，再 `attachViews(layoutListener)`。LibVLC 此时只有在两个实际 Surface 都注册后才进入 READY。保留 android-display 输出、画面尺寸和字幕层，TextureView 仍使用单 Surface/GLES；不改 LibVLC 版本、解码选项、网络或 M3U 加载逻辑。
- R8 ARMv7 Release 已构建，`versionCode=30001`，已核验 Android 6 需要的 v1 签名。当前构建密钥与 3.0.0-vlc 不同，调试没有通过 ADB 覆盖、卸载或清除旧版的配置；使用独立应用 ID `com.cabletv.player.vlctest` 的同代码 Release 在电视上验证。
- 使用本地生成的 M3U 与无声测试片段重复冷启动、切换片源和 Home → 返回，未再触发该崩溃，日志有 720p H.264 及 3840×2160 HEVC 的视频布局、选中的视频轨和 `voutCount=1`；回退到 TextureView 也能启动 GLES 输出。
- 最终重启了已经配置了 M3U 的并存测试版：日志显示 3840×2160 布局、Amlogic HEVC 硬解进入 Executing，且选中了音轨，进程保持运行。日志不能替代实际观感，长时间播放、音画同步及原 Android 9 盒子的 4K、切台、画面比例仍需回归。
