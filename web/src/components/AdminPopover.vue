<script setup lang="ts">
import { onBeforeUnmount, ref, useId } from 'vue'
import { ChevronDown } from 'lucide-vue-next'
import { t } from '../lib/i18n'

const props = defineProps<{
  name?: string
  disabled?: boolean
  filters?: boolean
  count?: number
  label?: string
  ariaLabel?: string
  align?: 'left' | 'right'
  triggerClass?: string
  panelClass?: string
  keepOpen?: boolean
}>()
const trigger = ref<HTMLButtonElement>()
const panel = ref<HTMLDivElement>()
const id = useId()

// The browser's top layer keeps actions clear of scrollable table boundaries.
function position() {
  const menu = panel.value
  const anchor = trigger.value?.getBoundingClientRect()
  if (!menu || !anchor) return
  const above = anchor.bottom + menu.offsetHeight + 8 > window.innerHeight
  const rawTop = above ? anchor.top - menu.offsetHeight - 6 : anchor.bottom + 6
  const maxTop = Math.max(8, window.innerHeight - menu.offsetHeight - 8)
  menu.style.top = Math.min(Math.max(8, rawTop), maxTop) + 'px'
  const rawLeft = props.align === 'left' ? anchor.left : anchor.right - menu.offsetWidth
  const maxLeft = Math.max(8, window.innerWidth - menu.offsetWidth - 8)
  menu.style.left = Math.min(Math.max(8, rawLeft), maxLeft) + 'px'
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
  if (!props.filters && !props.keepOpen && (event.target as Element).closest('button')) {
    panel.value?.hidePopover()
  }
}
onBeforeUnmount(stopPositioning)
</script>

<template>
  <button
    ref="trigger"
    type="button"
    :class="triggerClass || ['adm-btn', { 'adm-btn-sm': !filters, 'adm-filter-active': count }]"
    :disabled="disabled"
    :popovertarget="id"
    :aria-label="ariaLabel ?? (name ? t('更多操作 · {name}', { name }) : undefined)"
  >
    <slot name="trigger">
      {{ label ?? t(filters ? '更多筛选' : '更多') }}<span v-if="count">{{ count }}</span><ChevronDown :size="13" />
    </slot>
  </button>
  <div :id="id" ref="panel" popover="auto" class="adm-popover" :class="panelClass" @toggle="onToggle" @click="onClick">
    <slot />
  </div>
</template>
