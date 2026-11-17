<template>
  <span class="plugin-icon" :style="{ '--plugin-tint': colors[hash % colors.length] }">
    <img v-if="safeUrl && !failed" :src="safeUrl" alt="" loading="lazy" referrerpolicy="no-referrer" @error="failed = true" />
    <Puzzle v-else :size="24" :stroke-width="1.6" aria-hidden="true" />
  </span>
</template>
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Puzzle } from 'lucide-vue-next'
import { pluginExternalUrl } from '../lib/plugins'
const props = defineProps<{ name: string; url?: string }>()
const colors = ['#f0edff', '#eaf4f1', '#fff2e8', '#edf3ff', '#fbeef5']
const hash = computed(() => [...props.name].reduce((sum, letter) => sum + letter.charCodeAt(0), 0))
const safeUrl = computed(() => pluginExternalUrl(props.url))
const failed = ref(false)
watch(() => props.url, () => { failed.value = false })
</script>
