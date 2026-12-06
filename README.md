# 猫跳网络音乐 · Cat Jam × Net Music

**简介**：把 cat_jam 的「听歌点头」接到网络音乐机上——只要音乐机在放歌，附近的猫就会跟着真实节拍摇头；音乐机方块、女仆音乐背包、精妙背包、播放列表的便携式播放器全都认，纯客户端安装，服务端不用动。

让 [cat_jam](https://github.com/shmove/cat_jam) 里的猫，跟着 [网络音乐机 Net Music](https://github.com/TartaricAcid/NetMusic) 放的音乐点头。

- Minecraft **1.21.1** / NeoForge **21.1.x**
- 硬前置：`cat_jam` 1.3.1+、`netmusic` 1.5.2+
- 可选：`net_music_list`（网络音乐机：播放列表）2.x，装上后便携式播放器也会让猫跳舞
- **纯客户端**模组，服务端不用装

**标签**：`Minecraft` · `NeoForge` · `1.21.1` · `客户端模组` · `cat_jam` · `网络音乐机` · `Net Music` · `BPM 识别` · `音乐节拍` · `女仆` · `精妙背包` · `播放列表` · `点头动画`

> **本版本（1.0.0）不支持大喇叭。** 大喇叭放的是网络电台，节奏一直在变、还夹着人声和音效，
> 识别出来的 BPM 经常是错的，与其让猫跟着乱跳，不如明确跳过。现在只对音乐响应：
> 音乐机方块、女仆音乐背包、精妙背包音乐播放、便携式播放器。

## 发布位置

| 平台 | 链接 |
| --- | --- |
| GitHub（源码 / 问题反馈） | https://github.com/ytbetafish/Cat_Jam-NetMusic |
| GitHub Release 1.0.0（jar 下载） | https://github.com/ytbetafish/Cat_Jam-NetMusic/releases/tag/1.0.0 |
| Modrinth | https://modrinth.com/mod/cat-jam-netmusic |
| CurseForge | 项目页审核中，通过后在此补链接（作者后台：https://authors.curseforge.com/#/projects/1839125） |
| MC百科 | 待投稿 |
| Nexus Mods | 待建页 |

前置模组：[cat_jam](https://modrinth.com/mod/cat-jam) · [Net Music](https://modrinth.com/mod/net-music) · [Net Music: Play List](https://modrinth.com/mod/net-music-play-list)

## 效果

| 场景 | 行为 |
| --- | --- |
| 音乐机（方块）插 CD 放歌 | 3.46 格内、已驯服且坐着/趴着的猫跟着节拍摇头 |
| **女仆音乐背包**（Touhou Little Maid 兼容） | 猫围着放歌的女仆点头，女仆走动时跟着走 |
| **精妙背包音乐播放**（Sophisticated Backpacks 兼容） | 猫围着放歌的玩家点头 |
| **便携式播放器**（网络音乐机：播放列表 / Net Music: Play List 附属） | 猫跟着随身听歌的玩家点头，边走边听也跟得上 |
| 一首歌放完 / 方块被拆 / 实体消失 / 退出世界 | 猫自然停下，不会卡在「永远点头」状态 |

节拍不是写死的：模组会读 NetMusic 解码出来的 PCM，实时估这首歌的 BPM，锁定后按真实速度点头，并把相位对齐到拍点上。换歌时还会沿用同一个播放者上一次的 BPM 顶一下，避免每首歌开头都要退回默认速度。

锁定之后也**不是一锤定音**：每秒用 4 秒滑动窗口重算一次，节拍确实变了（连续 3 次吻合、且偏得超过 6% 或 4 BPM）猫就跟着变速。连播不停换歌的歌单因此能跟上；普通单曲不会因为一句插话就乱抖。

## 实现思路

**不做「一个声音类一个 mixin」，而是在声音引擎层面统一监测。** 这是参考
[Extreme Sound Muffler](https://github.com/LeoBeliik/ExtremeSoundMuffler) 的做法：
它也是盯住 `SoundEngine.play(SoundInstance)` 来认识全部声音，而不是逐个模组适配。

1. `SoundEngine.play(SoundInstance)` 的 `HEAD`：凡是来自 `com.github.tartaricacid.netmusic.*`
   的流式声音（音乐机、女仆背包、精妙背包……），以及附属模组
   `com.gly091020.netMusicListNeoforge.sounds.*` 的声音（便携式播放器、播放器实体、末影音乐机），
   都登记下来。类名里带 `Megaphone` 的声音（大喇叭）直接跳过。
2. `play` 里唯一一次 `SoundInstance#getStream` 用 `@WrapOperation` 包一层 `TapAudioStream`，
   抄一份 PCM 给节拍分析。这里用 MixinExtras 的 `@WrapOperation` 而不是 `@Redirect`，
   是为了和别的同样动这里的声音模组（比如 ESM 自己也挂在这里）共存。
3. **锚点靠字段类型反射**，不写死类名：声音类里只要有 `BlockPos` 字段就按方块注册，
   有 `Entity`（含 `EntityMaid` 这类子类）字段就按实体 id 注册，并按类缓存反射结果。
   目前这些类正好都能命中：
   - `NetMusicSound` → `BlockPos pos`
   - `MaidNetMusicSound` → `EntityMaid maid`
   - `NetMusicBackpackSound` → `Entity entity`
   - `PlayerNetMusicSound`（便携式播放器）→ `Player player`
   - `PlayerEntityNetMusicSound` → `Entity entity`；`EnderPlayerNetMusicSound` → `BlockPos pos`
   - 附属模组 4.x 起便携式播放器更名为 `RingerSound`（`PlayerNetMusicSound` 已删除）：
     识别按「已知类名表 + 名字里的 Portable/Ringer 特征」两层判断，老版本装回来也照样能认。
4. **第一次真的读到音频数据**时才 `cat_jam.addMusicSource(...)`。NetMusic 会先缓冲约 4 秒，
   提前注册会让猫对着还没响的方块点头。
5. `TempoEstimator`：10 ms 短时能量 → 对数差分得到 onset → 减局部均值 → 最近 6 秒的自相关
   找 60–200 BPM 的峰 → 连续两次一致才锁定。锁定后用 `secondsUntilNextBeat()` 算相位 offset，
   重新 `addMusicSource`，让第一下点头落在拍子上。
6. **锁定后继续追踪**：每秒用 4 秒窗口再算一次，新节拍连续 3 次吻合、且比当前值偏 >6%/4 BPM
   才换（中间还有 2 秒冷却），BPM 变了就重新登记一次 Disc，猫跟着变速。
7. 生命周期用官方的 `SoundManager.isActive(SoundInstance)` 判断，声音一停就 `removeMusicSource`。

```
SoundEngine.play ── HEAD ──► SoundWatcher（是不是 netmusic 的流式声音？）
      │                            │
      └─ getStream ─ WrapOperation ┴─► TapAudioStream ─► TempoEstimator
                                                      │
                                        cat_jam.addMusicSource(pos / entityId, Disc)
```

## 配置

`config/catjam_netmusic-client.toml`（游戏内 Mod 列表 → Config 也能改）

| 键 | 默认 | 说明 |
| --- | --- | --- |
| `sources.enable_music_player` | `true` | 音乐机是否让猫跳舞 |
| `sources.enable_entity_sources` | `true` | 女仆背包 / 精妙背包等实体音源是否让猫跳舞 |
| `sources.enable_portable_player` | `true` | 便携式播放器（网络音乐机：播放列表附属）是否让猫跳舞 |
| `rhythm.auto_bpm` | `true` | 自动识别 BPM；关掉就只用 `fallback_bpm` |
| `rhythm.track_live_tempo` | `true` | 锁定后继续追踪节拍变化（连播歌单）；关掉只认第一次锁定的速度 |
| `rhythm.min_bpm` | `60` | 允许相信的最低速度；低于它的分析结果直接丢弃（30–150） |
| `rhythm.max_bpm` | `200` | 允许相信的最高速度；高于它的分析结果直接丢弃（90–400） |
| `rhythm.fallback_bpm` | `100` | 识别锁定前 / 关闭自动识别时用的 BPM（30–300） |
| `rhythm.nod_pattern` | `"xX"` | cat_jam 的点头图案：`X` 正常点头、`x` 轻点头、`_` 停顿；长度即循环长度 |
| `debug.log_sound_detection` | `false` | 打开后把「抓到哪个声音、锚点是什么、锁到多少 BPM」写进 `logs/latest.log`，用来排查猫不跳舞 |

两种改法：游戏里 **Mod 列表 → Cat Jam x Net Music → 配置**（NeoForge 按上面的 spec 自动生成界面，每一项都有中文名称，鼠标悬停能看到这一项具体作用；改完即时生效）；或者直接编辑 `config/catjam_netmusic-client.toml`，保存后重启游戏。第一次启动会自动生成带注释的默认文件。

## 构建

需要 **JDK 21**。

```powershell
# 1. 把两个前置 jar 放进 libs/（默认从 %USERPROFILE%\.minecraft\mods 拷）
powershell -ExecutionPolicy Bypass -File scripts/setup-libs.ps1 -ModsDir "$env:USERPROFILE\.minecraft\mods"

# 2. 构建
.\gradlew.bat build

# 3. 产物
# build/libs/catjam_netmusic-1.0.0.jar
```

Linux / macOS：

```bash
# 1. 前置 jar（默认 ~/.minecraft/mods，也可以传某个实例的 mods 目录）
./scripts/setup-libs.sh ~/.minecraft/mods

# 2. 构建
./gradlew build
```

`libs/` 被 `.gitignore` 忽略：前置模组的 jar 不随仓库分发，请自行从 mods 目录放入（PCL 等启动器一般在 `versions\<版本名>\mods`）。

> 如果 `gradlew` 卡在 “Downloading gradle-9.2.1-bin.zip”（网络受限时常见），本机装了 Gradle 9.x 的话直接 `gradle build` 即可，两者等价。

算法自检（零依赖，不拉 JUnit）：

```powershell
javac -encoding UTF-8 -d tools/out tools/TempoCheck.java src/main/java/com/ytbetafish/catjamnetmusic/client/TempoEstimator.java
java -cp tools/out TempoCheck
```

## 已知限制

- 反射锚点要求声音类自身持有 `BlockPos` 或 `Entity` 字段。如果以后网络音乐机出一个
  「只有坐标、没有字段」的声音类型，会被安全跳过（不影响它自己播放），届时加一条特判即可。
- **大喇叭（网络电台）不支持**：它播的不是单曲，BPM 一断一变，识别结果不可靠。
  大喇叭的声音会被直接跳过，猫不会跟着它点头。
- 落在 `[min_bpm, max_bpm]` 之外的分析结果会被整条丢弃（不参与锁定、也不参与换速计数），所以一次爆点不会把速度带偏。半拍/双拍（例如 80 被当成 160）靠「半周期相关性守卫」处理：半个周期处的相关性要到当前峰的 35% 才折半；`min_bpm`/`max_bpm` 写反或越界时统一退回默认 60–200。
- 节拍分析按 **16bit PCM** 解析：Net Music 会把音频统一转成 `PCM_SIGNED`，位深沿用源编码（未知时才按 16bit），常见在线音源都是 16bit；遇到 24bit 之类的音源，估计值会偏，需要另外适配。
- 前 2.6 秒没有足够数据，会先用同一个播放者上次的 BPM（没有则 `fallback_bpm`），锁定后重新登记一次。
- 3.46 格判定半径、猫需已驯服且坐/趴，都是 cat_jam 本体的规则，本模组不改。
- 和 Extreme Sound Muffler 同时装没问题：它管音量，我们只读音频流，互不接管。

## AI 声明

本模组的代码、调试、文档与发布材料在开发过程中使用了 **AI 辅助**（代码实现、问题排查、文案撰写）。所有由 AI 产出的内容都经作者逐项审阅，并在 Minecraft 1.21.1 / NeoForge 21.1.x 客户端实机运行验证：音乐机方块、女仆音乐背包、精妙背包、播放列表便携式播放器四类音源均实测能触发点头，BPM 识别与换速逻辑通过了算法自检，大喇叭过滤已按预期跳过。

- 前置模组（cat_jam、Net Music）未修改、未重新打包、未再分发。
- 项目不含 AI 生成的游戏内美术资源；图标使用作者提供的游戏内截图素材。
- 若后续提交由 AI 生成的内容（例如美术或大段文案），会在此处补充说明。

## 许可

本仓库代码 MIT。前置模组不打包、不再分发：

- cat_jam — CC-BY-NC-SA-4.0，作者 shmove
- Net Music — BSD-3-Clause，作者 TartaricAcid 等
