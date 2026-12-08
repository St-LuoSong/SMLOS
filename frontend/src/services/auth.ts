import { http, type ApiEnvelope } from './http'
import type { ThemeMode } from '@/stores/theme'

export interface UserPreferences {
  emailNotification: boolean
  taskCompletionNotice: boolean
  profileVisibleToGroup: boolean
}

export interface UserProfile {
  id: string
  username: string
  email: string | null
  nickname: string
  avatarUrl: string | null
  bio: string | null
  role: 'ADMIN' | 'USER'
  themePreference: ThemeMode
  preferences: UserPreferences
  ownedKbCount: number
  sharedKbCount: number
  createdAt: string
}

export interface AuthTokenPayload {
  accessToken: string
  refreshToken: string
  tokenType: string
  expiresInSeconds: number
  user: UserProfile
}

export interface RegisterPayload {
  username: string
  password: string
  nickname?: string
  email?: string
  inviteCode?: string
}

export interface LoginPayload {
  account: string
  password: string
}

export interface UpdateProfilePayload {
  nickname: string
  email?: string
  avatarUrl?: string
  bio?: string
}

export interface UpdatePreferencesPayload {
  themePreference?: ThemeMode
  emailNotification?: boolean
  taskCompletionNotice?: boolean
  profileVisibleToGroup?: boolean
}

export interface ChangePasswordPayload {
  currentPassword: string
  newPassword: string
}

export interface UserSessionItem {
  id: string
  deviceInfo: string | null
  ipAddress: string | null
  current: boolean
  lastActiveAt: string
  createdAt: string
  expiresAt: string
}

export interface AdminSettings {
  brandName: string
  registrationMode: 'OPEN' | 'INVITE_ONLY'
  largeDocPageThreshold: number
}

export interface InviteCodeItem {
  id: string
  code: string
  maxUses: number
  usedCount: number
  enabled: boolean
  expired: boolean
  expiresAt: string | null
  createdAt: string
}

export interface CreateInviteCodePayload {
  code?: string
  maxUses?: number
  validDays?: number | null
}

export async function registerAccount(payload: RegisterPayload): Promise<AuthTokenPayload> {
  const { data } = await http.post<ApiEnvelope<AuthTokenPayload>>('/api/v1/auth/register', payload)
  return data.data
}

export async function loginAccount(payload: LoginPayload): Promise<AuthTokenPayload> {
  const { data } = await http.post<ApiEnvelope<AuthTokenPayload>>('/api/v1/auth/login', payload)
  return data.data
}

export async function logoutAccount(): Promise<void> {
  await http.post('/api/v1/auth/logout')
}

export async function fetchCurrentUser(): Promise<UserProfile> {
  const { data } = await http.get<ApiEnvelope<UserProfile>>('/api/v1/user/me')
  return data.data
}

export async function updateUserProfile(payload: UpdateProfilePayload): Promise<UserProfile> {
  const { data } = await http.put<ApiEnvelope<UserProfile>>('/api/v1/user/profile', payload)
  return data.data
}

export async function updateUserPreferences(
  payload: UpdatePreferencesPayload,
): Promise<UserProfile> {
  const { data } = await http.put<ApiEnvelope<UserProfile>>('/api/v1/user/preferences', payload)
  return data.data
}

export async function changeUserPassword(
  payload: ChangePasswordPayload,
): Promise<{ passwordUpdated: boolean; revokedOtherSessions: number }> {
  const { data } = await http.put<
    ApiEnvelope<{ passwordUpdated: boolean; revokedOtherSessions: number }>
  >('/api/v1/user/password', payload)
  return data.data
}

export async function fetchUserSessions(): Promise<UserSessionItem[]> {
  const { data } = await http.get<ApiEnvelope<UserSessionItem[]>>('/api/v1/user/sessions')
  return data.data
}

export async function revokeUserSession(sessionId: string): Promise<void> {
  await http.delete(`/api/v1/user/sessions/${sessionId}`)
}

export async function deleteCurrentAccount(currentPassword: string): Promise<void> {
  await http.delete('/api/v1/user/account', {
    data: { currentPassword },
  })
}

export async function fetchAdminSettings(): Promise<AdminSettings> {
  const { data } = await http.get<ApiEnvelope<AdminSettings>>('/api/v1/admin/settings')
  return data.data
}

export async function updateAdminSettings(payload: AdminSettings): Promise<AdminSettings> {
  const { data } = await http.put<ApiEnvelope<AdminSettings>>('/api/v1/admin/settings', payload)
  return data.data
}

export async function fetchInviteCodes(): Promise<InviteCodeItem[]> {
  const { data } = await http.get<ApiEnvelope<InviteCodeItem[]>>('/api/v1/admin/invite-codes')
  return data.data
}

export async function createInviteCode(
  payload: CreateInviteCodePayload,
): Promise<InviteCodeItem> {
  const { data } = await http.post<ApiEnvelope<InviteCodeItem>>(
    '/api/v1/admin/invite-codes',
    payload,
  )
  return data.data
}

export async function toggleInviteCode(id: string): Promise<InviteCodeItem> {
  const { data } = await http.patch<ApiEnvelope<InviteCodeItem>>(
    `/api/v1/admin/invite-codes/${id}/toggle`,
  )
  return data.data
}
