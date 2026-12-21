import { computed, ref } from 'vue'
import { api, type HealthInfo } from './api'

export const siteInfo = ref<HealthInfo | null>(null)

export async function loadSiteInfo(): Promise<void> {
  try {
    siteInfo.value = await api.health()
  } catch {
    siteInfo.value = null
  }
}

export const isReplica = computed(() => siteInfo.value?.role === 'REPLICA')
