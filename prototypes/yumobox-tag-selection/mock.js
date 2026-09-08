// ============================================================
// mock.js — 单一数据源（原型专用，无真实后端）
// 图片统一走 trae 文生图端点：原型离线可打开、视觉统一
// ============================================================

const PIXEL_STYLE = '16-bit pixel art, retro game style, crisp pixels, vibrant colors, clean composition, high detail';

// trae 文生图端点封装：仅用于原型 mock 图
function px(prompt, size = 'square_hd') {
  const full = prompt + '，' + PIXEL_STYLE;
  return 'https://trae-api-cn.mchost.guru/api/ide/v1/text_to_image?prompt=' +
    encodeURIComponent(full) + '&image_size=' + size;
}

// 相册图片的 6 个派生角度（按标签名生成，保证跨页数据一致）
const ALBUM_ANGLES = [
  (n) => n + '主题像素画：主场景全景',
  (n) => n + '主题像素画：近景细节特写',
  (n) => n + '主题像素画：黄昏暖色光线',
  (n) => n + '主题像素画：清晨冷色光线',
  (n) => n + '主题像素画：夜景灯光氛围',
  (n) => n + '主题像素画：广角俯瞰构图',
];

const DB = {
  // 主界面照片网格（像素画）
  mainImages: [
    '夕阳下的像素小镇街道', '像素风森林湖泊清晨', '像素风霓虹夜市一角',
    '像素风雪山日出', '像素风海边灯塔黄昏', '像素风猫咪趴在草丛',
    '像素风汉堡特写', '像素风赛博朋克雨夜街道', '像素风花田与蜜蜂',
    '像素风冒险者角色立绘', '像素风山巅城堡', '像素风星空下的帐篷',
  ].map((p, i) => ({ id: 'm' + i, uri: px(p), name: p })),

  // 标签树：children 为子标签（列表视图白底），referencedIds 为引用标签（灰字）
  // 有引用标签的本体标签归入列表视图上半分组（与 App 行为一致）
  tags: [
    { id: 1,  name: '风景',    directCount: 12, totalCount: 36, children: ['山峰', '海边'], referencedIds: [] },
    { id: 2,  name: '像素画',  directCount: 8,  totalCount: 24, children: [], referencedIds: [] },
    { id: 3,  name: '人物',    directCount: 5,  totalCount: 31, children: ['二次元', '真人'], referencedIds: [4] },
    { id: 4,  name: '头像',    directCount: 9,  totalCount: 9,  children: [], referencedIds: [] },
    { id: 5,  name: '表情包',  directCount: 15, totalCount: 47, children: [], referencedIds: [] },
    { id: 6,  name: '游戏截图', directCount: 6,  totalCount: 6,  children: [], referencedIds: [] },
    { id: 7,  name: '美食',    directCount: 11, totalCount: 11, children: [], referencedIds: [] },
    { id: 8,  name: '猫猫',    directCount: 7,  totalCount: 20, children: [], referencedIds: [] },
    { id: 9,  name: '建筑',    directCount: 4,  totalCount: 4,  children: [], referencedIds: [] },
  ],
};

// 派生字段：封面 + 相册图片（避免手写几十条提示词，且跨页一致）
DB.tags.forEach((t) => {
  t.cover = px(t.name + '主题像素画缩略图');
  t.album = ALBUM_ANGLES.map((fn) => px(fn(t.name)));
});
