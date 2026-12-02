<script setup lang="ts">
/**
 * 工作流风格 DAG 节点：统一中性外观，图标按节点子类型选择专业线性 SVG。
 * - 触发器节点左侧（流程入口侧）上下两个角弧度更大，画布上一眼可辨；
 * - 左进右出的连接点与流程 JSON 的 in/out handle 对应；
 * - 执行成功后右下角显示绿色勾选，失败显示红色叹号；
 * - 单击由画布负责选中/拖动，双击打开属性面板；空白处左键拖框可多选后一起拖动。
 */
import { computed } from 'vue'
import { Handle, Position } from '@vue-flow/core'
import NodeIcon from './NodeIcon.vue'
import AppIcon from './AppIcon.vue'

const props = defineProps<{
  id: string
  data: {
    title: string
    subtype: string
    type: string
    config?: Record<string, any>
    summary?: string
    accent?: string
    soft?: string
    icon?: string
    runStatus?: string
    boxSelected?: boolean
    inputCount?: number
    readonly?: boolean
  }
  selected?: boolean
}>()

// 与后端 node-definitions.json 的 subtype 对齐：同类节点用同一图标，颜色不再按类型区分
const SUBTYPE_ICON: Record<string, string> = {
  schedule: 'clock', manual: 'hand',
  opcua: 'chip', modbus: 'chip', mqtt: 'cloud', http: 'globe', kafka: 'layers',
  mysql: 'database', oracle: 'database', postgres: 'database',
  sqlserver: 'database', mongodb: 'database',
  nodejs: 'code', python: 'code',
  condition: 'branch', filter: 'filter', merge: 'merge', delay: 'hourglass', loop: 'loop',
  timeseries: 'database', feishu_bitable: 'table', webhook: 'send', alert: 'bell'
}
const TYPE_ICON: Record<string, string> = {
  trigger: 'clock', source: 'database', code: 'code', logic: 'branch', output: 'send'
}
const iconName = computed(() =>
  SUBTYPE_ICON[props.data.subtype] || TYPE_ICON[props.data.type] || 'cube')
// 图标配色由页面按节点类型下发，未下发时回退中性灰
const accent = computed(() => props.data.accent || '#475569')
const soft = computed(() => props.data.soft || '#f1f5f9')

/** 条件分支必须有两个独立输出端口，才能分别连接不同的下游节点（提供 true/false 分支）。 */
const isCondition = computed(() => props.data.type === 'logic' && props.data.subtype === 'condition')

/** 循环分批节点：loop 出口连循环体并接回本节点，done 出口连收尾节点。 */
const isLoop = computed(() => props.data.type === 'logic' && props.data.subtype === 'loop')

/** 合并节点按上游连线数量渲染独立输入端口（工作流风格），每条连线占一个箭头位置。 */
const isMerge = computed(() => props.data.type === 'logic' && props.data.subtype === 'merge')
const mergeInputs = computed<number[]>(() => {
  const count = Math.max(1, Number(props.data.inputCount) || 1)
  return Array.from({ length: count }, (_, i) => i)
})
function mergeTop(index: number, total: number) {
  return `${((index + 1) * 100) / (total + 1)}%`
}

/** 工具栏动作通过全局事件交给编排页（VueFlow 内部渲染节点组件，emit 不会直达页面）。 */
function fire(action: 'run' | 'duplicate' | 'delete') {
  window.dispatchEvent(new CustomEvent('dflow:node-action', { detail: { action, id: props.id } }))
}
</script>

<template>
  <div
    class="dflow-node-wrap"
    :class="{ 'is-selected': selected || data.boxSelected, 'is-trigger': data.type === 'trigger', 'is-success': data.runStatus === 'SUCCESS', 'is-failed': data.runStatus === 'FAILED' }"
    :style="{ '--accent': accent, '--soft': soft }"
    :title="`${data.title}${data.summary ? ' · ' + data.summary : ''}（双击配置）`"
  >
    <!-- 悬浮/选中时显出的快捷工具栏：执行、复制、删除；日志页只读不显示 -->
    <div v-if="!data.readonly" class="dflow-node-toolbar nodrag nopan"
         @mousedown.stop @dblclick.stop>
      <button class="tool-btn run" title="从这里执行：触发节点连带下游，其他节点连带上游" @click.stop="fire('run')">
        <AppIcon name="play" :size="12" />
      </button>
      <button class="tool-btn" title="复制一个独立节点（不带连线）" @click.stop="fire('duplicate')">
        <AppIcon name="copy" :size="12" />
      </button>
      <button class="tool-btn danger" title="删除这个节点" @click.stop="fire('delete')">
        <AppIcon name="trash" :size="12" />
      </button>
    </div>
    <div class="dflow-node">
      <!-- 触发器没有输入连接点；合并节点按上游数量给出多个输入端口；其余节点左进右出 -->
      <template v-if="isMerge">
        <Handle v-for="i in mergeInputs" :key="`merge-in-${i}`" :id="`in-${i}`"
                type="target" :position="Position.Left"
                class="dflow-handle dflow-handle-in merge-handle"
                :style="{ top: mergeTop(i, mergeInputs.length) }" />
        <span v-for="i in mergeInputs" :key="`merge-tag-${i}`" v-show="mergeInputs.length > 1"
              class="merge-port-tag" :style="{ top: mergeTop(i, mergeInputs.length) }">{{ i + 1 }}</span>
      </template>
      <Handle v-else-if="data.type !== 'trigger'" id="in" type="target" :position="Position.Left" class="dflow-handle dflow-handle-in" />
      <div class="dflow-node-icon"><NodeIcon :name="iconName" /></div>
      <span v-if="data.runStatus === 'SUCCESS'" class="dflow-run-badge success" title="该节点执行成功">✓</span>
      <span v-else-if="data.runStatus === 'FAILED'" class="dflow-run-badge failed" title="该节点执行失败">!</span>
      <span v-else-if="data.runStatus === 'RUNNING'" class="dflow-run-badge running" title="执行中">…</span>
      <template v-if="isCondition">
        <Handle id="true" type="source" :position="Position.Right" class="dflow-handle dflow-handle-out branch-true" :style="{ top: '38%' }" />
        <span class="branch-tag branch-tag-true" title="条件成立的输出端口">true</span>
        <Handle id="false" type="source" :position="Position.Right" class="dflow-handle dflow-handle-out branch-false" :style="{ top: '74%' }" />
        <span class="branch-tag branch-tag-false" title="条件不成立的输出端口">false</span>
      </template>
      <template v-else-if="isLoop">
        <Handle id="loop" type="source" :position="Position.Right" class="dflow-handle dflow-handle-out branch-true" :style="{ top: '38%' }" />
        <span class="branch-tag branch-tag-true" title="循环体端口：连到循环体并把末端接回本节点">loop</span>
        <Handle id="done" type="source" :position="Position.Right" class="dflow-handle dflow-handle-out branch-false" :style="{ top: '74%' }" />
        <span class="branch-tag branch-tag-false" title="完成端口：循环结束后从这里流出">done</span>
      </template>
      <Handle v-else id="out" type="source" :position="Position.Right" class="dflow-handle dflow-handle-out" />
    </div>
    <div class="dflow-node-name">{{ data.title }}</div>
  </div>
</template>

<style scoped>
.dflow-node-wrap {
  --accent: #475569;
  --soft: #f1f5f9;
  position: relative;
  width: 48px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  user-select: none;
}
/* 悬浮/选中时浮在节点上方的快捷操作条：无底色、无边框，紧凑排列 */
.dflow-node-toolbar {
  position: absolute;
  top: -23px;
  left: 50%;
  transform: translateX(-50%);
  display: flex;
  gap: 0;
  padding: 0;
  background: transparent;
  border: 0;
  border-radius: 0;
  box-shadow: none;
  opacity: 0;
  visibility: hidden;
  z-index: 12;
  pointer-events: none;
  transition: opacity .12s ease;
}
.dflow-node-wrap:hover .dflow-node-toolbar,
.dflow-node-wrap.is-selected .dflow-node-toolbar {
  opacity: 1;
  visibility: visible;
  pointer-events: all;
}
.tool-btn {
  width: 18px;
  height: 18px;
  box-sizing: border-box;
  display: grid;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #64748b;
  cursor: pointer;
  transition: color .12s ease;
}
.tool-btn:hover { color: #0f172a; }
.tool-btn.run:hover { color: #059669; }
.tool-btn.danger:hover { color: #dc2626; }
.dflow-node {
  position: relative;
  width: 48px;
  height: 48px;
  box-sizing: border-box;
  display: grid;
  place-items: center;
  background: #fff;
  border: 1px solid #cbd5e1;
  border-radius: 8px;
  color: #334155;
  cursor: grab;
  transition: box-shadow .18s ease, transform .18s ease, border-color .18s ease;
  box-shadow: 0 1px 4px rgba(15, 23, 42, .08);
}
.dflow-node-wrap.is-trigger .dflow-node { border-radius: 19px 8px 8px 19px; }
.dflow-node-wrap:hover .dflow-node { box-shadow: 0 6px 18px rgba(15, 23, 42, .15); transform: translateY(-1px); }
.dflow-node:active { cursor: grabbing; }
.dflow-node-wrap.is-selected .dflow-node {
  border-color: #3b82f6;
  border-width: 2px;
  box-shadow: 0 0 0 4px rgba(59, 130, 246, .2), 0 8px 20px rgba(15, 23, 42, .16);
}
.dflow-node-wrap.is-success .dflow-node { border-color: #16a34a; }
.dflow-node-wrap.is-failed .dflow-node { border-color: #dc2626; }
.dflow-node-icon {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  display: grid;
  place-items: center;
  /* 按节点类型着色的浅色底 + 主题色图标，与原型图一致 */
  background: var(--soft);
  color: var(--accent);
}
.dflow-node-icon :deep(.dflow-icon-svg) { width: 20px; height: 20px; }
.dflow-node-name {
  max-width: 90px;
  font-size: 11px;
  font-weight: 700;
  line-height: 1.25;
  text-align: center;
  color: #334155;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.dflow-run-badge {
  position: absolute;
  right: -4px;
  bottom: -4px;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  color: #fff;
  font-size: 9px;
  font-weight: 700;
  line-height: 1;
  border: 1.5px solid #fff;
  z-index: 4;
}
.dflow-run-badge.success { background: #16a34a; }
.dflow-run-badge.failed { background: #dc2626; }
.dflow-run-badge.running { background: #2563eb; }
/* 连接点：左进右出，放大命中区域，hover 高亮 */
.dflow-handle {
  width: 9px !important;
  height: 9px !important;
  background: #fff !important;
  border: 1.5px solid var(--accent) !important;
  cursor: crosshair !important;
  transition: transform .15s ease, background .15s ease, box-shadow .15s ease;
  z-index: 3;
}
.dflow-handle::after {
  content: '';
  position: absolute;
  inset: -8px;
  border-radius: 50%;
}
.dflow-handle:hover {
  transform: scale(1.4);
  background: var(--accent) !important;
  box-shadow: 0 0 0 5px rgba(71, 85, 105, .18);
}
.vue-flow__handle.connectingto { background: var(--accent) !important; transform: scale(1.5); }
/* 条件节点的两个输出端口用颜色区分，连线从各自端口拖出 */
.dflow-handle.branch-true { border-color: #059669 !important; background: #ecfdf5 !important; }
.dflow-handle.branch-false { border-color: #dc2626 !important; background: #fef2f2 !important; }
/* 分支标签：紧贴端口右侧的小字标签，显示完整单词（true/false、loop/done），不遮挡连线拖拽 */
.branch-tag {
  position: absolute;
  left: calc(100% + 4px);
  padding: 0 4px;
  height: 14px;
  min-width: 18px;
  box-sizing: border-box;
  border-radius: 7px;
  font-size: 9px;
  font-weight: 500;
  line-height: 12px;
  text-align: center;
  white-space: nowrap;
  z-index: 5;
  pointer-events: none;
}
.branch-tag-true { top: calc(38% - 7px); color: #0f766e; background: #ecfdf5; border: 1px solid #d1fae5; }
.branch-tag-false { top: calc(74% - 7px); color: #b91c1c; background: #fef2f2; border: 1px solid #fee2e2; }
/* 合并节点：左侧多个输入端口按连线数量均匀分布，旁边标注序号 */
.dflow-handle.merge-handle { border-color: #7c3aed !important; }
.merge-port-tag {
  position: absolute;
  left: -10px;
  transform: translateY(-50%);
  min-width: 10px;
  height: 10px;
  padding: 0 2px;
  border-radius: 3px;
  background: #ede9fe;
  color: #6d28d9;
  font-size: 8px;
  font-weight: 700;
  line-height: 10px;
  text-align: center;
  pointer-events: none;
  z-index: 2;
}
</style>
