/**
 * 文件下载工具：从响应的 Content-Disposition 头解析服务端文件名并触发浏览器下载。
 *
 * 后端按 RFC 6266 生成响应头，中文名放在 filename*=UTF-8''...（百分号编码）。
 * 之前前端直接用请求路径最后一段（永远是 "export"）当文件名，既丢了流程名也丢了扩展名。
 */

/**
 * 解析 Content-Disposition，返回解码后的文件名；解析不到时返回 null。
 * 优先 filename*（RFC 5987），再回退到普通 filename。
 */
export function filenameFromDisposition(header: string | null | undefined): string | null {
  if (!header) return null

  // filename*=UTF-8''%E4%BA%A7%E7%BA%BF... （charset''value，值中不含引号）
  const star = /filename\*\s*=\s*([^']*)''([^;]+)/i.exec(header)
  if (star) {
    try {
      return decodeURIComponent(star[2].trim())
    } catch {
      // 编码异常时忽略，继续尝试普通 filename
    }
  }

  // filename="xxx" 或 filename=xxx
  const plain = /filename\s*=\s*(?:"([^"]*)"|([^;]+))/i.exec(header)
  if (plain) {
    const value = (plain[1] ?? plain[2] ?? '').trim()
    if (value) return value
  }
  return null
}

/**
 * 带 JWT 拉取文件并按服务端文件名下载。
 * @param path 下载接口路径
 * @param fallback 响应头缺失时使用的默认文件名
 */
export async function downloadFile(path: string, fallback: string): Promise<void> {
  const token = localStorage.getItem('tls_token')
  const response = await fetch(path, {
    headers: { Authorization: `Bearer ${token}` }
  })
  if (!response.ok) throw new Error(`下载失败（HTTP ${response.status}）`)

  const blob = await response.blob()
  const filename = filenameFromDisposition(response.headers.get('Content-Disposition')) || fallback
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}
