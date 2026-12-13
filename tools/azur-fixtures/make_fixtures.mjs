#!/usr/bin/env node
/**
 * 生成「蓝色星原旅谣（gamekee v3）」单元测试夹具。
 *
 * 背景：`AzurMapperTest` / `AzurWebFallbackParseTest` 用的是**真实接口响应的裁剪版**，
 * 而不是手写的假 JSON —— 这类适配器的风险几乎全在"真实字段长什么样"。站点改版后
 * 夹具需要跟着更新，这个脚本负责"抓 + 裁"：
 *
 * 1. 从 v3.gamekee.com 抓图鉴清单、图鉴条目、一个角色详情、一个奇波详情；
 * 2. 裁掉大数组（等级成长表、上百个材料图标），但保留每一类字段至少一条；
 * 3. 写入 `app/src/test/resources/gamekee-v3/`。
 *
 * 用法（需能直连 v3.gamekee.com）：
 *   node scripts/_make_azur_fixtures.mjs [输出目录]
 *
 * 注意：脚本只依赖 Node 内置模块（fetch 需要 Node 18+），不引入任何 npm 依赖。
 */

import fs from 'node:fs';
import path from 'node:path';

const BASE = 'https://v3.gamekee.com';
const DOMAIN = 'azur';
const API = `${BASE}/api/games/${DOMAIN}`;
const HEADERS = {
  'User-Agent':
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36',
  Accept: 'application/json, text/plain, */*',
  Referer: `${BASE}/${DOMAIN}`,
};

const OUTPUT_DIR = process.argv[2] || path.resolve('app/src/test/resources/gamekee-v3');

async function getJson(url) {
  const res = await fetch(url, { headers: HEADERS });
  if (!res.ok) throw new Error(`HTTP ${res.status} for ${url}`);
  return res.json();
}

function writeFixture(name, data) {
  fs.mkdirSync(OUTPUT_DIR, { recursive: true });
  const file = path.join(OUTPUT_DIR, name);
  fs.writeFileSync(file, JSON.stringify(data, null, 2));
  console.log(`${name}  ${fs.statSync(file).size} bytes`);
}

/** 角色详情：保留每类字段至少一条，数值表截断 */
function trimCharacterEntry(entryResponse) {
  const detail = entryResponse?.entry?.detail;
  if (!detail) return entryResponse;

  if (Array.isArray(detail.skills)) {
    detail.skills = detail.skills.slice(0, 2).map((skill) => ({
      ...skill,
      ranks: Array.isArray(skill.ranks) ? skill.ranks.slice(0, 1) : skill.ranks,
    }));
  }
  if (Array.isArray(detail.asoraVoices)) detail.asoraVoices = detail.asoraVoices.slice(0, 2);
  if (Array.isArray(detail.asoraGifts)) detail.asoraGifts = detail.asoraGifts.slice(0, 1);
  if (Array.isArray(detail.azurAnnotations)) detail.azurAnnotations = detail.azurAnnotations.slice(0, 1);

  if (Array.isArray(detail.azurSections)) {
    detail.azurSections = detail.azurSections
      .filter((s) => s.id === 'profile' || s.id === 'level-stats')
      .map((section) => {
        const copy = { ...section };
        // 保留属性名与单位（映射器靠它给 stats 补 %），数值数组截断
        if (copy.level_stats?.attributes) {
          copy.level_stats = {
            ...copy.level_stats,
            attributes: copy.level_stats.attributes.map((attr) => ({
              ...attr,
              values: Array.isArray(attr.values) ? attr.values.slice(0, 2) : undefined,
            })),
          };
        }
        delete copy.tables;
        return copy;
      });
  }

  if (detail.azurMedia) {
    detail.azurMedia = {
      portrait: detail.azurMedia.portrait,
      images: (detail.azurMedia.images || []).slice(0, 3),
      model: detail.azurMedia.model,
    };
  }
  if (detail.azurIcons?.materials) {
    detail.azurIcons = {
      materials: Object.fromEntries(Object.entries(detail.azurIcons.materials).slice(0, 2)),
    };
  }
  detail.azurGrowth = { min_level: 1, max_level: 100 };
  return entryResponse;
}

/** 奇波详情：另一套模板（sections / media），同样只留样本 */
function trimPetEntry(entryResponse) {
  const detail = entryResponse?.entry?.detail;
  if (!detail) return entryResponse;

  if (Array.isArray(detail.sections)) {
    detail.sections = detail.sections
      .filter((s) => s.id === 'profile' || s.id === 'level-stats')
      .map((section) => {
        const copy = { ...section };
        if (copy.level_stats?.attributes) {
          copy.level_stats = {
            ...copy.level_stats,
            attributes: copy.level_stats.attributes.slice(0, 3).map((attr) => ({
              ...attr,
              values: Array.isArray(attr.values) ? attr.values.slice(0, 2) : undefined,
            })),
          };
        }
        delete copy.tables;
        return copy;
      });
  }
  if (detail.media) {
    detail.media = Object.fromEntries(Object.entries(detail.media).slice(0, 2));
  }
  return entryResponse;
}

async function main() {
  const navigation = await getJson(`${API}/catalogs/navigation`);
  writeFixture('navigation.json', navigation);

  const characterCatalog = navigation.catalogs[0];
  const petCatalog = navigation.catalogs[1];

  const items = await getJson(`${API}/catalogs/${characterCatalog.catalogKey}/generic/items`);
  writeFixture('catalog_items.json', { ...items, items: items.items.slice(0, 3) });

  const characterEntry = await getJson(
    `${API}/catalog-entries/${items.items[0].businessId}?view=detail`
  );
  writeFixture('entry_character.json', trimCharacterEntry(characterEntry));

  if (petCatalog) {
    const petItems = await getJson(`${API}/catalogs/${petCatalog.catalogKey}/generic/items`);
    const petEntry = await getJson(
      `${API}/catalog-entries/${petItems.items[0].businessId}?view=detail`
    );
    writeFixture('entry_pet.json', trimPetEntry(petEntry));
  }

  // DOM 夹具（WebView 兜底解析）：这里按真实渲染结构生成，不依赖浏览器
  const card = (href, name, stars, element, img) =>
    `<a href="${href}" class="catalog-card catalog-generic-card azur-list-card" data-stars="${stars}" ` +
    `data-resource-index="0"><div class="catalog-art azur-list-avatar"><div class="azur-list-avatar-clip">` +
    `<div class="azur-list-artwork"><img src="${img}?x-image-process=image/format,webp/ignore-error,1" ` +
    `alt="${name}" loading="lazy"></div></div><span class="azur-list-attributes">` +
    `<img src="https://cdnimg-v2.gamekee.com/attr.png" alt="${element}" title="主属性：${element}"></span>` +
    `</div><div class="catalog-card-info"><h2>${name}</h2></div></a>`;

  const dom =
    '<!DOCTYPE html><html><head><title>图鉴_蓝色星原旅谣wiki|GameKee</title></head><body>' +
    '<div id="root"><main class="catalog-layout"><section>' +
    [
      card('/azur/codex/i8du5v', '枫糖', 4, '光属性', 'https://cdnimg-v2.gamekee.com/wiki4.0/azur/a.png'),
      card('/azur/codex/i7sek0', '诺诺', 4, '地属性', 'https://cdnimg-v2.gamekee.com/wiki4.0/azur/b.png'),
      card('/azur/codex/hkkhvf', '涂山小玉', 5, '风属性', 'https://cdnimg-v2.gamekee.com/wiki4.0/azur/c.png'),
    ].join('') +
    '</section></main></div></body></html>';
  // 注意：DOM 夹具必须是**裸 HTML**，不能走 JSON 序列化（否则会被写成带引号的 JSON 字符串）
  fs.mkdirSync(OUTPUT_DIR, { recursive: true });
  const domFile = path.join(OUTPUT_DIR, 'database_dom.html');
  fs.writeFileSync(domFile, dom);
  console.log(`database_dom.html  ${fs.statSync(domFile).size} bytes`);
}

main().catch((error) => {
  console.error('夹具生成失败：', error.message);
  process.exit(1);
});
