// ============================================================
// state.js — 全局 UI 状态（纯前端演示状态，刷新即重置）
// ============================================================

const S = {
  screen: 'main',            // 当前激活屏：main | tag-grid | tag-list | virtual-album
  animScreen: null,          // 触发屏幕进入动画的屏名（render 后清空，避免选择时卡片重复播动画）

  viewMode: 'grid',          // 选择页视图：grid 3列平铺 / list 树形列表
  search: '',                // 选择页搜索词（网格/列表两屏共享）
  tags: [],                  // 标签数据（由 api 加载填充）
  tagsLoading: true,
  selectedTagIds: new Set(), // 选择页已勾选的标签 id
  expandedIds: new Set(),    // 列表视图已展开的标签 id

  mainImages: DB.mainImages,
  mainSelected: new Set(['m2', 'm5', 'm8']), // 演示：主界面已选中 3 张
  mainLoading: true,

  albumTagId: null,          // 当前虚拟相册所属标签 id
  albumImages: [],
  albumLoading: true,
  albumSelectionMode: false, // 相册内图片多选模式
  albumSelected: new Set(),
  albumSort: { type: 'name', dir: 'asc' }, // type: name | time
  albumMenu: null,           // 'sort' | 'more' | null（相册顶栏下拉）
  showColsModal: false,      // 网格列数对话框
  albumCols: 3,
  lightboxIdx: null,         // 大图预览索引（null=关闭）

  toast: null,               // { msg, kind }
};
