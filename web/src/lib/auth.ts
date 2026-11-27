import { ref } from 'vue'
import { apiUrl } from './api-url.ts'

export interface User {
  _id: string
  username: string
  role: string
  name?: string
  email?: string
}

export const currentUser = ref<User | null>(null)
export const token = ref<string | null>(null)

export const checkAuth = async () => {
  if (typeof localStorage === 'undefined') return

  const localToken = localStorage.getItem('tpcoworkhub.token')
  if (!localToken) {
    currentUser.value = null
    token.value = null
    return
  }
  token.value = localToken
  try {
    const res = await fetch(apiUrl('/tpcoworkapi/convex/query'), {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${localToken}`,
      },
      body: JSON.stringify({ path: 'users:me', args: {} }),
    })
    if (res.ok) {
      const body = await res.text()
      const data = body ? JSON.parse(body) : null
      if (!data) {
        logout()
        return
      }
      currentUser.value = data
    } else if (res.status === 401 || res.status === 403) {
      logout()
    }
  } catch (err) {
    console.error('Check auth error:', err)
    // 页面刷新（F5）导致请求被浏览器中断，或者网络不稳定时，不执行 logout() 清除 token
  }
}

export const logout = () => {
  if (typeof localStorage !== 'undefined') {
    localStorage.removeItem('tpcoworkhub.token')
    localStorage.removeItem('tpcoworkhub.user')
  }
  currentUser.value = null
  token.value = null
}
