<script setup lang="ts">
import { t } from '../lib/i18n'

defineProps<{ enabled: boolean; name: string; disabled: boolean; pending: boolean; error?: string }>()
defineEmits<{ change: [enabled: boolean] }>()
</script>

<template>
  <button type="button" class="adm-switch" role="switch" :aria-checked="enabled"
    :aria-label="t('启用 {name}', { name })" :disabled="disabled || pending" :aria-busy="pending"
    @click="$emit('change', !enabled)">
    <span class="adm-switch-track" aria-hidden="true" />
    {{ pending ? t('保存中…') : t(enabled ? '已启用' : '已停用') }}
  </button>
  <span v-if="error" role="alert" class="adm-switch-error">{{ t(error) }}</span>
</template>
