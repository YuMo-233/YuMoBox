// ============================================================
// app.js — 视图层：渲染 + 交互（纯静态演示，无真实后端）
// 分层：view(app.js) / state(state.js) / data(mock.js) / api(api.js)
// 设计 token 与共享组件一律出自 contract/design-contract.md
// ============================================================

// ---------- 图标库（内联 Lucide，离线可用，stroke 1.8） ----------
const ICONS = {
  'x': '<line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>',
  'arrow-left': '<line x1="19" y1="12" x2="5" y2="12"/><polyline points="12 19 5 12 12 5"/>',
  'search': '<circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>',
  'plus': '<line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>',
  'tag': '<path d="M20.59 13.41l-7.17 7.17a2 2 0 0 1-2.83 0L2 12V2h10l8.59 8.59a2 2 0 0 1 0 2.83z"/><line x1="7" y1="7" x2="7.01" y2="7"/>',
  'layout-grid': '<rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/>',
  'list': '<line x1="8" y1="6" x2="21" y2="6"/><line x1="8" y1="12" x2="21" y2="12"/><line x1="8" y1="18" x2="21" y2="18"/><line x1="3" y1="6" x2="3.01" y2="6"/><line x1="3" y1="12" x2="3.01" y2="12"/><line x1="3" y1="18" x2="3.01" y2="18"/>',
  'eye': '<path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"/><circle cx="12" cy="12" r="3"/>',
  'check': '<polyline points="20 6 9 17 4 12"/>',
  'trash-2': '<polyline points="3 6 5 6 21 6"/><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"/><line x1="10" y1="11" x2="10" y2="17"/><line x1="14" y1="11" x2="14" y2="17"/>',
  'chevron-right': '<polyline points="9 18 15 12 9 6"/>',
  'arrow-up-down': '<path d="m21 16-4 4-4-4"/><path d="M17 20V4"/><path d="m3 8 4-4 4 4"/><path d="M7 4v16"/>',
  'more-vertical': '<circle cx="12" cy="5" r="1"/><circle cx="12" cy="12" r="1"/><circle cx="12" cy="19" r="1"/>',
  'image': '<rect x="3" y="3" width="18" height="18" rx="2" ry="2"/><circle cx="8.5" cy="8.5" r="1.5"/><polyline points="21 15 16 10 5 21"/>',
  'layers': '<polygon points="12 2 2 7 12 12 22 7 12 2"/><polyline points="2 17 12 22 22 17"/><polyline points="2 12 12 17 22 12"/>',
  'menu': '<line x1="4" y1="6" x2="20" y2="6"/><line x1="4" y1="12" x2="20" y2="12"/><line x1="4" y1="18" x2="20" y2="18"/>',
};

function icon(name, size = 18) {
  return '<svg xmlns="http://www.w3.org/2000/svg" width="' + size + '" height="' + size +
    '" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" ' +
    'stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + (ICONS[name] || '') + '</svg>';
}

// 注入 index.html 中的静态图标槽位（<span data-icon-slot="x">）
function mountStaticIcons() {
  document.querySelectorAll('[data-icon-slot]').forEach(function (el) {
    el.innerHTML = icon(el.dataset.iconSlot, 20);
  });
}

// ---------- 工具 ----------
const $ = function (sel) { return document.querySelector(sel); };
const esc = function (s) {
  return String(s).replace(/[&<>"']/g, function (c) {
    return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
  });
};

// 卡片级进入动画：首屏进入时错峰浮现，选择刷新时不重播
const animStyle = function (animate, i, step) {
  return animate ? 'animation-delay:' + (i * step) + 'ms' : 'animation:none';
};

// ---------- 主界面 ----------
function renderMain(animate) {
  const body = $('#main-body');
  if (S.mainLoading) {
    body.innerHTML = '<div class="photo-grid">' + '<div class="skeleton photo-cell"></div>'.repeat(12) + '</div>';
  } else {
    body.innerHTML = '<div class="photo-grid">' + S.mainImages.map(function (im, i) {
      const sel = S.mainSelected.has(im.id);
      return '<div class="photo-cell' + (sel ? ' sel' : '') + '" data-action="toggle-main" data-id="' + im.id +
        '" style="' + animStyle(animate, i, 25) + '">' +
        '<img src="' + im.uri + '" alt="' + esc(im.name) + '" loading="lazy">' +
        (sel ? '<span class="cell-check">' + icon('check', 13) + '</span>' : '') + '</div>';
    }).join('') + '</div>';
  }
  const foot = $('#main-bottom');
  const n = S.mainSelected.size;
  if (n > 0) {
    foot.hidden = false;
    foot.innerHTML = '<span class="bar-info">已选择 ' + n + ' 张图片</span>' +
      '<button class="btn filled" data-action="open-tag-selection">' + icon('tag', 15) + ' 添加标签</button>';
  } else {
    foot.hidden = true;
    foot.innerHTML = '';
  }
}

// ---------- 选择页公共：底部操作栏（网格/列表共用同一份） ----------
function selectionBarHtml() {
  const n = S.selectedTagIds.size;
  return '<span class="bar-info">' + (n > 0 ? '已选择 ' + n + ' 个标签' : '') + '</span>' +
    '<button class="btn text danger" data-action="remove-tags" ' + (n ? '' : 'disabled') + '>' +
    icon('trash-2', 15) + ' 移除</button>' +
    '<button class="btn text" data-action="cancel-selection">取消</button>' +
    '<button class="btn filled" data-action="confirm-tags" ' + (n ? '' : 'disabled') + '>确定</button>';
}

function renderSelectionBars() {
  $('#selection-bottom').innerHTML = selectionBarHtml();
  $('#selection-bottom-2').innerHTML = selectionBarHtml();
}

// ---------- 选择页 · 网格视图（3 列平铺，新页面核心） ----------
function filteredTags() {
  const q = S.search.trim().toLowerCase();
  if (!q) return S.tags;
  return S.tags.filter(function (t) { return t.name.toLowerCase().indexOf(q) >= 0; });
}

function emptyStateHtml(kind) {
  const isAlbum = kind === 'album';
  return '<div class="empty-state">' +
    '<span class="es-icon">' + icon(isAlbum ? 'image' : 'search', 40) + '</span>' +
    '<div class="es-title">' + (isAlbum ? '该标签下暂无图片' : '未找到匹配的标签') + '</div>' +
    '<div class="es-sub">' + (isAlbum ? '给图片添加此标签后，会在这里出现' : '换个关键词试试，或点击 + 新建标签') + '</div></div>';
}

function tagCardHtml(t, i, animate) {
  const sel = S.selectedTagIds.has(t.id);
  return '<div class="tag-card' + (sel ? ' sel' : '') + '" data-action="toggle-tag" data-id="' + t.id +
    '" role="button" tabindex="0" style="' + animStyle(animate, i, 40) + '">' +
    '<div class="tag-cover">' +
    '<img src="' + t.cover + '" alt="' + esc(t.name) + '" loading="lazy">' +
    '<span class="check-badge">' + icon('check', 14) + '</span>' +
    '<button class="eye-btn" data-action="open-album" data-id="' + t.id + '" title="进入虚拟相册查看详情">' + icon('eye', 15) + '</button>' +
    '</div>' +
    '<div class="tag-info">' +
    '<div class="tag-name-row"><span class="tag-name">' + esc(t.name) + '</span></div>' +
    '<div class="tag-counts">' +
    (t.directCount > 0 ? '<span class="direct">' + t.directCount + '</span>' : '') +
    '<span class="total">(' + t.totalCount + ')</span></div>' +
    '</div></div>';
}

function renderTagGrid(animate) {
  const body = $('#grid-body');
  if (S.tagsLoading) {
    body.innerHTML = '<div class="sk-grid">' + '<div class="skeleton sk-card"></div>'.repeat(9) + '</div>';
    return;
  }
  const tags = filteredTags();
  if (!tags.length) { body.innerHTML = emptyStateHtml('search'); return; }
  body.innerHTML = '<div class="tag-grid">' + tags.map(function (t, i) {
    return tagCardHtml(t, i, animate);
  }).join('') + '</div>';
}

// ---------- 选择页 · 列表视图（树形，对齐 App 现有形态） ----------
function treeRowHtml(t, gray, sel, hasKids, open) {
  const kidsBtn = hasKids
    ? '<button class="expand-btn' + (open ? ' open' : '') + '" data-action="toggle-expand" data-id="' + t.id + '">' + icon('chevron-right', 15) + '</button>'
    : '<span style="width:20px;flex:none"></span>';
  const counts = gray
    ? '<span class="tree-counts"><span class="ref">(' + t.totalCount + ')</span></span>'
    : '<span class="tree-counts">' + (t.directCount > 0 ? '<span class="direct">' + t.directCount + '</span>' : '') +
      '<span class="total">(' + t.totalCount + ')</span></span>';
  return '<div class="tree-row' + (sel ? ' sel' : '') + (gray ? ' gray' : '') +
    '" data-action="toggle-tag" data-id="' + t.id + '" role="button">' +
    kidsBtn +
    '<span class="tag-ic">' + icon('tag', 15) + '</span>' +
    '<span class="tag-name">' + esc(t.name) + '</span>' +
    counts +
    '<span class="tree-check">' + icon('check', 13) + '</span></div>';
}

// 子标签：原型仅作展示，不参与选择（无独立 id）
function childRowHtml(name) {
  return '<div class="tree-row" style="cursor:default" title="子标签（原型仅展示）">' +
    '<span style="width:20px;flex:none"></span>' +
    '<span class="tag-ic" style="opacity:.55">' + icon('tag', 15) + '</span>' +
    '<span class="tag-name" style="opacity:.8">' + esc(name) + '</span></div>';
}

function treeCardHtml(t, i, animate) {
  const sel = S.selectedTagIds.has(t.id);
  const hasKids = t.children.length > 0 || t.referencedIds.length > 0;
  const open = S.expandedIds.has(t.id);
  let inner = treeRowHtml(t, false, sel, hasKids, open);
  if (open && hasKids) {
    inner += '<div class="tree-children">';
    t.children.forEach(function (c) { inner += childRowHtml(c); });
    // 引用标签是真实标签（灰字），可勾选
    t.referencedIds.forEach(function (rid) {
      const r = S.tags.find(function (x) { return x.id === rid; });
      if (r) inner += treeRowHtml(r, true, S.selectedTagIds.has(r.id), false, false);
    });
    inner += '</div>';
  }
  return '<div class="tree-card" style="' + animStyle(animate, i, 40) + '">' + inner + '</div>';
}

function renderTagList(animate) {
  const body = $('#list-body');
  if (S.tagsLoading) {
    body.innerHTML = '<div class="sk-grid">' + '<div class="skeleton sk-card"></div>'.repeat(6) + '</div>';
    return;
  }
  const tags = filteredTags();
  if (!tags.length) { body.innerHTML = emptyStateHtml('search'); return; }
  // 与 App 一致：有引用标签的本体标签在上，无引用在下
  const withRefs = tags.filter(function (t) { return t.referencedIds.length > 0; });
  const withoutRefs = tags.filter(function (t) { return t.referencedIds.length === 0; });
  let html = '';
  if (withRefs.length) {
    html += '<div class="group-label">有引用标签的本体标签</div>' +
      withRefs.map(function (t, i) { return treeCardHtml(t, i, animate); }).join('');
  }
  if (withRefs.length && withoutRefs.length) {
    html += '<div style="height:1px;background:rgba(16,24,23,.12);margin:12px 0;"></div>';
  }
  if (withoutRefs.length) {
    html += '<div class="group-label plain">无引用标签的本体标签</div>' +
      withoutRefs.map(function (t, i) { return treeCardHtml(t, i, animate); }).join('');
  }
  body.innerHTML = html;
}

// ---------- 虚拟相册详情 ----------
function sortedAlbumImages() {
  const list = S.albumImages.slice();
  const sign = S.albumSort.dir === 'asc' ? 1 : -1;
  list.sort(function (a, b) {
    if (S.albumSort.type === 'time') return (a.ts - b.ts) * sign;
    return a.name.localeCompare(b.name, 'zh-CN') * sign;
  });
  return list;
}

function sortMenuHtml() {
  const type = S.albumSort.type;
  const dir = S.albumSort.dir;
  const mi = function (label, checked, action, data) {
    return '<button class="menu-item" data-action="' + action + '" data-sort="' + data + '">' + label +
      (checked ? '<span class="mi-check">' + icon('check', 15) + '</span>' : '') + '</button>';
  };
  return '<div class="menu">' +
    mi('按名称', type === 'name', 'album-set-sort', 'name') +
    mi('按时间', type === 'time', 'album-set-sort', 'time') +
    mi(dir === 'asc' ? '升序' : '降序', false, 'album-set-sort', 'dir') +
    '</div>';
}

function albumHeaderHtml(t) {
  if (S.albumSelectionMode) {
    return '<button class="btn text" data-action="album-exit-selection">取消</button>' +
      '<h1 class="app-title">已选择 ' + S.albumSelected.size + ' 项</h1>' +
      '<button class="btn text" data-action="album-select-all">全选</button>';
  }
  return '<button class="icon-btn" data-action="album-back" title="返回">' + icon('arrow-left', 20) + '</button>' +
    '<h1 class="app-title">' + esc(t.name) +
    '<span class="cnt gold">(' + t.directCount + ')</span><span class="cnt">(' + t.totalCount + ')</span></h1>' +
    '<button class="icon-btn" data-action="album-enter-selection" title="选择图片">' + icon('check', 20) + '</button>' +
    '<div class="menu-anchor">' +
    '<button class="icon-btn" data-action="album-menu" data-menu="sort" title="排序">' + icon('arrow-up-down', 20) + '</button>' +
    (S.albumMenu === 'sort' ? sortMenuHtml() : '') + '</div>' +
    '<div class="menu-anchor">' +
    '<button class="icon-btn" data-action="album-menu" data-menu="more" title="更多">' + icon('more-vertical', 20) + '</button>' +
    (S.albumMenu === 'more' ? '<div class="menu"><button class="menu-item" data-action="album-cols">网格列数（' + S.albumCols + ' 列）</button></div>' : '') +
    '</div>';
}

function albumCellHtml(im, i, animate) {
  const sel = S.albumSelected.has(im.id);
  return '<div class="album-cell' + (sel ? ' sel' : '') + '" data-action="album-tap" data-id="' + im.id +
    '" data-idx="' + i + '" style="' + animStyle(animate, i, 30) + '">' +
    '<img src="' + im.uri + '" alt="' + esc(im.name) + '" loading="lazy">' +
    (sel ? '<span class="cell-check">' + icon('check', 13) + '</span>' : '') + '</div>';
}

function renderAlbum(animate) {
  const t = S.tags.find(function (x) { return x.id === S.albumTagId; });
  const foot = $('#album-bottom');
  if (!t) { foot.hidden = true; foot.innerHTML = ''; return; }

  $('#album-bar').innerHTML = albumHeaderHtml(t);
  const body = $('#album-body');
  if (S.albumLoading) {
    body.innerHTML = '<div class="sk-grid">' + '<div class="skeleton sk-card"></div>'.repeat(6) + '</div>';
  } else {
    const imgs = sortedAlbumImages();
    body.innerHTML = imgs.length
      ? '<div class="album-grid" style="--album-cols:' + S.albumCols + '">' +
        imgs.map(function (im, i) { return albumCellHtml(im, i, animate); }).join('') + '</div>'
      : emptyStateHtml('album');
  }

  // 底部栏仅在图片选择模式显示
  if (S.albumSelectionMode) {
    foot.hidden = false;
    const n = S.albumSelected.size;
    foot.innerHTML = '<span class="bar-info">' + (n > 0 ? '已选择 ' + n + ' 项' : '') + '</span>' +
      '<button class="btn text danger" data-action="album-remove" ' + (n ? '' : 'disabled') + '>' +
      icon('trash-2', 15) + ' 移除</button>' +
      '<button class="btn filled" data-action="album-confirm" ' + (n ? '' : 'disabled') + '>确定</button>';
  } else {
    foot.hidden = true;
    foot.innerHTML = '';
  }
}

// ---------- 悬浮层：toast / 对话框 / 大图 ----------
let toastTimer = null;
function showToast(msg) {
  const el = $('#toast');
  el.hidden = false;
  el.textContent = msg;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(function () { el.hidden = true; }, 2200);
}

function renderModal() {
  const root = $('#modal-root');
  if (!S.showColsModal) { root.hidden = true; root.innerHTML = ''; return; }
  root.hidden = false;
  root.innerHTML = '<div class="modal">' +
    '<h2>网格列数</h2>' +
    '<div class="modal-sub">虚拟相册图片网格的列数</div>' +
    '<div class="range-row">' +
    '<input type="range" id="cols-range" min="2" max="8" value="' + S.albumCols + '">' +
    '<span class="range-val" id="cols-val">' + S.albumCols + '</span></div>' +
    '<div class="modal-actions">' +
    '<button class="btn text" data-action="cols-cancel">取消</button>' +
    '<button class="btn filled" data-action="cols-ok">确定</button></div></div>';
}

function renderLightbox() {
  const lb = $('#lightbox');
  if (S.lightboxIdx == null) { lb.hidden = true; lb.innerHTML = ''; return; }
  const imgs = sortedAlbumImages();
  const im = imgs[S.lightboxIdx];
  if (!im) { lb.hidden = true; return; }
  lb.hidden = false;
  lb.innerHTML = '<div class="lb-backdrop" data-action="lb-close"></div>' +
    '<div class="lb-content">' +
    '<img src="' + im.uri + '" alt="' + esc(im.name) + '">' +
    '<div class="lb-caption">' + esc(im.name) + ' · ' + im.captureTime + '</div>' +
    '<div class="lb-nav">' +
    '<button class="icon-btn" data-action="lb-prev" ' + (S.lightboxIdx === 0 ? 'disabled' : '') + '>' + icon('arrow-left', 22) + '</button>' +
    '<button class="icon-btn" data-action="lb-close">' + icon('x', 22) + '</button>' +
    '<button class="icon-btn" data-action="lb-next" ' + (S.lightboxIdx >= imgs.length - 1 ? 'disabled' : '') + '>' +
    '<span style="display:inline-flex;transform:rotate(180deg)">' + icon('arrow-left', 22) + '</span></button>' +
    '</div></div>';
}

// ---------- 渲染总入口 ----------
function render() {
  // 屏幕切换时才播放进入动画；同屏交互刷新不重播
  const animate = S.animScreen;
  S.animScreen = null;
  const isAnim = function (name) { return animate === name; };

  document.querySelectorAll('.screen').forEach(function (sec) {
    sec.classList.toggle('active', sec.dataset.screen === S.screen);
  });

  // 两屏搜索框同步（共享同一搜索词）
  ['grid', 'list'].forEach(function (k) {
    const input = $('#search-input-' + k);
    if (input.value !== S.search) input.value = S.search;
    input.parentElement.querySelector('.search-clear').hidden = !S.search;
  });

  renderMain(isAnim('main'));
  renderTagGrid(isAnim('tag-grid'));
  renderTagList(isAnim('tag-list'));
  renderAlbum(isAnim('virtual-album'));
  renderSelectionBars();
  renderModal();
  renderLightbox();
}

// ---------- 动作分发（事件委托，单一入口） ----------
const ACTIONS = {
  'toggle-main': function (id) {
    S.mainSelected.has(id) ? S.mainSelected.delete(id) : S.mainSelected.add(id);
    render();
  },
  'open-tag-selection': function () {
    S.search = '';
    S.screen = 'tag-grid';
    S.animScreen = 'tag-grid';
    render();
  },
  'close-selection': function () {
    S.screen = 'main';
    S.animScreen = 'main';
    render();
  },
  'cancel-selection': function () {
    S.selectedTagIds.clear();
    S.screen = 'main';
    S.animScreen = 'main';
    render();
  },
  'toggle-view': function () {
    S.viewMode = S.viewMode === 'grid' ? 'list' : 'grid';
    S.screen = S.viewMode === 'grid' ? 'tag-grid' : 'tag-list';
    S.animScreen = S.screen;
    render();
  },
  'clear-search': function () {
    S.search = '';
    render();
  },
  'create-tag': function () {
    const name = S.search.trim();
    if (!name) { showToast('请输入标签名称'); return; }
    createTag(name).then(function (r) {
      S.tags.push(r.data);
      S.search = '';
      render();
      showToast('已创建标签「' + r.data.name + '」');
    });
  },
  'toggle-tag': function (id) {
    const num = Number(id);
    S.selectedTagIds.has(num) ? S.selectedTagIds.delete(num) : S.selectedTagIds.add(num);
    render();
  },
  'toggle-expand': function (id) {
    const num = Number(id);
    S.expandedIds.has(num) ? S.expandedIds.delete(num) : S.expandedIds.add(num);
    render();
  },
  'open-album': function (id) {
    const num = Number(id);
    S.albumTagId = num;
    S.albumSelectionMode = false;
    S.albumSelected.clear();
    S.albumMenu = null;
    S.albumLoading = true;
    S.screen = 'virtual-album';
    S.animScreen = 'virtual-album';
    render();
    fetchAlbumImages(num).then(function (r) {
      S.albumImages = r.data;
      S.albumLoading = false;
      render();
    });
  },
  'remove-tags': function () {
    const n = S.mainSelected.size;
    const k = S.selectedTagIds.size;
    removeTagsFromImages(Array.from(S.selectedTagIds), n).then(function () {
      S.selectedTagIds.clear();
      render();
      showToast('已从 ' + n + ' 张图片移除 ' + k + ' 个标签');
    });
  },
  'confirm-tags': function () {
    const n = S.mainSelected.size;
    const k = S.selectedTagIds.size;
    addTagsToImages(Array.from(S.selectedTagIds), n).then(function () {
      S.selectedTagIds.clear();
      S.screen = 'main';
      S.animScreen = 'main';
      render();
      showToast('已为 ' + n + ' 张图片添加 ' + k + ' 个标签');
    });
  },
  'album-back': function () {
    S.screen = 'tag-grid';
    S.animScreen = 'tag-grid';
    render();
  },
  'album-enter-selection': function () {
    S.albumSelectionMode = true;
    render();
  },
  'album-exit-selection': function () {
    S.albumSelectionMode = false;
    S.albumSelected.clear();
    render();
  },
  'album-select-all': function () {
    const imgs = sortedAlbumImages();
    if (S.albumSelected.size === imgs.length) { S.albumSelected.clear(); }
    else { imgs.forEach(function (im) { S.albumSelected.add(im.id); }); }
    render();
  },
  'album-tap': function (id, el) {
    if (S.albumSelectionMode) {
      S.albumSelected.has(id) ? S.albumSelected.delete(id) : S.albumSelected.add(id);
      render();
    } else {
      // 普通模式点图 → 大图预览（lightbox）
      S.lightboxIdx = Number(el.dataset.idx);
      renderLightbox();
    }
  },
  'album-remove': function () {
    const k = S.albumSelected.size;
    delay(260).then(function () {
      S.albumSelected.clear();
      render();
      showToast('已移除 ' + k + ' 张图片的标签（演示）');
    });
  },
  'album-confirm': function () {
    const k = S.albumSelected.size;
    delay(260).then(function () {
      S.albumSelected.clear();
      S.albumSelectionMode = false;
      render();
      showToast('已为 ' + k + ' 张图片应用标签（演示）');
    });
  },
  'album-menu': function (_, el) {
    const m = el.dataset.menu;
    S.albumMenu = S.albumMenu === m ? null : m;
    render();
  },
  'album-set-sort': function (_, el) {
    const sort = el.dataset.sort;
    if (sort === 'dir') {
      S.albumSort.dir = S.albumSort.dir === 'asc' ? 'desc' : 'asc';
    } else {
      S.albumSort.type = sort;
    }
    S.albumMenu = null;
    render();
  },
  'album-cols': function () {
    S.albumMenu = null;
    S.showColsModal = true;
    render();
  },
  'cols-cancel': function () { S.showColsModal = false; render(); },
  'cols-ok': function () { S.showColsModal = false; render(); },
  'lb-close': function () { S.lightboxIdx = null; renderLightbox(); },
  'lb-prev': function () {
    if (S.lightboxIdx > 0) { S.lightboxIdx--; renderLightbox(); }
  },
  'lb-next': function () {
    if (S.lightboxIdx < sortedAlbumImages().length - 1) { S.lightboxIdx++; renderLightbox(); }
  },
};

// ---------- 事件绑定 ----------
document.addEventListener('click', function (e) {
  const el = e.target.closest('[data-action]');
  if (!el) return;
  const fn = ACTIONS[el.dataset.action];
  if (fn) fn(el.dataset.id, el, e);
});

// 搜索输入（网格/列表共享同一状态，实时过滤）
['grid', 'list'].forEach(function (k) {
  $('#search-input-' + k).addEventListener('input', function (e) {
    S.search = e.target.value;
    render();
  });
});

// 网格列数滑杆实时更新
$('#modal-root').addEventListener('input', function (e) {
  if (e.target.id === 'cols-range') {
    S.albumCols = Number(e.target.value);
    const v = document.getElementById('cols-val');
    if (v) v.textContent = S.albumCols;
  }
});

// Esc 逐层关闭悬浮层
document.addEventListener('keydown', function (e) {
  if (e.key !== 'Escape') return;
  if (S.lightboxIdx != null) { S.lightboxIdx = null; renderLightbox(); }
  else if (S.showColsModal) { S.showColsModal = false; render(); }
  else if (S.albumMenu) { S.albumMenu = null; render(); }
});

// ---------- 启动 ----------
function init() {
  mountStaticIcons();
  render();
  // 模拟首屏加载：标签树 380ms 后到达，主界面照片 280ms 后到达
  fetchTags().then(function (r) {
    S.tags = r.data;
    S.tagsLoading = false;
    render();
  });
  setTimeout(function () { S.mainLoading = false; render(); }, 280);
}
init();
