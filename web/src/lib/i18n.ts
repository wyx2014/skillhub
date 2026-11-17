import { ref, watch } from 'vue'
import { englishMessages, englishSingularMessages } from './messages.ts'

export type Locale = 'zh-CN' | 'en-US'
export type MessageParams = Record<string, string | number>
const storageKey = 'tpcoworkhub.locale'

function savedLocale(): Locale {
  try {
    return localStorage.getItem(storageKey) === 'en-US' ? 'en-US' : 'zh-CN'
  } catch {
    return 'zh-CN'
  }
}

export const locale = ref<Locale>(savedLocale())
export const supportedLocales = [
  { value: 'zh-CN', label: '中文' },
  { value: 'en-US', label: 'English' },
] as const

export function setLocale(value: string) {
  if (value === 'zh-CN' || value === 'en-US') locale.value = value
}

const messages: Readonly<Record<string, string>> = englishMessages
// Recognize messages containing server-provided values without translating user content.
const templates = Object.entries(messages).filter(([key]) => key.includes('{')).map(([key, value]) => {
  const names: string[] = []
  const expression = key.split(/(\{\w+\})/).map(part => {
    if (/^\{\w+\}$/.test(part)) {
      names.push(part.slice(1, -1))
      return '([\\s\\S]*?)'
    }
    return part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  }).join('')
  return { key, expression: new RegExp(`^${expression}$`), names, value }
})

/** Chinese source messages are stable dictionary keys; interpolation remains plain text. */
export function t(message: string, params?: MessageParams): string {
  let sourceKey = message
  let translated = locale.value === 'en-US' ? messages[message] ?? message : message
  if (locale.value === 'en-US' && translated === message && !params) {
    for (const template of templates) {
      const match = template.expression.exec(message)
      if (match) {
        sourceKey = template.key
        translated = template.value
        params = Object.fromEntries(template.names.map((name, index) => [name, match[index + 1]!]))
        break
      }
    }
  }
  if (locale.value === 'en-US' && Number(params?.count ?? params?.value0) === 1) {
    translated = englishSingularMessages[sourceKey] ?? translated
  }
  return translated.replace(/\{(\w+)\}/g, (placeholder, key: string) =>
    params && key in params ? String(params[key]) : placeholder,
  )
}

export function initI18n() {
  return watch(locale, value => {
    try { localStorage.setItem(storageKey, value) } catch { /* Keep switching available without storage. */ }
    if (typeof document !== 'undefined') {
      document.documentElement.lang = value
      document.title = t('tpcoworkhub · 发现你的下一个 AI 技能')
      document.querySelector('meta[name="description"]')?.setAttribute('content',
        t('在 tpcoworkhub 发现、分享与复用优质 AI Skills。完整版本管理，让专业能力持续进化。'),
      )
    }
  }, { immediate: true, flush: 'sync' })
}

export function formatRelativeTime(timestamp?: number) {
  if (!timestamp) return ''
  const seconds = Math.max(0, Math.floor((Date.now() - timestamp) / 1000))
  if (seconds < 60) return t('刚刚')
  const formatter = new Intl.RelativeTimeFormat(locale.value, { numeric: 'auto' })
  if (seconds < 3600) return formatter.format(-Math.floor(seconds / 60), 'minute')
  if (seconds < 86400) return formatter.format(-Math.floor(seconds / 3600), 'hour')
  return formatter.format(-Math.floor(seconds / 86400), 'day')
}
