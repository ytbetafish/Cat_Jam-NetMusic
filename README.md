# 猫跳网络音乐 · Cat Jam × Net Music

让 [cat_jam](https://github.com/shmove/cat_jam) 里的猫，跟着 [网络音乐机 Net Music](https://github.com/TartaricAcid/NetMusic) 放的音乐点头。

- Minecraft **1.21.1** / NeoForge **21.1.x**
- 硬前置：`cat_jam` 1.3.1+、`netmusic` 1.5.2+
- 可选：`net_music_list`（网络音乐机：播放列表）2.x，装上后便携式播放器也会让猫跳舞
- **纯客户端**模组，服务端不用装

## 效果

| 场景 | 行为 |
| --- | --- |
| 音乐机（方块）插 CD 放歌 | 3.46 格内、已驯服且坐着/趴着的猫跟着节拍摇头 |
| 大喇叭广播网络电台 | 同上 |
| **女仆音乐背包**（Touhou Little Maid 兼容） | 猫围着放歌的女仆点头，女仆走动时跟着走 |
| **精妙背包音乐播放**（Sophisticated Backpacks 兼容） | 猫围着放歌的玩家点头 |
| **便携式播放器**（网络音乐机：播放列表 / Net Music: Play List 附属） | 猫跟着随身听歌的玩家点头，边走边听也跟得上 |
| **在大喇叭界面里直接换电台** | 换台瞬间旧声音先停、新流还要重连，猫不会跟着立正：按上一次的速度继续跳，新歌识别出来后自然接上 |
| 一首歌放完 / 方块被拆 / 实体消失 / 退出世界 | 猫自然停下，不会卡在「永远点头」状态 |

节拍不是写死的：模组会读 NetMusic 解码出来的 PCM，实时估这首歌的 BPM，锁定后按真实速度点头，并把相位对齐到拍点上。换歌时沿用同一个播放者上一次的 BPM 顶一下；大喇叭换台的那几秒空档也用它撑住，猫不会中途站住。

锁定之后也**不是一锤定音**：每秒用 4 秒滑动窗口重算一次，节拍确实变了（连续 3 次吻合、且偏得超过 6% 或 4 BPM）猫就跟着变速。大喇叭放的广播、连播不停换歌的歌单因此能跟上；普通单曲不会因为一句插话就乱抖。

## 实现思路

**不做「一个声音类一个 mixin」，而是在声音引擎层面统一监测。** 这是参考
[Extreme Sound Muffler](https://github.com/LeoBeliik/ExtremeSoundMuffler) 的做法：
它也是盯住 `SoundEngine.play(SoundInstance)` 来认识全部声音，而不是逐个模组适配。

1. `SoundEngine.play(SoundInstance)` 的 `HEAD`：凡是来自 `com.github.tartaricacid.netmusic.*`
   的流式声音（音乐机、大喇叭、女仆背包、精妙背包……），以及附属模组
   `com.gly091020.netMusicListNeoforge.sounds.*` 的声音（便携式播放器、播放器实体、末影音乐机），
   都登记下来。
2. `play` 里唯一一次 `SoundInstance#getStream` 用 `@WrapOperation` 包一层 `TapAudioStream`，
   抄一份 PCM 给节拍分析。这里用 MixinExtras 的 `@WrapOperation` 而不是 `@Redirect`，
   是为了和别的同样动这里的声音模组（比如 ESM 自己也挂在这里）共存。
3. **锚点靠字段类型反射**，不写死类名：声音类里只要有 `BlockPos` 字段就按方块注册，
   有 `Entity`（含 `EntityMaid` 这类子类）字段就按实体 id 注册，并按类缓存反射结果。
   目前这些类正好都能命中：
   - `NetMusicSound` / `BigMegaphoneSound` → `BlockPos pos`
   - `MaidNetMusicSound` → `EntityMaid maid`
   - `NetMusicBackpackSound` → `Entity entity`
   - `PlayerNetMusicSound`（便携式播放器）→ `Player player`
   - `PlayerEntityNetMusicSound` → `Entity entity`；`EnderPlayerNetMusicSound` → `BlockPos pos`
4. **登记不是按「声音实例」而是按「锚点」**：一个方块 / 一个实体只有一份音乐源。
   声音一 `play` 就先用上一次的 BPM（没有则 `fallback_bpm`）登记，不等音频分析——
   大喇叭在界面里换台时，旧声音被 `stop()`、新流还在连 HLS，这段空档靠这份登记撑住。
5. 音频分析出结果后再平滑换成真实 BPM；一个锚点上的声音全部消失后，音乐源还会保留
   `rhythm.switch_grace_seconds`（默认 12 秒），期间新声音进来直接接管；宽限期满才 `removeMusicSource`。
6. **大喇叭再加一条「NetMusic 还认为它在广播吗」的判断**：每 tick 只读地看一眼
   `BigMegaphoneClientManager.TRACKED_BROADCASTS`（坐标 + 广播范围）。只要玩家还在范围内、
   这条广播还在，就保证这个坐标上有一份音乐源——哪怕换台后新流一直没连上、一个声音实例都没起来。
   广播真的消失（点停止 / 拆方块 / 走远）之后，再按第 5 条的宽限期收尾。
7. `TempoEstimator`：10 ms 短时能量 → 对数差分得到 onset → 减局部均值 → 最近 6 秒的自相关
   找 60–200 BPM 的峰 → 连续两次一致才锁定。锁定后用 `secondsUntilNextBeat()` 算相位 offset，
   重新 `addMusicSource`，让第一下点头落在拍子上。
8. **锁定后继续追踪**：每秒用 4 秒窗口再算一次，新节拍连续 3 次吻合、且比当前值偏 >6%/4 BPM
   才换（中间还有 2 秒冷却），BPM 变了就重新登记一次 Disc，猫跟着变速。
9. 生命周期用官方的 `SoundManager.isActive(SoundInstance)` 判断，加上第 5、6 条的兜底。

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
| `sources.enable_big_megaphone` | `true` | 大喇叭是否让猫跳舞 |
| `sources.enable_entity_sources` | `true` | 女仆背包 / 精妙背包等实体音源是否让猫跳舞 |
| `sources.enable_portable_player` | `true` | 便携式播放器（网络音乐机：播放列表附属）是否让猫跳舞 |
| `rhythm.auto_bpm` | `true` | 自动识别 BPM；关掉就只用 `fallback_bpm` |
| `rhythm.track_live_tempo` | `true` | 锁定后继续追踪节拍变化（大喇叭广播、连播歌单）；关掉只认第一次锁定的速度 |
| `rhythm.min_bpm` | `60` | 允许相信的最低速度；低于它的分析结果直接丢弃（30–150） |
| `rhythm.max_bpm` | `200` | 允许相信的最高速度；高于它的分析结果直接丢弃（90–400） |
| `rhythm.fallback_bpm` | `100` | 识别锁定前 / 关闭自动识别时用的 BPM（30–300） |
| `rhythm.switch_grace_seconds` | `12` | 音源停了以后猫还按上次速度跳多久，等新声音接上（0–60）。大喇叭换台的空档靠它兜住；0 = 立刻停 |
| `rhythm.nod_pattern` | `"xX"` | cat_jam 的点头图案：`X` 正常点头、`x` 轻点头、`_` 停顿；长度即循环长度 |
| `debug.log_sound_detection` | `false` | 打开后把「抓到哪个声音、锚点是什么、锁到多少 BPM」写进 `logs/latest.log`，用来排查猫不跳舞 |

两种改法：游戏里 **Mod 列表 → Cat Jam x Net Music → 配置**（NeoForge 按上面的 spec 自动生成界面，每一项都有中文名称，鼠标悬停能看到这一项具体作用；改完即时生效）；或者直接编辑 `config/catjam_netmusic-client.toml`，保存后重启游戏。第一次启动会自动生成带注释的默认文件。

## 构建

需要 **JDK 21**。

```powershell
# 1. 把两个前置 jar 放进 libs/（默认从 PCL 整合包的 mods 目录拷）
powershell -ExecutionPolicy Bypass -File scripts/setup-libs.ps1 -ModsDir "D:\pcl\.minecraft\versions\整合包\mods"

# 2. 构建
.\gradlew.bat build

# 3. 产物
# build/libs/catjam_netmusic-1.4.1.jar
```

`libs/` 被 `.gitignore` 忽略：前置模组的 jar 不随仓库分发，请自行从 mods 目录放入。

> 如果 `gradlew` 卡在 “Downloading gradle-9.2.1-bin.zip”（网络受限时常见），本机装了 Gradle 9.x 的话直接 `gradle build` 即可，两者等价。

算法自检（零依赖，不拉 JUnit）：

```powershell
javac -encoding UTF-8 -d tools/out tools/TempoCheck.java src/main/java/com/ytbetafish/catjamnetmusic/client/TempoEstimator.java
java -cp tools/out TempoCheck
```

## 已知限制

- 反射锚点要求声音类自身持有 `BlockPos` 或 `Entity` 字段。如果以后网络音乐机出一个
  「只有坐标、没有字段」的声音类型，会被安全跳过（不影响它自己播放），届时加一条特判即可。
- 统计式 BPM 识别对「有人说话的电台」可能锁到错误拍子；现在会每秒跟随一次，但仍建议这类场景关掉 `auto_bpm`。
- 落在 `[min_bpm, max_bpm]` 之外的分析结果会被整条丢弃（不参与锁定、也不参与换速计数），所以一次爆点不会把速度带偏。不过**比 `max_bpm` 还快一倍以上的音源仍可能被当成半速**（例如 300 BPM 的噪声听起来像 150），这是自相关估计算法的固有歧义。
- 前 2.6 秒没有足够数据，会先用同一个播放者上次的 BPM（没有则 `fallback_bpm`），锁定后重新登记一次。
- 3.46 格判定半径、猫需已驯服且坐/趴，都是 cat_jam 本体的规则，本模组不改。
- 大喇叭还在广播（NetMusic 自己登记着）、但音频流彻底连不上时，猫会继续按上一次的速度跳。
  这是刻意的：换台后新流经常要重连几秒甚至几十秒，宁可多跳一会儿也不要在你换台那一下立正。
  真想让它在没声音时立刻停，把 `rhythm.switch_grace_seconds` 调成 0 即可。
- 和 Extreme Sound Muffler 同时装没问题：它管音量，我们只读音频流，互不接管。

## 许可

本仓库代码 MIT。前置模组不打包、不再分发：

- cat_jam — CC-BY-NC-SA-4.0，作者 shmove
- Net Music — BSD-3-Clause，作者 TartaricAcid 等
