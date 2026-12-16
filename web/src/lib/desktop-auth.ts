/** Parse a Desktop authorization request; credentials may only return to the local callback listener. */
export function desktopAuthRequest(query: Record<string, unknown>): { callback: string; state: string } | null {
  if (
    typeof query.redirect_uri !== 'string'
    || typeof query.state !== 'string'
    || /[\u0000-\u001F\u007F]/.test(query.redirect_uri)
    || !/^[A-Za-z0-9_-]{43}$/.test(query.state)
  ) {
    return null
  }
  try {
    const callback = new URL(query.redirect_uri)
    if (callback.protocol !== 'http:' || callback.hostname !== '127.0.0.1' || !callback.port
      || callback.username || callback.password || callback.pathname !== '/callback' || callback.search || callback.hash) return null
    return { callback: callback.href, state: query.state }
  } catch {
    return null
  }
}
