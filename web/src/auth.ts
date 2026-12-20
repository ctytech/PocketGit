import { ref } from 'vue'
import { api, type User } from './api'

// Shared session state for the SPA. Loaded once on app start.
export const currentUser = ref<User | null>(null)

export async function loadCurrentUser(): Promise<void> {
  try {
    currentUser.value = await api.me()
  } catch {
    currentUser.value = null
  }
}

export async function logout(): Promise<void> {
  try {
    await api.logout()
  } finally {
    currentUser.value = null
  }
}

export function isAdmin(): boolean {
  return currentUser.value?.role === 'ADMIN'
}
