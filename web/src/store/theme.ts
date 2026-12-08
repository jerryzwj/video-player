import { reactive } from 'vue'

/** 液态玻璃两套主题：黑（深色玻璃）/ 白（霜白玻璃），绿色为共同强调色 */
export type ThemeMode = 'dark' | 'light'

export const THEME_KEY = 'jian_vw_theme'

export const THEMES: { value: ThemeMode; label: string; hint: string }[] = [
  { value: 'dark', label: '黑', hint: '深空玻璃 · 绿色强调' },
  { value: 'light', label: '白', hint: '霜白玻璃 · 绿色强调' }
]

function systemMode(): ThemeMode {
  try {
    return window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'
  } catch {
    return 'dark'
  }
}

function load(): ThemeMode {
  try {
    const raw = localStorage.getItem(THEME_KEY)
    if (raw === 'light' || raw === 'dark') return raw
  } catch {
    // 存储不可用：跟随系统
  }
  return systemMode()
}

export const theme = reactive<{ mode: ThemeMode }>({ mode: load() })

/** 把主题写到 <html data-theme>，CSS 变量按主题切换 */
export function applyTheme(mode: ThemeMode = theme.mode): void {
  const root = document.documentElement
  root.dataset.theme = mode
  root.style.colorScheme = mode
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute('content', mode === 'light' ? '#e9efe9' : '#06090a')
}

export function setTheme(mode: ThemeMode): void {
  theme.mode = mode
  try {
    localStorage.setItem(THEME_KEY, mode)
  } catch {
    // 忽略存储失败，本次会话仍生效
  }
  applyTheme(mode)
}

/** 黑 / 白 一键互切 */
export function toggleTheme(): void {
  setTheme(theme.mode === 'dark' ? 'light' : 'dark')
}