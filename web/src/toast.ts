import { ref } from 'vue'

export interface ToastItem { id: number; message: string; tone: 'info' | 'success' | 'error' }

export const toasts = ref<ToastItem[]>([])
let nextToastId = 1

export function toast(message: string, tone: ToastItem['tone'] = 'info'): void {
  const id = nextToastId++
  toasts.value.push({ id, message, tone })
  window.setTimeout(() => dismissToast(id), tone === 'error' ? 6500 : 4200)
}

export function toastError(error: unknown, fallback = 'Something went wrong'): void {
  toast(error instanceof Error ? error.message : fallback, 'error')
}

export function dismissToast(id: number): void {
  toasts.value = toasts.value.filter((t) => t.id !== id)
}
