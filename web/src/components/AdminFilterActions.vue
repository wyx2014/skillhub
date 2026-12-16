<script setup lang="ts">
import { RotateCcw } from 'lucide-vue-next'
import { t } from '../lib/i18n'

defineProps<{ active: boolean }>()
defineEmits<{ reset: [] }>()
</script>

<template>
  <div class="adm-filter-actions">
    <button type="submit" class="adm-btn adm-btn-primary">{{ t('筛选') }}</button>
    <button type="button" class="adm-btn" :disabled="!active" @click="$emit('reset')">
      <RotateCcw :size="14" />{{ t('清空筛选') }}
    </button>
  </div>
</template>
