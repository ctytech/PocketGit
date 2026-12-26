// PocketGit REST API client. Session cookie auth (credentials: include).
// Contract: docs/api.md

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
  ownerOrgId?: number | null
  forkOfId?: number | null
  forkNetworkId?: number | null
  forkParent?: string | null
  starCount?: number
  starred?: boolean
  watching?: boolean
  createdAt: number
  updatedAt: number
}

export interface Org { id: number; name: string; description: string; createdAt: number; role?: string | null }
export interface OrgMember { userId: number; username: string; role: string }
export interface Team { id: number; orgId: number; name: string; description: string; createdAt: number }
export interface TeamMember { userId: number; username: string }
export interface TeamRepo { repoId: number; owner: string; name: string; access: string }
export interface Activity {
  id: number; repoId: number; repo: string; actorUsername: string; kind: string; summary: string; createdAt: number
}
export interface FileEntry { name: string; path: string; isDirectory: boolean; size: number; sha: string }
export interface Commit {
  sha: string; shortSha: string; message: string; shortMessage: string
  authorName: string; authorEmail: string; authorTime: number; parentShas: string[]
}
export interface Issue {
  id: number; repoId: number; number: number; authorId: number; authorUsername: string
  title: string; body: string; state: 'OPEN' | 'CLOSED'; createdAt: number; updatedAt: number
}
export interface Comment { id: number; authorId: number; authorUsername: string; body: string; createdAt: number }
export interface PullRequest {
  id: number; repoId: number; number: number; authorId: number; authorUsername: string
  title: string; body: string; headBranch: string; baseBranch: string
  headRepoId?: number | null; headOwner?: string | null; headRepo?: string | null
  state: 'OPEN' | 'MERGED' | 'CLOSED'; mergedSha: string | null; createdAt: number; updatedAt: number
}
export interface Release { id: number; repoId: number; tag: string; name: string; body: string; createdAt: number }
export interface ReleaseAsset { id: number; filename: string; sizeBytes: number; createdAt: number }
export interface LfsObject { oid: string; size: number; createdAt: number }
export interface LfsStatus { objects: LfsObject[]; totalBytes: number; limitBytes: number }
export interface WebhookInfo { id: number; repoId: number; url: string; events: string; enabled: boolean; createdAt: number }
/** One delivery attempt. `responseCode` is null when the receiver could not be reached; `error` then says why. */
export interface WebhookDelivery { id: number; event: string; success: boolean; responseCode: number | null; error: string | null; payloadBytes: number; createdAt: number }
export interface Collaborator { userId: number; username: string; role: string }

export interface StorageStats {
  repoCount: number; gitBytes: number; lfsCount: number; lfsBytes: number; assetsBytes: number; freeBytes: number
}
export interface ServerStatus {
  running: boolean; httpPort: number; httpsEnabled: boolean; sshPort: number
  serverRole: string; syncIntervalMinutes: number; storagePath: string
  version: string; localUrl: string; storage?: StorageStats | null
  /** `SHA256:…` of the SSH host key, which is created on first use. Null only when it cannot be read or written. */
  sshHostKeyFingerprint?: string | null
}
export interface HealthInfo {
  ok: boolean; version: string; serverName: string; role: 'PRIMARY' | 'REPLICA'
  httpPort: number; sshPort: number; httpsEnabled: boolean
  sshHostKeyFingerprint?: string | null
}
export interface TokenInfo { id: number; name: string; prefix: string; createdAt: number; lastUsedAt: number | null }
export interface SshKeyInfo { id: number; title: string; publicKey: string; fingerprint: string; createdAt: number }
export interface BackupPeer { id: number; label: string; url: string; pairedAt: number; lastSyncAt: number | null; lastSyncOk: boolean | null }
/** `pin` is the SHA-256 of the primary's HTTPS public key, which a replica pins. Null over HTTP. */
export interface PairingInfo { url: string; token: string; pin?: string | null }
export interface InviteInfo { id: number; createdBy: number; createdAt: number; expiresAt: number; usedBy: number | null }

/** One file of a diff. `truncated`: the server cut the patch at its size limit. */
export interface DiffFile {
  path: string; oldPath: string | null; newPath: string | null; changeType: string; patch: string; truncated?: boolean
}

export class ApiError extends Error {
  constructor(public status: number, message: string) { super(message) }
}

// A phone server can sleep or lose Wi-Fi; without a limit a request leaves the UI waiting for good.
const DEFAULT_TIMEOUT_MS = 30_000
const UPLOAD_TIMEOUT_MS = 10 * 60_000

type RequestInitWithTimeout = RequestInit & { timeoutMs?: number }

async function request<T>(path: string, init: RequestInitWithTimeout = {}): Promise<T> {
  const { timeoutMs = DEFAULT_TIMEOUT_MS, ...rest } = init
  const headers = new Headers(rest.headers)
  if (rest.body && !(rest.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }
  const controller = new AbortController()
  const timer = timeoutMs > 0 ? setTimeout(() => controller.abort(), timeoutMs) : null
  let res: Response
  try {
    res = await fetch(`/api/v1${path}`, { credentials: 'include', ...rest, headers, signal: rest.signal ?? controller.signal })
  } catch (e) {
    if (controller.signal.aborted) {
      throw new ApiError(0, 'The server did not answer in time. It may be asleep, offline, or on another network.')
    }
    throw e
  } finally {
    if (timer) clearTimeout(timer)
  }
  if (res.status === 204) return undefined as T
  const text = await res.text()
  let body: unknown = undefined
  if (text) {
    try { body = JSON.parse(text) } catch { body = text }
  }
  if (!res.ok) {
    const message = typeof body === 'object' && body !== null && 'error' in body
      ? String((body as { error?: unknown }).error || `HTTP ${res.status}`)
      : `HTTP ${res.status}`
    throw new ApiError(res.status, message)
  }
  return body as T
}

export const api = {
  health: () => request<HealthInfo>('/health'),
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
  updateRepo: (owner: string, repo: string, body: { description?: string; visibility?: string }) =>
    request<void>(`/repos/${owner}/${repo}`, { method: 'PATCH', body: JSON.stringify(body) }),
  deleteRepo: (owner: string, repo: string) => request<void>(`/repos/${owner}/${repo}`, { method: 'DELETE' }),

  tree: (owner: string, repo: string, ref: string, path = '') =>
    request<FileEntry[]>(`/repos/${owner}/${repo}/tree?ref=${encodeURIComponent(ref)}&path=${encodeURIComponent(path)}`),
  blob: (owner: string, repo: string, ref: string, path: string) =>
    request<{ path: string; contentBase64: string; size: number }>(
      `/repos/${owner}/${repo}/blob?ref=${encodeURIComponent(ref)}&path=${encodeURIComponent(path)}`,
    ),
  commits: (owner: string, repo: string, ref: string, path?: string) =>
    request<Commit[]>(`/repos/${owner}/${repo}/commits?ref=${encodeURIComponent(ref)}${path ? `&path=${encodeURIComponent(path)}` : ''}`),
  commit: (owner: string, repo: string, sha: string) => request<Commit>(`/repos/${owner}/${repo}/commits/${sha}`),
  diff: (owner: string, repo: string, from: string, to: string) =>
    request<DiffFile[]>(`/repos/${owner}/${repo}/diff?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`),
  branches: (owner: string, repo: string) => request<Array<{ name: string; sha: string }>>(`/repos/${owner}/${repo}/branches`),
  tags: (owner: string, repo: string) => request<Array<{ name: string; sha: string }>>(`/repos/${owner}/${repo}/tags`),
  createTag: (owner: string, repo: string, name: string, ref: string) =>
    request<{ name: string; sha: string }>(`/repos/${owner}/${repo}/tags`, { method: 'POST', body: JSON.stringify({ name, ref }) }),
  lfsStatus: (owner: string, repo: string) => request<LfsStatus>(`/repos/${owner}/${repo}/lfs`),
  archiveUrl: (owner: string, repo: string, ref: string) =>
    `/api/v1/repos/${owner}/${repo}/archive?ref=${encodeURIComponent(ref)}`,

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
  createPull: (owner: string, repo: string, body: { title: string; body: string; headBranch: string; baseBranch: string; headOwner?: string; headRepo?: string }) =>
    request<PullRequest>(`/repos/${owner}/${repo}/pulls`, { method: 'POST', body: JSON.stringify(body) }),
  pullComments: (owner: string, repo: string, number: number) => request<Comment[]>(`/repos/${owner}/${repo}/pulls/${number}/comments`),
  addPullComment: (owner: string, repo: string, number: number, body: string) =>
    request<Comment>(`/repos/${owner}/${repo}/pulls/${number}/comments`, { method: 'POST', body: JSON.stringify(body) }),
  updatePull: (owner: string, repo: string, number: number, body: object) =>
    request<void>(`/repos/${owner}/${repo}/pulls/${number}`, { method: 'PATCH', body: JSON.stringify(body) }),
  mergePull: (owner: string, repo: string, number: number) =>
    request<{ merged: boolean; sha: string }>(`/repos/${owner}/${repo}/pulls/${number}/merge`, { method: 'POST', body: '{}' }),
  pullDiff: (owner: string, repo: string, number: number) =>
    request<DiffFile[]>(`/repos/${owner}/${repo}/pulls/${number}/diff`),
  forkRepo: (owner: string, repo: string) => request<{ fork: Repo }>(`/repos/${owner}/${repo}/fork`, { method: 'POST', body: '{}' }),
  syncFork: (owner: string, repo: string) =>
    request<{ syncedBranches: string[] }>(`/repos/${owner}/${repo}/sync`, { method: 'POST', body: '{}' }),
  starStatus: (owner: string, repo: string) => request<{ starred: boolean; count: number }>(`/repos/${owner}/${repo}/star`),
  star: (owner: string, repo: string) => request<{ starred: boolean; count: number }>(`/repos/${owner}/${repo}/star`, { method: 'POST', body: '{}' }),
  unstar: (owner: string, repo: string) => request<{ starred: boolean; count: number }>(`/repos/${owner}/${repo}/star`, { method: 'DELETE' }),
  watchStatus: (owner: string, repo: string) => request<{ watching: boolean }>(`/repos/${owner}/${repo}/watch`),
  watch: (owner: string, repo: string) => request<{ watching: boolean }>(`/repos/${owner}/${repo}/watch`, { method: 'POST', body: '{}' }),
  unwatch: (owner: string, repo: string) => request<{ watching: boolean }>(`/repos/${owner}/${repo}/watch`, { method: 'DELETE' }),

  listCollaborators: (owner: string, repo: string) => request<Collaborator[]>(`/repos/${owner}/${repo}/collaborators`),
  setCollaborator: (owner: string, repo: string, username: string, role: string) =>
    request<Collaborator>(`/repos/${owner}/${repo}/collaborators/${encodeURIComponent(username)}`, { method: 'PUT', body: JSON.stringify({ role }) }),
  removeCollaborator: (owner: string, repo: string, username: string) =>
    request<void>(`/repos/${owner}/${repo}/collaborators/${encodeURIComponent(username)}`, { method: 'DELETE' }),
  listWebhooks: (owner: string, repo: string) => request<WebhookInfo[]>(`/repos/${owner}/${repo}/webhooks`),
  createWebhook: (owner: string, repo: string, body: { url: string; events: string[]; secret: string }) =>
    request<WebhookInfo>(`/repos/${owner}/${repo}/webhooks`, { method: 'POST', body: JSON.stringify(body) }),
  deleteWebhook: (owner: string, repo: string, id: number) =>
    request<void>(`/repos/${owner}/${repo}/webhooks/${id}`, { method: 'DELETE' }),
  listWebhookDeliveries: (owner: string, repo: string, id: number) =>
    request<WebhookDelivery[]>(`/repos/${owner}/${repo}/webhooks/${id}/deliveries`),

  listOrgs: () => request<Org[]>('/orgs'),
  createOrg: (body: { name: string; description: string }) => request<Org>('/orgs', { method: 'POST', body: JSON.stringify(body) }),
  getOrg: (name: string) => request<Org>(`/orgs/${encodeURIComponent(name)}`),
  createOrgRepo: (org: string, body: { name: string; description: string; visibility: string; initializeReadme: boolean }) =>
    request<Repo>(`/orgs/${encodeURIComponent(org)}/repos`, { method: 'POST', body: JSON.stringify(body) }),
  listOrgMembers: (org: string) => request<OrgMember[]>(`/orgs/${encodeURIComponent(org)}/members`),
  addOrgMember: (org: string, username: string, role = 'MEMBER') =>
    request<OrgMember>(`/orgs/${encodeURIComponent(org)}/members/${encodeURIComponent(username)}`, { method: 'POST', body: JSON.stringify({ role }) }),
  removeOrgMember: (org: string, username: string) =>
    request<void>(`/orgs/${encodeURIComponent(org)}/members/${encodeURIComponent(username)}`, { method: 'DELETE' }),
  listTeams: (org: string) => request<Team[]>(`/orgs/${encodeURIComponent(org)}/teams`),
  createTeam: (org: string, body: { name: string; description: string }) =>
    request<Team>(`/orgs/${encodeURIComponent(org)}/teams`, { method: 'POST', body: JSON.stringify(body) }),
  getTeam: (org: string, teamId: number) => request<Team>(`/orgs/${encodeURIComponent(org)}/teams/${teamId}`),
  deleteTeam: (org: string, teamId: number) => request<void>(`/orgs/${encodeURIComponent(org)}/teams/${teamId}`, { method: 'DELETE' }),
  listTeamMembers: (org: string, teamId: number) => request<TeamMember[]>(`/orgs/${encodeURIComponent(org)}/teams/${teamId}/members`),
  addTeamMember: (org: string, teamId: number, username: string) =>
    request<TeamMember>(`/orgs/${encodeURIComponent(org)}/teams/${teamId}/members/${encodeURIComponent(username)}`, { method: 'POST', body: '{}' }),
  removeTeamMember: (org: string, teamId: number, username: string) =>
    request<void>(`/orgs/${encodeURIComponent(org)}/teams/${teamId}/members/${encodeURIComponent(username)}`, { method: 'DELETE' }),
  listTeamRepos: (org: string, teamId: number) => request<TeamRepo[]>(`/orgs/${encodeURIComponent(org)}/teams/${teamId}/repos`),
  setTeamRepo: (org: string, teamId: number, owner: string, repo: string, access: string) =>
    request<TeamRepo>(`/orgs/${encodeURIComponent(org)}/teams/${teamId}/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}`, { method: 'PUT', body: JSON.stringify({ access }) }),
  removeTeamRepo: (org: string, teamId: number, owner: string, repo: string) =>
    request<void>(`/orgs/${encodeURIComponent(org)}/teams/${teamId}/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}`, { method: 'DELETE' }),

  activity: (scope?: 'all' | 'following') => request<Activity[]>(`/activity${scope === 'following' ? '?scope=following' : ''}`),

  listReleases: (owner: string, repo: string) => request<Release[]>(`/repos/${owner}/${repo}/releases`),
  createRelease: (owner: string, repo: string, body: { tag: string; name: string; body: string }) =>
    request<Release>(`/repos/${owner}/${repo}/releases`, { method: 'POST', body: JSON.stringify(body) }),
  releaseDetail: (owner: string, repo: string, tag: string) =>
    request<{ release: Release; assets: ReleaseAsset[] }>(`/repos/${owner}/${repo}/releases/${encodeURIComponent(tag)}`),
  // Uploads go through request() too, so a size limit or a lost connection surfaces as an ApiError with the server's reason.
  uploadReleaseAsset: (owner: string, repo: string, tag: string, file: File) => {
    const form = new FormData()
    form.append('file', file)
    return request<ReleaseAsset>(`/repos/${owner}/${repo}/releases/${encodeURIComponent(tag)}/assets`, {
      method: 'POST', body: form, timeoutMs: UPLOAD_TIMEOUT_MS,
    })
  },
  releaseAssetUrl: (owner: string, repo: string, tag: string, assetId: number) =>
    `/api/v1/repos/${owner}/${repo}/releases/${encodeURIComponent(tag)}/assets/${assetId}/download`,

  search: (q: string, type: string) =>
    request<{
      type: string; repos: Repo[]
      codeHits: Array<{ repo: string; path: string; sha: string; snippet: string }>
      commits: Commit[]
    }>(`/search?q=${encodeURIComponent(q)}&type=${type}`),

  uploadZip: (owner: string, repo: string, file: File) => {
    const form = new FormData()
    form.append('file', file)
    return request<{ sha: string }>(`/repos/${owner}/${repo}/upload`, { method: 'POST', body: form, timeoutMs: UPLOAD_TIMEOUT_MS })
  },

  listTokens: () => request<TokenInfo[]>('/account/tokens'),
  createToken: (name: string) => request<{ id: number; token: string }>('/account/tokens', { method: 'POST', body: JSON.stringify({ name }) }),
  deleteToken: (id: number) => request<void>(`/account/tokens/${id}`, { method: 'DELETE' }),
  listSshKeys: () => request<SshKeyInfo[]>('/account/ssh-keys'),
  createSshKey: (title: string, publicKey: string) =>
    request<SshKeyInfo>('/account/ssh-keys', { method: 'POST', body: JSON.stringify({ title, publicKey }) }),
  deleteSshKey: (id: number) => request<void>(`/account/ssh-keys/${id}`, { method: 'DELETE' }),

  adminUsers: () => request<User[]>('/admin/users'),
  adminDisableUser: (id: number) => request<void>(`/admin/users/${id}/disable`, { method: 'POST' }),
  adminEnableUser: (id: number) => request<void>(`/admin/users/${id}/enable`, { method: 'POST' }),
  adminInvites: () => request<InviteInfo[]>('/admin/invites'),
  adminCreateInvite: () => request<{ id: number; code: string; expiresAt: number }>('/admin/invites', { method: 'POST', body: '{}' }),
  adminDeleteInvite: (id: number) => request<void>(`/admin/invites/${id}`, { method: 'DELETE' }),
  adminServer: () => request<ServerStatus>('/admin/server'),
  adminUpdateServer: (body: { httpPort?: number; httpsEnabled?: boolean; sshPort?: number; syncIntervalMinutes?: number }) =>
    request<void>('/admin/server', { method: 'PATCH', body: JSON.stringify(body) }),
  adminBackup: () => request<BackupPeer[]>('/admin/backup'),
  adminGeneratePairing: () => request<PairingInfo>('/admin/backup/pairing', { method: 'POST', body: '{}' }),
  adminDeleteBackupPeer: (id: number) => request<void>(`/admin/backup/peers/${id}`, { method: 'DELETE' }),
  adminLogs: () => request<Array<{ time: number; level: string; message: string }>>('/admin/logs'),
}
