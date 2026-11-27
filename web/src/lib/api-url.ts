/** Production requests pass through an extra gateway prefix; development talks to the backend directly. */
export function apiUrl(url: string, production = import.meta.env?.PROD === true,
  gatewayPrefix: '' | '/tpcoworkapi' = import.meta.env?.VITE_API_GATEWAY_PREFIX === '' ? '' : '/tpcoworkapi'): string {
  if (!production || !gatewayPrefix || !url.startsWith('/tpcoworkapi/') || url.startsWith('/tpcoworkapi/tpcoworkapi/')) return url
  return `/tpcoworkapi${url}`
}
