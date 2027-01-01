// Cloudflare Quick Tunnels buffer event streams. Use the inbox API there instead.
export function useStream(host: string, supported: boolean) {
  return supported && !host.endsWith('.trycloudflare.com')
}
