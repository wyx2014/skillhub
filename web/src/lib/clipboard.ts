export async function copyText(text: string): Promise<boolean> {
  try { await navigator.clipboard.writeText(text); return true } catch { /* HTTP and restricted clipboard fallback. */ }
  const element = document.createElement('textarea')
  const previous = document.activeElement
  element.value = text
  element.style.cssText = 'position:fixed;opacity:0;top:0;left:0'
  document.body.appendChild(element)
  try {
    element.select()
    return document.execCommand('copy')
  } catch { return false } finally {
    element.remove()
    if (previous instanceof HTMLElement) previous.focus()
  }
}
