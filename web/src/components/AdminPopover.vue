<script setup lang="ts">
import { onBeforeUnmount, ref, useId } from 'vue'
import { ChevronDown } from 'lucide-vue-next'
import { t } from '../lib/i18n'

const props = defineProps<{ name?: string; disabled?: boolean; filters?: boolean; count?: number }>()
const trigger = ref<HTMLButtonElement>()
const panel = ref<HTMLDivElement>()
const id = useId()

// The browser's top layer keeps actions clear of scrollable table boundaries.
function position() {
  const menu = panel.value
  const anchor = trigger.value?.getBoundingClientRect()
  if (!menu || !anchor) return
  const above = anchor.bottom + menu.offsetHeight + 8 > window.innerHeight
  menu.style.top = Math.max(8, above ? anchor.top - menu.offsetHeight - 6 : anchor.bottom + 6) + 'px'
  menu.style.left = Math.max(8, anchor.right - menu.offsetWidth) + 'px'
}
function stopPositioning() {
  window.removeEventListener('scroll', position, true)
  window.removeEventListener('resize', position)
}
function onToggle() {
  if (!panel.value?.matches(':popover-open')) return stopPositioning()
  position()
  window.addEventListener('scroll', position, true)
  window.addEventListener('resize', position)
}
function onClick(event: MouseEvent) {
  if (!props.filters && (event.target as Element).closest('button')) panel.value?.hidePopover()
}
onBeforeUnmount(stopPositioning)
</script>

<template>
  <button ref="trigger" type="button" class="adm-btn" :class="{ 'adm-btn-sm': !filters, 'adm-filter-active': count }"
    :disabled="disabled" :popovertarget="id" :aria-label="name ? t('更多操作 · {name}', { name }) : undefined">
    {{ t(filters ? '更多筛选' : '更多') }}<span v-if="count">{{ count }}</span><ChevronDown :size="13" />
  </button>
  <div :id="id" ref="panel" popover="auto" class="adm-popover" @toggle="onToggle" @click="onClick">
    <slot />
  </div>
</template>
