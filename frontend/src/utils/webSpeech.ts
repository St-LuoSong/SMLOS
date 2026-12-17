/**
 * 浏览器原生 Web Speech API 发音工具（TASK-025 / REQ-011 / ADR-018）。
 * 严格零第三方 TTS 依赖；内置英语音色可用性检测与友好降级提示。
 */

export type VoiceAccent = 'en-US' | 'en-GB'

export interface SpeechCapabilityStatus {
  supported: boolean
  hasEnglishVoice: boolean
  matchedVoiceName: string | null
  warning: string | null
}

function getVoicesSafe(): SpeechSynthesisVoice[] {
  if (typeof window === 'undefined' || !('speechSynthesis' in window)) {
    return []
  }
  try {
    return window.speechSynthesis.getVoices() || []
  } catch {
    return []
  }
}

export function pickEnglishVoice(accent: VoiceAccent): SpeechSynthesisVoice | null {
  const voices = getVoicesSafe()
  if (voices.length === 0) return null
  const norm = accent.toLowerCase()
  const exact = voices.find((v) => v.lang.toLowerCase() === norm)
  if (exact) return exact
  const prefix = voices.find((v) => v.lang.toLowerCase().startsWith(norm))
  if (prefix) return prefix
  const anyEn = voices.find((v) => v.lang.toLowerCase().startsWith('en'))
  return anyEn || null
}

export function detectEnglishVoiceStatus(accent: VoiceAccent = 'en-US'): SpeechCapabilityStatus {
  if (typeof window === 'undefined' || !('speechSynthesis' in window) || typeof SpeechSynthesisUtterance === 'undefined') {
    return {
      supported: false,
      hasEnglishVoice: false,
      matchedVoiceName: null,
      warning: '当前浏览器不支持 Web Speech API 语音合成，建议使用新版 Chrome / Edge 浏览器以开启听写发音。',
    }
  }
  const voices = getVoicesSafe()
  const matched = pickEnglishVoice(accent)
  if (voices.length > 0 && !matched) {
    return {
      supported: true,
      hasEnglishVoice: false,
      matchedVoiceName: null,
      warning: '未检测到系统英语发音音色（en-US / en-GB），听写模式可能无声，请在系统语音设置中安装英语语音包或切换至 Chrome/Edge。',
    }
  }
  return {
    supported: true,
    hasEnglishVoice: Boolean(matched) || voices.length === 0,
    matchedVoiceName: matched?.name || null,
    warning: null,
  }
}

export function speakEnglishText(
  text: string,
  accent: VoiceAccent = 'en-US',
  rate = 1.0,
): boolean {
  if (!text || typeof window === 'undefined' || !('speechSynthesis' in window)) {
    return false
  }
  try {
    window.speechSynthesis.cancel()
    const utter = new SpeechSynthesisUtterance(text.trim())
    utter.lang = accent
    utter.rate = Math.max(0.6, Math.min(1.4, Number(rate) || 1.0))
    const voice = pickEnglishVoice(accent)
    if (voice) {
      utter.voice = voice
    }
    window.speechSynthesis.speak(utter)
    return true
  } catch {
    return false
  }
}

export function stopSpeaking(): void {
  if (typeof window !== 'undefined' && 'speechSynthesis' in window) {
    try {
      window.speechSynthesis.cancel()
    } catch {
      // ignore
    }
  }
}
