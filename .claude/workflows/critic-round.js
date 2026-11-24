// critic-round.js —— 一轮多视角挑刺流水线
//
// 定位：只负责「找茬」，绝不修代码。干活（探索/施工/验收）由团队台本负责，
//       本 workflow 只干挑刺这一格，产出一份结构化清单交回主代理（调度员）。
//
// 内部层次（正常 2 层，升级门触发则 3 层）：
//   ① 并行扇出：N 路「找茬的」同时开跑（默认四路：正确性/回归/兼容/性能）
//   ② 汇总：一位「判卷的」去伪 + 定级 + 自主判断要不要加派
//   ③ 可选：判卷的判定高风险 → 再派 1~2 路补充「找茬的」→ 判卷的二次汇总
//
// 硬约束（写在代码里，不靠自觉）：
//   - 找茬的一律 agentType: 'Explore'（物理只读，碰不了代码）
//   - 每轮都是全新的一次性子代理，无记忆 —— 天然满足"换人挑刺"
//   - 所有带 schema 的子代理，prompt 末尾写死"必须调用 StructuredOutput，否则流程中断"

export const meta = {
  name: 'critic-round',
  description: '一轮多视角挑刺：并行 N 路只读找茬 → 判卷去伪定级 →（可选）升级补充 → 返回结构化 findings',
  phases: [
    { title: '找茬', detail: 'N 路只读 critic 并行，各看一个视角' },
    { title: '判卷', detail: '去伪存真 + 定级 + 判断是否需升级' },
    { title: '升级', detail: '仅在判卷判定高风险时，补派 1~2 路新视角' },
    { title: '终裁', detail: '汇总最终清单' },
  ],
}

// ─────────────────────────────────────────────────────────────
// 入参（由调度员传）：
//   args.diff       字符串 —— 本轮改动（git diff 或改动摘要），必填
//   args.intent     字符串 —— 本轮修改意图／需求，必填
//   args.known      数组   —— 前几轮已知未修项，可选
//   args.lenses     数组   —— 只挑这几路视角，可选；缺省=四路全开
//   args.escalate   布尔   —— 是否允许判卷的触发升级门，默认 true
//   args.maxEscalate 数    —— 升级补充路数上限，默认 2
// ─────────────────────────────────────────────────────────────

const ALL_LENSES = [
  {
    key: 'correctness',
    name: '正确性',
    prompt: '确认改动是否真的把声称的问题修对了、逻辑有没有写反、边界/空值/并发是否被照顾。',
  },
  {
    key: 'regression',
    name: '回归',
    prompt: '找出这次改动新引入的坑：原本正常的行为是否被打破、调用方是否被波及、状态是否残留。',
  },
  {
    key: 'compat',
    name: '兼容',
    prompt: '检查多 Android 版本(8~16)/多机型/权限差异下是否退化，是否有只在某些版本才炸的写法。',
  },
  {
    key: 'perf',
    name: '性能',
    prompt: '检查帧/耗时/内存/主线程阻塞：有没有 O(n²)、无谓重算、主线程 IO、频繁重组、大对象驻留。',
  },
]

const diff = String(args?.diff ?? '').trim()
const intent = String(args?.intent ?? '').trim()
const known = Array.isArray(args?.known) ? args.known : []
const allowEscalate = args?.escalate !== false
const maxEscalate = Number.isFinite(args?.maxEscalate) ? Math.max(1, args.maxEscalate) : 2

if (!diff) {
  log('缺 args.diff，无法挑刺。请调度员传入本轮改动。')
  return { error: 'missing args.diff', findings: [] }
}

// 选路：显式传了 lenses 就只用那几路，否则四路全开
let lenses = ALL_LENSES
if (Array.isArray(args?.lenses) && args.lenses.length) {
  const wanted = new Set(args.lenses.map(String))
  const picked = ALL_LENSES.filter((l) => wanted.has(l.key))
  if (picked.length) lenses = picked
}

const knownBlock = known.length
  ? `\n【前几轮已知未修项（不要重复报，除非这轮又恶化了）】\n${known
      .map((k, i) => `${i + 1}. ${typeof k === 'string' ? k : JSON.stringify(k)}`)
      .join('\n')}\n`
  : ''

// 公共交接单：每路 critic 都拿到同样的事实底座
function briefing(lens) {
  return `你是一位只读挑刺专家，本轮视角 = 【${lens.name}】。${lens.prompt}

你不能修改任何文件，也不需要跑命令；只读文件、看下面这份改动清单，凭证据找茬。

【本轮修改意图】
${intent || '（调度员未提供，按 diff 自行推断）'}

【本轮改动】
${diff}
${knownBlock}
【输出要求】
- 只报你真能在代码里指出位置的项，每条必须带 文件:行 或具体代码引用。
- 纯风格偏好、"为挑而挑"、无法证实的猜测，一律不报。
- 若本视角下没发现问题，findings 返回空数组。
- 严格按下面的 schema 输出，**必须调用 StructuredOutput，否则整条流程会中断**。`
}

const FINDINGS_SCHEMA = {
  type: 'object',
  additionalProperties: false,
  required: ['lens', 'findings'],
  properties: {
    lens: { type: 'string' },
    findings: {
      type: 'array',
      items: {
        type: 'object',
        additionalProperties: false,
        required: ['location', 'problem', 'severity', 'confidence', 'evidence'],
        properties: {
          location: { type: 'string', description: '文件:行，或明确代码位置' },
          problem: { type: 'string', description: '问题是什么（大白话）' },
          severity: { type: 'string', enum: ['must-fix', 'should-fix', 'minor'] },
          confidence: { type: 'number', description: '0~1，越高越确定' },
          evidence: { type: 'string', description: '支撑证据：代码引用/调用链/复现思路' },
        },
      },
    },
  },
}

const JUDGE_SCHEMA = {
  type: 'object',
  additionalProperties: false,
  required: ['confirmed', 'rejectedCount', 'needEscalate', 'escalateLenses', 'summary'],
  properties: {
    confirmed: {
      type: 'array',
      items: {
        type: 'object',
        additionalProperties: false,
        required: ['location', 'problem', 'severity', 'evidence', 'fromLens'],
        properties: {
          location: { type: 'string' },
          problem: { type: 'string' },
          severity: { type: 'string', enum: ['must-fix', 'should-fix', 'minor'] },
          evidence: { type: 'string' },
          fromLens: { type: 'string' },
        },
      },
    },
    rejectedCount: { type: 'number', description: '被驳掉的假阳性条数' },
    needEscalate: { type: 'boolean', description: '是否需要补派新视角再挑一轮' },
    escalateLenses: {
      type: 'array',
      description: 'needEscalate 为 true 时要补的具体视角描述',
      items: { type: 'string' },
    },
    summary: { type: 'string', description: '一句话总结本轮整体结论' },
  },
}

// ── ① 并行扇出：N 路找茬同时开跑 ──
phase('找茬')
log(`开 ${lenses.length} 路：${lenses.map((l) => l.name).join(' / ')}`)

const raw = await parallel(
  lenses.map((lens) => () =>
    agent(briefing(lens), {
      label: `找茬:${lens.name}`,
      phase: '找茬',
      agentType: 'Explore',
      schema: FINDINGS_SCHEMA,
    }).then((r) => (r ? { ...r, lens: r.lens || lens.name } : null))
  )
)

const perLens = raw.filter(Boolean)
const allFindings = perLens.flatMap((r) =>
  (r.findings || []).map((f) => ({ ...f, fromLens: r.lens }))
)
log(`收到 ${allFindings.length} 条原始 findings（去伪前）`)

// ── ② 判卷：去伪 + 定级 + 判断是否升级 ──
phase('判卷')

function judgePrompt(findings, round) {
  return `你是判卷的（主任医师），不是挑刺的人。你的活只有三件：
1) 把下面 ${findings.length} 条原始 findings 去重、剔除假阳性与"为挑而挑"、给每条定级（must-fix / should-fix / minor）；
2) 判断是否需要补派新视角再挑一轮（needEscalate）——只有当改动碰了高风险面（权限/并发/安全/数据迁移）或你对现有结论明显没把握时才置 true；
3) 一句话总结。

不要自己新增 findings；你发现的疑点只能体现在 needEscalate/escalateLenses 里，交给下一轮独立 critic 核实。

【本轮修改意图】
${intent}

【原始 findings（第 ${round} 轮）】
${JSON.stringify(findings, null, 2)}

严格按 schema 输出，**必须调用 StructuredOutput，否则整条流程会中断**。`
}

const round1 = await agent(judgePrompt(allFindings, 1), {
  label: '判卷:R1',
  phase: '判卷',
  schema: JUDGE_SCHEMA,
})

let finalConfirmed = round1?.confirmed ?? []
let rejected = round1?.rejectedCount ?? 0
let escalateInfo = null

// ── ③ 升级门（可选）：判卷判高风险 → 补派 1~2 路全新视角 ──
if (allowEscalate && round1?.needEscalate && (round1.escalateLenses?.length ?? 0) > 0) {
  phase('升级')
  const extra = round1.escalateLenses.slice(0, maxEscalate)
  log(`判卷要求升级，补派 ${extra.length} 路：${extra.join(' / ')}`)

  const extraRaw = await parallel(
    extra.map((lensDesc, i) => () =>
      agent(briefing({ name: `升级-${i + 1}`, prompt: lensDesc }), {
        label: `找茬:升级${i + 1}`,
        phase: '升级',
        agentType: 'Explore',
        schema: FINDINGS_SCHEMA,
      }).then((r) => (r ? { ...r, lens: r.lens || `升级-${i + 1}` } : null))
    )
  )
  const extraFindings = extraRaw
    .filter(Boolean)
    .flatMap((r) => (r.findings || []).map((f) => ({ ...f, fromLens: r.lens })))

  if (extraFindings.length) {
    phase('终裁')
    const round2 = await agent(judgePrompt(extraFindings, 2), {
      label: '判卷:R2',
      phase: '终裁',
      schema: JUDGE_SCHEMA,
    })
    // 二次汇总：合并两轮确认项（按 location+problem 粗去重）
    const seen = new Set()
    const merged = []
    for (const f of [...finalConfirmed, ...(round2?.confirmed ?? [])]) {
      const k = `${f.location}||${f.problem}`
      if (!seen.has(k)) {
        seen.add(k)
        merged.push(f)
      }
    }
    finalConfirmed = merged
    rejected += round2?.rejectedCount ?? 0
    escalateInfo = { reasons: extra, extraRaised: extraFindings.length }
  } else {
    escalateInfo = { reasons: extra, extraRaised: 0 }
  }
}

// ── 返回给调度员（结构化） ──
const mustFix = finalConfirmed.filter((f) => f.severity === 'must-fix')
const shouldFix = finalConfirmed.filter((f) => f.severity === 'should-fix')
const minor = finalConfirmed.filter((f) => f.severity === 'minor')

log(
  `终裁完成：必修 ${mustFix.length} / 建议 ${shouldFix.length} / 可忽略 ${minor.length}（驳回 ${rejected}）`
)

return {
  round: 1,
  intent,
  lenses: lenses.map((l) => l.name),
  confirmed: finalConfirmed,
  mustFix,
  shouldFix,
  minor,
  rejectedCount: rejected,
  escalate: escalateInfo,
  summary: round1?.summary ?? '',
  // 交给调度员回派施工队时可直接用的文字清单
  handoff: finalConfirmed
    .filter((f) => f.severity !== 'minor')
    .map((f) => `- [${f.severity}] ${f.location}：${f.problem}（依据：${f.evidence}）`)
    .join('\n'),
}
