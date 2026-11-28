# 猫跳网络音乐 · Cat Jam × Net Music

让 [cat_jam](https://github.com/shmove/cat_jam) 里的猫，跟着 [网络音乐机 Net Music](https://github.com/TartaricAcid/NetMusic) 放的音乐点头。

- Minecraft **1.21.1** / NeoForge **21.1.x**
- 硬前置：`cat_jam` 1.3.1+、`netmusic` 1.5.2+
- **纯客户端**模组，服务端不用装

## 效果

| 场景 | 行为 |
| --- | --- |
| 音乐机（方块）插 CD 放歌 | 3.46 格内、已驯服且坐着/趴着的猫跟着节拍摇头 |
| 大喇叭广播网络电台 | 同上 |
| 一首歌放完 / 方块被拆 / 退出世界 | 猫自然停下，不会卡在「永远点头」状态 |

节拍不是写死的：模组会读 NetMusic 解码出来的 PCM，实时估这首歌的 BPM，锁定后按真实速度点头，并把相位对齐到拍点上。

## 实现思路

1. NetMusic 每首歌都会在客户端创建一个 `NetMusicSound`（大喇叭是 `BigMegaphoneSound`），构造参数里带着方块坐标 `pos`。
2. 两个 mixin 在构造函数 `TAIL` 把 `(sound, pos)` 交给 `JamManager`；在 `getStream` 返回时把 `AudioStream` 包成 `TapAudioStream`，顺手抄一份 PCM 给节拍分析。
3. **第一次真的读到音频数据**时才 `cat_jam.addMusicSource(pos, disc)`。NetMusic 会先缓冲约 4 秒，提前注册会让猫对着还没响的方块点头。
4. `TempoEstimator`：10 ms 短时能量 → 对数差分得到 onset → 减局部均值 → 最近 6 秒的自相关找 60–200 BPM 的峰 → 连续两次一致才锁定。
5. 锁定后用 `secondsUntilNextBeat()` 算相位 offset，重新 `addMusicSource`，让第一下点头落在拍子上。
6. 声音实例 `isStopped()`、方块实体消失或 `level == null` 时 `removeMusicSource(pos)`。

```
NetMusicSound 构造 ─┐
                    ├─ JamManager.Source{pos, sound, estimator}
getStream ──────────┘        │
   TapAudioStream ───────────┤ PCM
                             ▼
                      TempoEstimator ── lockedBpm / phase
                             │
                             ▼
             cat_jam.addMusicSource(pos, new Disc(id, bpm, offset))
```

## 配置

`config/catjam_netmusic-client.toml`（游戏内 Mod 列表 → Config 也能改）

| 键 | 默认 | 说明 |
| --- | --- | --- |
| `sources.enable_music_player` | `true` | 音乐机是否让猫跳舞 |
| `sources.enable_big_megaphone` | `true` | 大喇叭是否让猫跳舞 |
| `rhythm.auto_bpm` | `true` | 自动识别 BPM；关掉就只用 `fallback_bpm` |
| `rhythm.fallback_bpm` | `100` | 识别锁定前 / 关闭自动识别时用的 BPM（30–300） |
| `rhythm.nod_pattern` | `"xX"` | cat_jam 的点头图案：`X` 正常点头、`x` 轻点头、`_` 停顿；长度即循环长度 |

## 构建

需要 **JDK 21**。

```powershell
# 1. 把两个前置 jar 放进 libs/（默认从 PCL 整合包的 mods 目录拷）
powershell -ExecutionPolicy Bypass -File scripts/setup-libs.ps1 -ModsDir "D:\pcl\.minecraft\versions\整合包\mods"

# 2. 构建（含 BPM 估计的单元测试）
.\gradlew.bat build

# 3. 产物
# build/libs/catjam_netmusic-1.0.0.jar
```

`libs/` 被 `.gitignore` 忽略：前置模组的 jar 不随仓库分发，请自行从 mods 目录放入。

> 如果 `gradlew` 卡在 “Downloading gradle-9.2.1-bin.zip”（网络受限时常见），本机装了 Gradle 9.x 的话直接 `gradle build` 即可，两者等价。

算法自检（零依赖，不拉 JUnit）：

```powershell
javac -encoding UTF-8 -d tools/out tools/TempoCheck.java src/main/java/com/ytbetafish/catjamnetmusic/client/TempoEstimator.java
java -cp tools/out TempoCheck
```


## 已知限制

- **女仆音乐背包 / 精妙背包的音乐播放**没有支持：它们的声音实例挂在实体或物品上，不是方块声源，cat_jam 的「方块音乐源」接不进去。
- 统计式 BPM 识别对「有人说话的电台」可能锁到错误拍子；这类场景建议关掉 `auto_bpm`。
- 前 2.6 秒没有足够数据，会先用 `fallback_bpm` 跳，锁定后重新登记一次（猫会短暂换一下速度）。
- 3.46 格判定半径、猫需已驯服且坐/趴，都是 cat_jam 本体的规则，本模组不改。

## 许可

本仓库代码 MIT。前置模组不打包、不再分发：

- cat_jam — CC-BY-NC-SA-4.0，作者 shmove
- Net Music — BSD-3-Clause，作者 TartaricAcid 等
