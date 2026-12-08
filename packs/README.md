# 公开词包清单（`packs/manifest.json`）

App 的「词库 › 公开词包 › 检查更新」拉取的就是本目录的 `manifest.json`（默认地址见
`PackSources.OFFICIAL`）。它只描述**可选公开词包**：主词库（`assets/shared/dicts/` 与
`wanxiang.dict.yaml`）随安装包发布，不在这份清单里，也不会被「检查更新」改动。

格式与 `app/src/main/assets/local-dictionary/manifest.json` 相同，解析与校验在
`PackManifest.kt`：`https` 地址、`bytes ≤ 8 MB`、`sha256` 64 位十六进制、`minAppVersion`、
`id` 只允许 `[a-z0-9_-]`。客户端先下到同目录 tmp，校验字节数与 SHA-256 后才原子替换
`smart_packs/<id>.tsv`；任何一步失败都保留旧文件（`PackInstaller.kt`）。

## 发布一个词包

1. **词包必须是 TSV**：客户端会把下载内容原样存成 `smart_packs/<id>.tsv`，原生
   `local_dictionary_translator` 只认「词条<TAB>拼音<TAB>权重」三列（与
   `smart_imported.tsv` 同格式），YAML 头、`---`/`...` 分隔和注释行都不参与解析。
   把随包出货的词典（`app/src/main/assets/shared/dicts/*.dict.yaml`）发布成词包时，先用
   转换脚本生成 `packs/files/<id>.tsv`：

   ```bash
   python scripts/packs-to-tsv.py            # 转换 mingren / yiren / duoyin
   python scripts/packs-to-tsv.py mingren    # 只转一个
   python scripts/packs-to-tsv.py --check    # 只报告是否与词典不一致（不写文件）
   ```

   脚本会丢掉 YAML 头与注释、保留词条 / 拼音 / 权重，并打印每个包的「行数、字节数、
   SHA-256、跳过多少行」；输出对同一输入字节稳定，所以下面的清单哈希在任何机器上一致。
   新增的、不随包出货的词包同样写成 `packs/files/<id>.tsv`，`url` 一律指向 raw 地址。
2. **改内容后同步清单**：

   ```bash
   python scripts/packs-manifest.py --bump <id>   # 内容变了才 +1
   python scripts/packs-manifest.py --update      # 按仓库里的文件重写 bytes/sha256
   python scripts/packs-manifest.py --check       # 发布前必须通过
   ```

   `--check` 会把每个 raw 地址映射回本仓库文件并重算 SHA-256，所以**只改词典忘了改清单**
   会在这里失败，而不是等用户点「检查更新」时 404 或校验不通过。版本号必须 +1，否则已装
   旧包的客户端不会重新下载。
3. **清单本身**：只加词包、不改字段语义时不必动顶层 `version`；字段或语义变化才 +1
   （旧客户端忽略未知字段，缺必填字段会整份作废）。
4. CI（可选）：在发布前跑一次 `python scripts/packs-manifest.py --check`，与本仓库
   `python scripts/verify.py` 的其他检查并列即可，不需要改 Gradle。

## 许可与体积

三个可选包都来自万象公开词表（`amzxyz/rime-wanxiang`，许可与署名见
`app/src/main/assets/glide/LICENSE-wanxiang.txt` 与 `NOTICE-wanxiang.md`），词表数据按
CC BY 4.0 使用；本仓库的清单、转换脚本按 GPL-3.0-or-later。随包 / 词包分发时保留出处与许可即可。
当前体积：mingren ≈ 652 KiB、yiren ≈ 414 KiB、duoyin ≈ 134 KiB，单包上限 8 MB。

## 客户端行为（现状）

- 只写 `smart_packs/` 与 `smart_packs.json`；不碰 `smart_imported.tsv`（我的词条）、
  `clean_local_rules.tsv`（本地规则）和引擎 userdb（自动学习）。
- 自定义源：用户可在「更新来源」里填一份同格式 `https` 清单，保存前会真的取一次并解析；
  检查更新与后台自动更新都是**自定义源优先、官方源兜底**，清单层失败才回落，一旦开始装包
  就不再换源，避免半新半旧。
- 已下载的 `smart_packs/<id>.tsv` **参与输入候选**：原生
  `local_dictionary_translator` 扫描整个目录，按文件名稳定排序后与 `smart_imported.tsv`
  合并；安装、更新、删除包文件都按「文件名 + 字节数 + mtime」的指纹在下次查询时重载，
  不需要重新部署或重启引擎。词包的候选排在「我的词条」之后，comment 标为「词包」。
