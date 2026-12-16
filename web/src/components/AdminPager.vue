<script setup lang="ts">
import { computed } from 'vue'
import { t } from '../lib/i18n'
import { buildPaginationItems } from '../lib/pagination'

const props = defineProps<{
  page: number
  totalPages: number
  total: number
  busy: boolean
  pageSize?: number
  users?: boolean
}>()
defineEmits<{ page: [value: number]; size: [value: number] }>()
const pages = computed(() => buildPaginationItems(props.page, props.totalPages))
</script>

<template>
  <nav class="adm-pager" :aria-label="t('分页')">
    <span class="adm-pager-meta">
      {{ t(users ? '共 {total} 人 · 第 {page} / {totalPages} 页' : '共 {total} 条 · 第 {page} / {totalPages} 页',
        { total, page, totalPages: Math.max(1, totalPages) }) }}
    </span>
    <select v-if="pageSize" :value="pageSize" class="adm-select" :aria-label="t('每页条数')"
      :disabled="busy" @change="$emit('size', Number(($event.target as HTMLSelectElement).value))">
      <option v-for="count in [20, 50, 100]" :key="count" :value="count">{{ t('{count} 条/页', { count }) }}</option>
    </select>
    <button class="adm-btn adm-btn-sm" type="button" :disabled="busy || page <= 1" @click="$emit('page', page - 1)">
      {{ t('上一页') }}
    </button>
    <template v-for="(n, i) in pages" :key="i">
      <span v-if="n === 'ellipsis'" aria-hidden="true">…</span>
      <button v-else type="button" class="adm-btn adm-btn-sm adm-page-num"
        :class="{ 'adm-btn-primary': n === page }" :aria-current="n === page ? 'page' : undefined"
        :disabled="busy" @click="n !== page && $emit('page', n)">{{ n }}</button>
    </template>
    <button class="adm-btn adm-btn-sm" type="button" :disabled="busy || page >= totalPages" @click="$emit('page', page + 1)">
      {{ t('下一页') }}
    </button>
  </nav>
</template>
