# 蓝色星原旅谣（gamekee v3）测试夹具生成器

`make_fixtures.mjs` 从 <https://v3.gamekee.com/azur> 的 JSON 接口抓取真实数据，
裁剪后写入 `app/src/test/resources/gamekee-v3/`，供
`AzurMapperTest` / `AzurWebFallbackParseTest` 使用。

为什么夹具来自线上而不是手写：这套适配器的风险几乎全在"源站真实字段长什么样"
（角色模板用 `asora…`/`azur…`，奇波模板用 `sections`/`media`），
自己编的假 JSON 只能验证自己的想象。

## 用法

```bash
# 需要 Node 18+（内置 fetch），且能直连 v3.gamekee.com
node tools/azur-fixtures/make_fixtures.mjs

# 自定义输出目录
node tools/azur-fixtures/make_fixtures.mjs /tmp/fixtures
```

生成的文件：

| 文件 | 内容 |
| --- | --- |
| `navigation.json` | 图鉴清单（角色图鉴 / 奇波图鉴） |
| `catalog_items.json` | 角色图鉴前 3 条条目（含筛选维度） |
| `entry_character.json` | 一个角色的详情（裁剪：技能 2、语音 2、图集 3、属性表截断） |
| `entry_pet.json` | 一个奇波的详情（另一套模板，裁剪同上） |
| `database_dom.html` | 图鉴页渲染后的 DOM 片段（3 张卡片，供兜底解析测试） |

裁剪原则：**每一类字段至少留一条**，大数组（等级成长、上百个材料图标）截断到 2–3 项，
保证夹具体积可控（合计约 65 KB）而覆盖完整。

站点改版后重新跑一次即可；如果映射逻辑因此失败，那正是需要修的适配点。
