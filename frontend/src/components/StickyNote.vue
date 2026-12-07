<script setup lang="ts">
/**
 * 画布便签（sticky note）：只承载说明文字，不渲染任何连接点，因此无法与流程节点连线。
 * - 内容用轻量 Markdown 渲染器展示，配色与尺寸随便签一起保存；
 * - 悬浮 / 获得焦点 / 选中时顶部浮现工具栏：编辑、复制、改颜色、删除；
 * - 四边 + 四角共 8 个低调手柄可鼠标拖拽调整尺寸，拖左/上边会同步移动便签位置；
 * - data.readonly 用于执行日志的只读流程图，不显示工具栏与调整手柄。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import AppIcon from './AppIcon.vue'
import { renderMarkdown } from '../utils/markdown'
import { NOTE_COLORS, noteColorToHex, resolveNoteTheme } from '../utils/noteColor'

const props = defineProps<{
  id: string
  data: {
    content?: string
    color?: string
    width?: number
    height?: number
    boxSelected?: boolean
    readonly?: boolean
  }
  selected?: boolean
  position?: { x: number; y: number }
}>()

type ResizeEdge = 'n' | 's' | 'e' | 'w' | 'nw' | 'ne' | 'sw' | 'se'
const HANDLES: { edge: ResizeEdge; cursor: string }[] = [
  { edge: 'n', cursor: 'ns-resize' },
  { edge: 's', cursor: 'ns-resize' },
  { edge: 'e', cursor: 'ew-resize' },
  { edge: 'w', cursor: 'ew-resize' },
  { edge: 'nw', cursor: 'nwse-resize' },
  { edge: 'ne', cursor: 'nesw-resize' },
  { edge: 'sw', cursor: 'nesw-resize' },
  { edge: 'se', cursor: 'nwse-resize' }
]

const rootRef = ref<HTMLElement>()
const theme = computed(() => resolveNoteTheme(props.data.color))
const customHex = computed(() => noteColorToHex(props.data.color))
// 拖拽最小尺寸为默认尺寸的一半；缺省值仍是 160×100
const width = computed(() => Math.max(80, Number(props.data.width) || 160))
const height = computed(() => Math.max(50, Number(props.data.height) || 100))
const html = computed(() => renderMarkdown(props.data.content || ''))
const interactive = computed(() => !props.data.readonly)
const focused = ref(false)
const colorOpen = ref(false)

function fire(action: 'edit' | 'duplicate' | 'delete' | 'resize-start' | 'color', color?: string) {
  window.dispatchEvent(new CustomEvent('dflow:note-action', {
    detail: { action, id: props.id, color }
  }))
}

function onFocusIn() { focused.value = true }
function onFocusOut(e: FocusEvent) {
  const root = e.currentTarget as HTMLElement
  const next = e.relatedTarget as Node | null
  if (next && root.contains(next)) return
  focused.value = false
  colorOpen.value = false
}

/** 点击空白画布时由编排页广播，主动清掉焦点（VueFlow 不会让节点自然 blur）。 */
function onCanvasBlur() {
  focused.value = false
  colorOpen.value = false
  rootRef.value?.blur()
}
onMounted(() => window.addEventListener('dflow:canvas-blur', onCanvasBlur))
onBeforeUnmount(() => window.removeEventListener('dflow:canvas-blur', onCanvasBlur))

function pickColor(color: string) {
  colorOpen.value = false
  fire('color', color)
}

function onCustomColorInput(e: Event) {
  pickColor((e.target as HTMLInputElement).value)
}

// ---- 8 向拖拽缩放：只把屏幕像素增量交给画布父组件，由父组件按当前缩放换算 ----
let resizing: {
  x: number; y: number; width: number; height: number
  left: number; top: number; edge: ResizeEdge
} | null = null

function startResize(e: MouseEvent, edge: ResizeEdge) {
  if (!interactive.value || e.button !== 0) return
  e.preventDefault()
  e.stopPropagation()
  fire('resize-start')
  resizing = {
    x: e.clientX, y: e.clientY,
    width: width.value, height: height.value,
    left: Number(props.position?.x) || 0,
    top: Number(props.position?.y) || 0,
    edge
  }
  window.addEventListener('mousemove', onResizeMove)
  window.addEventListener('mouseup', endResize)
}

function onResizeMove(e: MouseEvent) {
  if (!resizing) return
  window.dispatchEvent(new CustomEvent('dflow:note-resize', {
    detail: {
      id: props.id,
      dx: e.clientX - resizing.x,
      dy: e.clientY - resizing.y,
      startWidth: resizing.width,
      startHeight: resizing.height,
      startX: resizing.left,
      startY: resizing.top,
      edge: resizing.edge
    }
  }))
}

function endResize() {
  window.removeEventListener('mousemove', onResizeMove)
  window.removeEventListener('mouseup', endResize)
  resizing = null
}
onBeforeUnmount(endResize)
</script>

<template>
  <div
    ref="rootRef"
    class="sticky-note"
    :class="{ 'is-selected': selected || data.boxSelected, 'is-focused': focused, readonly: !interactive }"
    :style="{
      width: width + 'px', height: height + 'px',
      '--note-bg': theme.bg, '--note-border': theme.border,
      '--note-text': theme.text, '--note-accent': theme.accent
    }"
    :title="interactive ? '便签：仅用于记录说明，双击编辑，拖拽边缘调整大小，不能连线' : '便签：说明文字'"
    tabindex="0"
    @focusin="onFocusIn"
    @focusout="onFocusOut"
  >
    <div v-if="interactive" class="note-toolbar nodrag nopan" @mousedown.stop @dblclick.stop>
      <button class="note-tool" title="编辑便签" @click.stop="fire('edit')">
        <AppIcon name="edit" :size="12" />
      </button>
      <button class="note-tool" title="复制便签" @click.stop="fire('duplicate')">
        <AppIcon name="copy" :size="12" />
      </button>
      <button class="note-tool" title="修改颜色" @click.stop="colorOpen = !colorOpen">
        <AppIcon name="palette" :size="12" />
      </button>
      <button class="note-tool danger" title="删除便签" @click.stop="fire('delete')">
        <AppIcon name="trash" :size="12" />
      </button>
      <div v-if="colorOpen" class="note-colors nodrag nopan" @mousedown.stop @click.stop>
        <button v-for="color in NOTE_COLORS" :key="color.key" class="note-color-dot"
                :class="{ active: (data.color || 'yellow') === color.key }"
                :style="{ background: color.bg, borderColor: resolveNoteTheme(color.key).border }"
                :title="color.label" @click.stop="pickColor(color.key)" />
        <label class="note-color-dot custom" title="自定义颜色">
          <input type="color" :value="customHex" @input="onCustomColorInput"
                 @mousedown.stop @click.stop />
        </label>
      </div>
    </div>
    <div class="note-body" v-html="html"></div>
    <div v-if="!html" class="note-placeholder">双击这里写点笔记…</div>
    <template v-if="interactive">
      <div v-for="h in HANDLES" :key="h.edge"
           class="note-handle nodrag nopan" :class="'handle-' + h.edge"
           :style="{ cursor: h.cursor }" :title="'拖拽调整大小（' + h.edge + '）'"
           @mousedown="startResize($event, h.edge)" @dblclick.stop></div>
    </template>
  </div>
</template>

<style scoped>
.sticky-note {
  position: relative;
  box-sizing: border-box;
  padding: 8px 10px;
  border: 1px solid var(--note-border);
  border-radius: 4px;
  background: var(--note-bg);
  color: var(--note-text);
  box-shadow: 0 3px 10px rgba(15, 23, 42, .1);
  cursor: grab;
  user-select: none;
  transition: box-shadow .15s ease;
}
.sticky-note:active { cursor: grabbing; }
.sticky-note:hover { box-shadow: 0 8px 20px rgba(15, 23, 42, .16); }
.sticky-note.is-selected,
.sticky-note.is-focused {
  box-shadow: 0 0 0 2px #3b82f6, 0 0 0 6px rgba(59, 130, 246, .2), 0 8px 20px rgba(15, 23, 42, .16);
}
.sticky-note:focus { outline: none; }
.sticky-note.readonly { cursor: default; }
.note-toolbar {
  position: absolute;
  top: -22px;
  right: 0;
  display: flex;
  gap: 0;
  opacity: 0;
  visibility: hidden;
  pointer-events: none;
  transition: opacity .12s ease;
  z-index: 8;
}
.sticky-note:hover .note-toolbar,
.sticky-note.is-selected .note-toolbar,
.sticky-note.is-focused .note-toolbar {
  opacity: 1;
  visibility: visible;
  pointer-events: all;
}
.note-tool {
  width: 18px;
  height: 18px;
  display: grid;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #64748b;
  cursor: pointer;
}
.note-tool:hover { color: #0f172a; background: rgba(15, 23, 42, .06); }
.note-tool.danger:hover { color: #dc2626; }
.note-colors {
  position: absolute;
  top: 20px;
  right: 0;
  display: flex;
  gap: 4px;
  padding: 5px;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #fff;
  box-shadow: 0 6px 16px rgba(15, 23, 42, .14);
}
.note-color-dot {
  width: 14px;
  height: 14px;
  padding: 0;
  border: 1px solid;
  border-radius: 50%;
  cursor: pointer;
}
.note-color-dot.active { box-shadow: 0 0 0 2px #3b82f6; }
.note-color-dot.custom {
  position: relative;
  overflow: hidden;
  border-color: #cbd5e1;
  background: conic-gradient(#f87171, #fbbf24, #4ade80, #60a5fa, #c084fc, #f87171);
  cursor: pointer;
}
.note-color-dot.custom input {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  padding: 0;
  border: 0;
  opacity: 0;
  cursor: pointer;
}
.note-body {
  height: 100%;
  overflow: auto;
  font-size: 8px;
  line-height: 1.5;
  word-break: break-word;
  scrollbar-width: thin;
}
.note-body :deep(h1), .note-body :deep(h2), .note-body :deep(h3),
.note-body :deep(h4), .note-body :deep(h5), .note-body :deep(h6) {
  margin: 0 0 4px;
  font-weight: 700;
  line-height: 1.25;
  color: var(--note-text);
}
.note-body :deep(h1) { font-size: 12px; }
.note-body :deep(h2) { font-size: 11px; }
.note-body :deep(h3) { font-size: 10px; }
.note-body :deep(h4), .note-body :deep(h5), .note-body :deep(h6) { font-size: 9px; }
.note-body :deep(p) { margin: 0 0 4px; }
.note-body :deep(ul), .note-body :deep(ol) { margin: 0 0 4px; padding-left: 12px; }
.note-body :deep(li) { margin: 1px 0; }
.note-body :deep(blockquote) {
  margin: 0 0 4px;
  padding: 1px 0 1px 5px;
  border-left: 2px solid var(--note-accent);
  opacity: .85;
}
.note-body :deep(code) {
  padding: 1px 3px;
  border-radius: 3px;
  background: rgba(127, 127, 127, .22);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 8px;
}
.note-body :deep(.md-code) {
  position: relative;
  margin: 0 0 4px;
  padding: 5px;
  border-radius: 4px;
  background: rgba(127, 127, 127, .22);
  overflow: auto;
}
.note-body :deep(.md-code code) { padding: 0; background: transparent; }
.note-body :deep(.md-code-lang) {
  display: block;
  margin-bottom: 2px;
  font-size: 7px;
  text-transform: uppercase;
  opacity: .6;
}
.note-body :deep(a) { color: var(--note-accent); text-decoration: underline; }
.note-body :deep(hr) { border: 0; border-top: 1px solid var(--note-border); margin: 4px 0; }
.note-placeholder {
  position: absolute;
  top: 8px;
  left: 10px;
  font-size: 8px;
  opacity: .55;
  pointer-events: none;
}
/* 四边 + 四角手柄：默认隐藏，悬浮/选中/聚焦时才淡淡显示，不用醒目的彩色标记 */
.note-handle {
  position: absolute;
  width: 6px;
  height: 6px;
  border: 1px solid rgba(100, 116, 139, .75);
  border-radius: 1px;
  background: rgba(255, 255, 255, .9);
  opacity: 0;
  transition: opacity .12s ease;
  z-index: 7;
}
.handle-n  { top: -4px;    left: calc(50% - 3px); }
.handle-s  { bottom: -4px; left: calc(50% - 3px); }
.handle-e  { right: -4px;  top: calc(50% - 3px); }
.handle-w  { left: -4px;   top: calc(50% - 3px); }
.handle-nw { top: -4px;    left: -4px; }
.handle-ne { top: -4px;    right: -4px; }
.handle-sw { bottom: -4px; left: -4px; }
.handle-se { bottom: -4px; right: -4px; }
.sticky-note:hover .note-handle,
.sticky-note.is-selected .note-handle,
.sticky-note.is-focused .note-handle { opacity: .8; }
</style>
