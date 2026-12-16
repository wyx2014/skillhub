<script setup lang="ts">
import { Blocks, ChartNoAxesCombined, Code2, Palette, PenTool, Zap } from 'lucide-vue-next'

defineProps<{ category?: string; size: number }>()
const icons: Record<string, typeof Blocks> = {
  coding: Code2, writing: PenTool, ui: Palette, productivity: Zap, data: ChartNoAxesCombined,
}
</script>

<template>
  <span :class="['skill-icon', 'tone-' + (category || 'general')]" aria-hidden="true">
    <component :is="icons[category || ''] || Blocks" :size="size" />
  </span>
</template>
