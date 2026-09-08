// ============================================================
// api.js — 异步 API 桩：延迟/返回结构与未来真实后端保持一致
// 接入真实后端时只替换函数体（标记 TODO），不要改动调用方
// ============================================================

const delay = (ms) => new Promise((r) => setTimeout(r, ms));

// GET /api/tags — 返回完整标签树（含子标签与引用关系）
// TODO: replace with fetch('/api/tags')
async function fetchTags() {
  await delay(380);
  return { code: 0, data: DB.tags };
}

// POST /api/tags — 新建标签 { name } → Tag
// TODO: replace with fetch('/api/tags', { method: 'POST', body: JSON.stringify({ name }) })
async function createTag(name) {
  await delay(420);
  const t = {
    id: Date.now(), name, directCount: 0, totalCount: 0,
    children: [], referencedIds: [],
  };
  t.cover = px(name + '主题像素画缩略图');
  t.album = [];
  DB.tags.push(t);
  return { code: 0, data: t };
}

// GET /api/tags/:id/album — 虚拟相册图片列表
// TODO: replace with fetch('/api/tags/' + tagId + '/album')
async function fetchAlbumImages(tagId) {
  await delay(460);
  const t = DB.tags.find((x) => x.id === tagId);
  const data = (t?.album || []).map((uri, i) => ({
    id: tagId + '-' + i,
    uri: uri,
    name: (t ? t.name : '标签') + ' · 图 ' + (i + 1),
    ts: new Date(2026, 8, 12 - i).getTime(), // 排序用数值时间戳，展示用 captureTime
    captureTime: new Date(2026, 8, 12 - i).toLocaleDateString('zh-CN'),
  }));
  return { code: 0, data };
}

// POST /api/media/tags — 为选中图片批量添加标签（选择页「确定」）
// TODO: replace with fetch('/api/media/tags', { method: 'POST', ... })
async function addTagsToImages(tagIds, imageCount) {
  await delay(280);
  return { code: 0, applied: tagIds.length, images: imageCount };
}

// DELETE /api/media/tags — 从选中图片批量移除标签（选择页「移除」）
// TODO: replace with fetch('/api/media/tags', { method: 'DELETE', ... })
async function removeTagsFromImages(tagIds, imageCount) {
  await delay(280);
  return { code: 0, removed: tagIds.length, images: imageCount };
}
