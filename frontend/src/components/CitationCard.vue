<script setup>
import { computed } from 'vue'

const props = defineProps({
  citation: { type: Object, required: true },
  // 缺少 knowledgeBaseId / chunkId 时禁止跳转，来源标签只做展示
  jumpable: { type: Boolean, default: true }
})
const emit = defineEmits(['jump'])

const isQa = computed(() => String(props.citation?.chunkType || '').toUpperCase() === 'QA')
const answerText = computed(() => props.citation?.answer || '')
const docName = computed(() => props.citation?.documentName || '未知文档')
const segment = computed(() => Number(props.citation?.chunkIndex ?? -1) + 1)
const scoreText = computed(() => (Number(props.citation?.score) || 0).toFixed(3))
const scoreLevel = computed(() => {
  const s = Number(props.citation?.score) || 0
  return s >= 0.8 ? 'high' : s >= 0.5 ? 'mid' : 'low'
})
function doJump() {
  if (props.jumpable) emit('jump', props.citation)
}
</script>

<template>
  <el-popover placement="top" :width="380" trigger="hover" :open-delay="200" :close-delay="120">
    <template #reference>
      <div class="citation-chip" :class="{ 'is-jumpable': jumpable }"
           :data-cite-index="citation.index" role="button" tabindex="0"
           :title="`[${citation.index}] ${docName} · 第 ${segment} 段${jumpable ? ' · 点击跳转' : ''}`"
           @click="doJump" @keydown.enter="doJump" @keydown.space.prevent="doJump">
        <span class="chip-index">{{ citation.index }}</span>
        <span class="chip-name">{{ docName }}</span>
        <span v-if="isQa" class="chip-kind">QA</span>
        <span class="chip-seg">#{{ segment }}</span>
      </div>
    </template>

    <div class="pop-head">
      <span class="pop-index">{{ citation.index }}</span>
      <span class="pop-name" :title="docName">{{ docName }}</span>
      <span v-if="isQa" class="pop-kind">QA</span>
      <span class="score-pill" :class="scoreLevel">{{ scoreText }}</span>
    </div>
    <div class="pop-sub">第 {{ segment }} 段 · 相关度 {{ scoreText }}</div>
    <template v-if="isQa">
      <div class="qa-line">
        <span class="qa-label qa-label-q">问</span>
        <span class="qa-text">{{ citation.contentPreview }}</span>
      </div>
      <div class="qa-line">
        <span class="qa-label qa-label-a">答</span>
        <span class="qa-text">{{ answerText }}</span>
      </div>
    </template>
    <div v-else class="pop-content">{{ citation.contentPreview }}</div>
    <div v-if="jumpable" class="pop-foot">点击来源标签跳转到知识库切片 ↗</div>
  </el-popover>
</template>

<style scoped>
.citation-chip {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  min-width: 0;
  height: 32px;
  padding: 0 8px 0 5px;
  border: 1px solid #ebeef5;
  border-radius: 8px;
  background: #fff;
  color: #4b5563;
  font-size: 12px;
  line-height: 1;
  user-select: none;
  vertical-align: middle;
  transition: border-color .15s, background .15s, box-shadow .15s;
}
.citation-chip.is-jumpable { cursor: pointer; }
.citation-chip.is-jumpable:hover { border-color: #b3d8ff; background: #f7fbff; box-shadow: 0 2px 8px rgba(64, 158, 255, .1); }
.citation-chip:focus-visible { outline: 2px solid var(--rag-primary); outline-offset: 2px; }
.chip-index {
  flex: none;
  width: 18px;
  height: 18px;
  border-radius: 6px;
  background: #eef4ff;
  color: #2563eb;
  font-size: 11px;
  font-weight: 600;
  line-height: 18px;
  text-align: center;
  font-variant-numeric: tabular-nums;
}
.chip-name { flex: 1 1 auto; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.chip-kind {
  flex: none; font-size: 10px; line-height: 15px; padding: 0 4px; border-radius: 3px;
  color: #0f766e; background: #e6fbf6; font-weight: 600; letter-spacing: .02em;
}
.chip-seg { flex: none; font-size: 11px; color: #b1b3b8; font-variant-numeric: tabular-nums; }

/* 悬浮详情 */
.pop-head { display: flex; align-items: center; gap: 6px; }
.pop-index {
  flex: none; width: 18px; height: 18px; border-radius: 50%;
  background: #ecf5ff; color: #2563eb; font-size: 11px; font-weight: 600;
  line-height: 18px; text-align: center;
}
.pop-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13px; font-weight: 600; color: #303133; }
.pop-kind {
  flex: none; font-size: 11px; line-height: 16px; padding: 0 5px;
  color: #0f766e; background: #ccfbf1; border-radius: 4px; font-weight: 600;
}
.score-pill {
  flex: none; font-size: 11px; line-height: 16px; padding: 0 6px;
  border-radius: 10px; font-weight: 500;
}
.score-pill.high { color: #2563eb; background: #e6f1fb; }
.score-pill.mid { color: #b45309; background: #faeeda; }
.score-pill.low { color: #909399; background: #f4f4f5; }
.pop-sub { font-size: 11px; color: #909399; margin: 4px 0 8px 24px; }
.pop-content {
  font-size: 12px; line-height: 1.65; color: #4b5563;
  white-space: pre-wrap; word-break: break-word;
  max-height: 180px; overflow-y: auto;
  background: #f7f8fa; border-radius: 6px; padding: 8px 10px;
}
.qa-line { display: flex; gap: 6px; margin-top: 4px; font-size: 12px; line-height: 1.65; color: #4b5563; }
.qa-label {
  flex: none; width: 18px; height: 18px; border-radius: 4px;
  font-size: 11px; line-height: 18px; text-align: center; font-weight: 600;
}
.qa-label-q { color: #1d4ed8; background: #e0e7ff; }
.qa-label-a { color: #b45309; background: #fef3c7; }
.qa-text {
  white-space: pre-wrap; word-break: break-word;
  max-height: 90px; overflow-y: auto;
}
.pop-foot {
  margin-top: 8px; padding-top: 7px; border-top: 1px dashed #e4e7ed;
  font-size: 11px; color: #409eff;
}
</style>
