// PocketGit REST API client. Session cookie auth (credentials: include).
// API contract: see ../API.md

export interface User {
  id: number
  username: string
  role: 'ADMIN' | 'USER'
  enabled: boolean
  createdAt: number
}

export interface Repo {
  id: number
  ownerId: number
  ownerUsername: string
  name: string
  description: string
  visibility: 'PUBLIC' | 'PRIVATE'
  defaultBranch: string
  createdAt: number
  updatedAt: number
}

export interface FileEntry {
  name: string
  path: string
  isDirectory: boolean
  size: number
  sha: string
}

export interface Commit {
  sha: string
  shortSha: string
  message: string
  shortMessage: string
  authorName: string
  authorEmail: string
  authorTime: number
  parentShas: string[]
}

export interface Issue {
  id: number
  repoId: number
  number: number
  authorId: number
  authorUsername: string
  title: string
  body: string
  state: 'OPEN' | 'CLOSED'
  createdAt: number
  updatedAt: number
}

export interface Comment {
  id: number
  authorId: number
  authorUsername: string
  body: string
  createdAt: number
}

export interface PullRequest {
  id: number
  repoId: number
  number: number
  authorId: number
  authorUsername: string
  title: string
  body: string
  headBranch: string
  baseBranch: string
  state: 'OPEN' | 'MERGED' | 'CLOSED'
  mergedSha: string | null
  createdAt: number
  updatedAt: number
}

export interface Release {
  id: number
  repoId: number
  tag: string
  name: string
  body: string
  createdAt: number
}

export interface ReleaseAsset {
  id: number
  filename: string
  sizeBytes: number
  createdAt: number
}

export interface ServerStatus {
  running: boolean
  httpPort: number
  httpsEnabled: boolean
  sshPort: number
  serverRole: string
  syncIntervalMinutes: number
  storagePath: string
  safFolder: string | null
  version: string
  localUrl: string
}

export interface TokenInfo {
  id: number
  name: string
  prefix: string
  createdAt: number
  lastUsedAt: number | null
}

export interface SshKeyInfo {
  id: number
  title: string
  publicKey: string
  fingerprint: string
  createdAt: number
}

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message)
  }
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const res = await fetch(`/api/v1${path}`, {
    credentials: 'include',
    headers: { 'Content-Type': 'application/json', ...(init.headers || {}) },
    ...init,
  })
  if (res.status === 204) return undefined as T
  const text = await res.text()
  const body = text ? JSON.parse(text) : undefined
  if (!res.ok) {
    throw new ApiError(res.status, body?.error || `HTTP ${res.status}`)
  }
  return body as T
}

export const api = {
  health: () => request<{ ok: boolean; version: string }>('/health'),
  login: (username: string, password: string) =>
    request<User>('/auth/login', { method: 'POST', body: JSON.stringify({ username, password }) }),
  logout: () => request<void>('/auth/logout', { method: 'POST' }),
  me: () => request<User>('/auth/me'),
  register: (inviteCode: string, username: string, password: string) =>
    request<User>('/auth/register', { method: 'POST', body: JSON.stringify({ inviteCode, username, password }) }),

  listRepos: (owner?: string) => request<Repo[]>(`/repos${owner ? `?owner=${encodeURIComponent(owner)}` : ''}`),
  getRepo: (owner: string, repo: string) => request<Repo>(`/repos/${owner}/${repo}`),
  createRepo: (body: { name: string; description: string; visibility: string; initializeReadme: boolean }) =>
    request<Repo>('/repos', { method: 'POST', body: JSON.stringify(body) }),
  deleteRepo: (owner: string, repo: string) =>
    request<void>(`/repos/${owner}/${repo}`, { method: 'DELETE' }),

  tree: (owner: string, repo: string, ref: string, path = '') =>
    request<FileEntry[]>(`/repos/${owner}/${repo}/tree?ref=${encodeURIComponent(ref)}&path=${encodeURIComponent(path)}`),
  blob: (owner: string, repo: string, ref: string, path: string) =>
    request<{ path: string; contentBase64: string; size: number }>(
      `/repos/${owner}/${repo}/blob?ref=${encodeURIComponent(ref)}&path=${encodeURIComponent(path)}`,
    ),
  commits: (owner: string, repo: string, ref: string, path?: string) =>
    request<Commit[]>(
      `/repos/${owner}/${repo}/commits?ref=${encodeURIComponent(ref)}${path ? `&path=${encodeURIComponent(path)}` : ''}`,
    ),
  commit: (owner: string, repo: string, sha: string) => request<Commit>(`/repos/${owner}/${repo}/commits/${sha}`),
  diff: (owner: string, repo: string, from: string, to: string) =>
    request<Array<{ path: string; oldPath: string | null; newPath: string | null; changeType: string; patch: string }>>(
      `/repos/${owner}/${repo}/diff?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`,
    ),
  branches: (owner: string, repo: string) => request<Array<{ name: string; sha: string }>>(`/repos/${owner}/${repo}/branches`),
  tags: (owner: string, repo: string) => request<Array<{ name: string; sha: string }>>(`/repos/${owner}/${repo}/tags`),
  createTag: (owner: string, repo: string, name: string, ref: string) =>
    request<{ name: string; sha: string }>(`/repos/${owner}/${repo}/tags`, { method: 'POST', body: JSON.stringify({ name, ref }) }),

  listIssues: (owner: string, repo: string, state = 'all') =>
    request<Issue[]>(`/repos/${owner}/${repo}/issues?state=${state}`),
  getIssue: (owner: string, repo: string, number: number) => request<Issue>(`/repos/${owner}/${repo}/issues/${number}`),
  createIssue: (owner: string, repo: string, title: string, body: string) =>
    request<Issue>(`/repos/${owner}/${repo}/issues`, { method: 'POST', body: JSON.stringify({ title, body }) }),
  issueComments: (owner: string, repo: string, number: number) =>
    request<Comment[]>(`/repos/${owner}/${repo}/issues/${number}/comments`),
  addIssueComment: (owner: string, repo: string, number: number, body: string) =>
    request<Comment>(`/repos/${owner}/${repo}/issues/${number}/comments`, { method: 'POST', body: JSON.stringify({ body }) }),
  updateIssue: (owner: string, repo: string, number: number, body: object) =>
    request<void>(`/repos/${owner}/${repo}/issues/${number}`, { method: 'PATCH', body: JSON.stringify(body) }),

  listPulls: (owner: string, repo: string) => request<PullRequest[]>(`/repos/${owner}/${repo}/pulls`),
  getPull: (owner: string, repo: string, number: number) => request<PullRequest>(`/repos/${owner}/${repo}/pulls/${number}`),
  createPull: (owner: string, repo: string, body: { title: string; body: string; headBranch: string; baseBranch: string }) =>
    request<PullRequest>(`/repos/${owner}/${repo}/pulls`, { method: 'POST', body: JSON.stringify(body) }),
  pullComments: (owner: string, repo: string, number: number) =>
    request<Comment[]>(`/repos/${owner}/${repo}/pulls/${number}/comments`),
  addPullComment: (owner: string, repo: string, number: number, body: string) =>
    request<Comment>(`/repos/${owner}/${repo}/pulls/${number}/comments`, { method: 'POST', body: JSON.stringify({ body }) }),
  mergePull: (owner: string, repo: string, number: number) =>
    request<{ merged: boolean; sha: string }>(`/repos/${owner}/${repo}/pulls/${number}/merge`, { method: 'POST', body: '{}' }),

  listReleases: (owner: string, repo: string) => request<Release[]>(`/repos/${owner}/${repo}/releases`),
  createRelease: (owner: string, repo: string, body: { tag: string; name: string; body: string }) =>
    request<Release>(`/repos/${owner}/${repo}/releases`, { method: 'POST', body: JSON.stringify(body) }),
  releaseDetail: (owner: string, repo: string, tag: string) =>
    request<{ release: Release; assets: ReleaseAsset[] }>(`/repos/${owner}/${repo}/releases/${encodeURIComponent(tag)}`),

  search: (q: string, type: string) =>
    request<{
      type: string
      repos: Repo[]
      codeHits: Array<{ repo: string; path: string; sha: string; snippet: string }>
      commits: Commit[]
    }>(`/search?q=${encodeURIComponent(q)}&type=${type}`),

  uploadZip: async (owner: string, repo: string, file: File) => {
    const form = new FormData()
    form.append('file', file)
    const res = await fetch(`/api/v1/repos/${owner}/${repo}/upload`, { method: 'POST', credentials: 'include', body: form })
    if (!res.ok) throw new ApiError(res.status, (await res.json().catch(() => ({})))?.error || `HTTP ${res.status}`)
    return res.json() as Promise<{ sha: string }>
  },

  listTokens: () => request<TokenInfo[]>('/account/tokens'),
  createToken: (name: string) =>
    request<{ id: number; token: string }>('/account/tokens', { method: 'POST', body: JSON.stringify({ name }) }),
  deleteToken: (id: number) => request<void>(`/account/tokens/${id}`, { method: 'DELETE' }),
  listSshKeys: () => request<SshKeyInfo[]>('/account/ssh-keys'),
  createSshKey: (title: string, publicKey: string) =>
    request<SshKeyInfo>('/account/ssh-keys', { method: 'POST', body: JSON.stringify({ title, publicKey }) }),
  deleteSshKey: (id: number) => request<void>(`/account/ssh-keys/${id}`, { method: 'DELETE' }),

  adminUsers: () => request<User[]>('/admin/users'),
  adminDisableUser: (id: number) => request<void>(`/admin/users/${id}/disable`, { method: 'POST' }),
  adminEnableUser: (id: number) => request<void>(`/admin/users/${id}/enable`, { method: 'POST' }),
  adminInvites: () =>
    request<Array<{ id: number; createdBy: number; createdAt: number; expiresAt: number; usedBy: number | null }>>('/admin/invites'),
  adminCreateInvite: () =>
    request<{ id: number; code: string; expiresAt: number }>('/admin/invites', { method: 'POST', body: '{}' }),
  adminServer: () => request<ServerStatus>('/admin/server'),
  adminBackup: () =>
    request<Array<{ id: number; label: string; url: string; pairedAt: number; lastSyncAt: number | null; lastSyncOk: boolean | null }>>('/admin/backup'),
  adminGeneratePairing: () =>
    request<{ url: string; token: string; expiresAt: number }>('/admin/backup/pairing', { method: 'POST', body: '{}' }),
  adminLogs: () => request<Array<{ time: number; level: string; message: string }>>('/admin/logs'),
}

export function formatDate(ts: number): string {
  return new Date(ts).toLocaleString()
}

export function decodeBase64Utf8(b64: string): string {
  const binary = atob(b64)
  const bytes = Uint8Array.from(binary, (c) => c.charCodeAt(0))
  return new TextDecoder().decode(bytes)
}
