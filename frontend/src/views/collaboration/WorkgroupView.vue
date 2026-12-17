<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ArrowRight,
  BookOpen,
  Check,
  ClipboardCheck,
  Copy,
  Crown,
  Eye,
  FileCheck2,
  KeyRound,
  LogOut,
  Pencil,
  Plus,
  RefreshCw,
  Share2,
  Shield,
  Trash2,
  Trophy,
  Undo2,
  Upload,
  UserPlus,
  Users,
  X,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import FileRequestPreviewDialog from '@/components/collaboration/FileRequestPreviewDialog.vue'
import { startOrResumeAttempt } from '@/services/attempts'
import { fetchExamPapers, type PaperSummaryItem } from '@/services/exams'
import { extractApiError } from '@/services/http'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import {
  addWorkgroupMember,
  approveFileChangeRequest,
  createWorkgroup,
  dissolveWorkgroup,
  fetchGroupExamScoreboard,
  fetchMyWorkgroups,
  fetchWorkgroupDetail,
  fetchWorkgroupFileRequests,
  joinWorkgroupByCode,
  publishGroupExam,
  refreshWorkgroupInviteCode,
  rejectFileChangeRequest,
  removeWorkgroupMember,
  revokeKbShareFromWorkgroup,
  shareKbToWorkgroup,
  submitUploadFileRequest,
  transferWorkgroupOwnership,
  updateWorkgroup,
  updateWorkgroupMemberRole,
  withdrawFileChangeRequest,
  type FileChangeRequestItem,
  type FileChangeRequestStatus,
  type GroupExamItem,
  type GroupExamScoreboardRow,
  type SharePermission,
  type WorkgroupDetail,
  type WorkgroupMemberItem,
  type WorkgroupRole,
  type WorkgroupSummary,
} from '@/services/workgroup'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'

const router = useRouter()
const authStore = useAuthStore()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')
const myUserId = computed(() => String(authStore.user?.id || ''))

const loadingList = ref(false)
const loadingDetail = ref(false)
const groups = ref<WorkgroupSummary[]>([])
const activeGroupId = ref<string | null>(null)
const detail = ref<WorkgroupDetail | null>(null)
const activeTab = ref<'kbs' | 'requests' | 'members' | 'exams'>('kbs')

// TASK-020 资料变更审批队列
const fileRequests = ref<FileChangeRequestItem[]>([])
const loadingRequests = ref(false)
const requestStatusFilter = ref<'ALL' | FileChangeRequestStatus>('ALL')
const reviewingRequestId = ref<string | null>(null)
const previewDialogVisible = ref(false)
const previewTargetRequest = ref<FileChangeRequestItem | null>(null)

// 提交上传审核申请弹窗
const uploadReqVisible = ref(false)
const uploadReqKbId = ref('')
const uploadReqFile = ref<File | null>(null)
const uploadReqReason = ref('')
const uploadReqAutoStage2 = ref(true)
const submittingUploadReq = ref(false)
const uploadReqInputRef = ref<HTMLInputElement | null>(null)

// 创建 / 邀请码加入 / 编辑工作组
const createVisible = ref(false)
const createForm = ref({ name: '', description: '' })
const creating = ref(false)

const editGroupVisible = ref(false)
const editGroupForm = ref({ name: '', description: '' })
const updatingGroup = ref(false)

const joinVisible = ref(false)
const joinCode = ref('')
const joining = ref(false)

// 邀请成员
const inviteVisible = ref(false)
const inviteForm = ref<{ account: string; role: WorkgroupRole }>({ account: '', role: 'EDITOR' })
const inviting = ref(false)

// 共享知识库
const shareVisible = ref(false)
const ownedKbs = ref<KnowledgeBaseItem[]>([])
const shareForm = ref<{ kbId: string; permission: SharePermission }>({ kbId: '', permission: 'EDIT' })
const sharing = ref(false)

// 发布工作组统考
const publishExamVisible = ref(false)
const myPublishedPapers = ref<PaperSummaryItem[]>([])
const publishExamForm = ref<{
  paperId: string
  answerReleasePolicy: 'IMMEDIATE_AFTER_SUBMIT' | 'AFTER_DEADLINE' | 'MANUAL'
  deadlineAt: string
}>({
  paperId: '',
  answerReleasePolicy: 'AFTER_DEADLINE',
  deadlineAt: '',
})
const publishingExam = ref(false)

// 统考成绩单弹窗
const scoreboardVisible = ref(false)
const scoreboardTitle = ref('')
const scoreboardLoading = ref(false)
const scoreboardRows = ref<GroupExamScoreboardRow[]>([])
const startingExamPaperId = ref<string | null>(null)

const activeGroup = computed(() => detail.value?.group || null)
const isOwner = computed(() => activeGroup.value?.myRole === 'OWNER')
const isManager = computed(() =>
  activeGroup.value?.myRole === 'OWNER' || activeGroup.value?.myRole === 'ADMIN',
)
const canSubmitFileRequests = computed(() => {
  const role = activeGroup.value?.myRole
  return role === 'EDITOR' || role === 'ADMIN' || role === 'OWNER'
})
const editableSharedKbs = computed(() =>
  (detail.value?.sharedKbs || []).filter((s) => s.permission === 'EDIT' || s.permission === 'MANAGE'),
)
const pendingRequestCount = computed(() => {
  const fromList = fileRequests.value.filter((r) => r.status === 'PENDING').length
  if (requestStatusFilter.value === 'ALL' || requestStatusFilter.value === 'PENDING') {
    return Math.max(fromList, activeGroup.value?.pendingFileRequestCount || 0)
  }
  return activeGroup.value?.pendingFileRequestCount || 0
})

const ROLE_LABELS: Record<string, string> = {
  OWNER: '组长 (OWNER)',
  ADMIN: '管理员 (ADMIN)',
  EDITOR: '协作者 (EDITOR)',
  VIEWER: '只读成员 (VIEWER)',
}

const SHARE_PERM_LABELS: Record<string, string> = {
  READ: '只读浏览 & RAG',
  EDIT: '协同编辑 & 原件审核',
  MANAGE: '管理员直通 & 完整协作',
}

const REQ_STATUS_LABELS: Record<string, { text: string; type: 'warning' | 'success' | 'danger' | 'info' }> = {
  PENDING: { text: '待审核', type: 'warning' },
  APPROVED: { text: '已通过', type: 'success' },
  REJECTED: { text: '已驳回', type: 'danger' },
  WITHDRAWN: { text: '已撤回', type: 'info' },
}

function formatFileSize(bytes: number): string {
  if (!bytes || bytes <= 0) return '0 B'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

function formatTime(raw: string | null | undefined): string {
  if (!raw) return '--'
  return raw.replace('T', ' ').slice(0, 16)
}

function policyLabel(policy: string): string {
  if (policy === 'AFTER_DEADLINE') return '截止后统一公开答案'
  if (policy === 'MANUAL') return '手动公开答案'
  return '交卷即看答案'
}

async function loadGroups(keepSelection = true) {
  loadingList.value = true
  try {
    groups.value = await fetchMyWorkgroups()
    if (groups.value.length === 0) {
      activeGroupId.value = null
      detail.value = null
      return
    }
    const target =
      keepSelection && activeGroupId.value && groups.value.some((g) => g.id === activeGroupId.value)
        ? activeGroupId.value
        : groups.value[0].id
    await selectGroup(target)
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载工作组列表失败'))
  } finally {
    loadingList.value = false
  }
}

async function selectGroup(groupId: string) {
  activeGroupId.value = groupId
  loadingDetail.value = true
  try {
    detail.value = await fetchWorkgroupDetail(groupId)
    await loadFileRequests(groupId)
  } catch (error: any) {
    ElMessage.error(extractApiError(error, '加载工作组详情失败'))
    if (error?.response?.status === 403 || error?.response?.status === 404) {
      detail.value = null
      fileRequests.value = []
      await loadGroups(false)
    }
  } finally {
    loadingDetail.value = false
  }
}

async function loadFileRequests(groupId = activeGroupId.value) {
  if (!groupId) {
    fileRequests.value = []
    return
  }
  loadingRequests.value = true
  try {
    fileRequests.value = await fetchWorkgroupFileRequests(groupId, {
      status: requestStatusFilter.value,
    })
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载资料审核队列失败'))
  } finally {
    loadingRequests.value = false
  }
}

function handleRequestFilterChange(next: 'ALL' | FileChangeRequestStatus) {
  requestStatusFilter.value = next
  void loadFileRequests()
}

function openUploadRequestDialog() {
  if (editableSharedKbs.value.length === 0) {
    ElMessage.warning('当前工作组暂无允许协作的共享知识库')
    return
  }
  uploadReqKbId.value = editableSharedKbs.value[0].kbId
  uploadReqFile.value = null
  uploadReqReason.value = ''
  uploadReqAutoStage2.value = true
  uploadReqVisible.value = true
}

function onUploadReqFilePick(evt: Event) {
  const input = evt.target as HTMLInputElement
  uploadReqFile.value = input.files?.[0] || null
  input.value = ''
}

async function handleSubmitUploadRequest() {
  if (!activeGroup.value || !uploadReqKbId.value || !uploadReqFile.value) {
    ElMessage.warning('请选择目标知识库与要提交审核的原件文件')
    return
  }
  submittingUploadReq.value = true
  try {
    await submitUploadFileRequest(
      activeGroup.value.id,
      uploadReqKbId.value,
      uploadReqFile.value,
      uploadReqReason.value,
      uploadReqAutoStage2.value,
    )
    uploadReqVisible.value = false
    activeTab.value = 'requests'
    ElMessage.success('已提交资料上传审核申请，文件暂存待审（审批通过后才会入库解析）')
    await selectGroup(activeGroup.value.id)
  } catch (error) {
    ElMessage.error(extractApiError(error, '提交上传审核申请失败'))
  } finally {
    submittingUploadReq.value = false
  }
}

function openPreviewRequest(req: FileChangeRequestItem) {
  previewTargetRequest.value = req
  previewDialogVisible.value = true
}

async function handleApproveRequest(req: FileChangeRequestItem, presetComment?: string) {
  let comment = presetComment
  if (comment === undefined) {
    try {
      const promptRes = await ElMessageBox.prompt(
        req.requestType === 'ADD'
          ? `确认批准「${req.originalFilename}」正式并入《${req.kbName}》并启动异步解析吗？`
          : `确认批准从《${req.kbName}》彻底删除原件「${req.originalFilename}」并清理向量索引吗？`,
        '审批通过',
        {
          confirmButtonText: '确认通过',
          cancelButtonText: '取消',
          inputPlaceholder: '可选：填写审批备注',
          inputValue: '',
        },
      )
      comment = promptRes.value || ''
    } catch {
      return
    }
  }
  reviewingRequestId.value = req.id
  try {
    await approveFileChangeRequest(req.groupId, req.id, comment)
    previewDialogVisible.value = false
    ElMessage.success(
      req.requestType === 'ADD'
        ? '已批准入库，后台已启动原件解析与向量索引'
        : '已批准删除，原件与对应向量已同步清理',
    )
    await selectGroup(req.groupId)
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '审批操作失败'))
  } finally {
    reviewingRequestId.value = null
  }
}

async function handleRejectRequest(req: FileChangeRequestItem, presetComment?: string) {
  let comment = presetComment
  if (comment === undefined) {
    try {
      const promptRes = await ElMessageBox.prompt(
        `请输入驳回「${req.originalFilename}」变更申请的原因（将展示给提交人）：`,
        '驳回申请',
        {
          confirmButtonText: '确认驳回',
          cancelButtonText: '取消',
          inputPlaceholder: '例如：资料重复 / 扫描模糊 / 与课程无关',
          inputValue: '',
        },
      )
      comment = promptRes.value || ''
    } catch {
      return
    }
  }
  reviewingRequestId.value = req.id
  try {
    await rejectFileChangeRequest(req.groupId, req.id, comment)
    previewDialogVisible.value = false
    ElMessage.success('已驳回该申请并清理暂存文件')
    await selectGroup(req.groupId)
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '驳回操作失败'))
  } finally {
    reviewingRequestId.value = null
  }
}

async function handleWithdrawRequest(req: FileChangeRequestItem) {
  try {
    await ElMessageBox.confirm(`确认撤回对「${req.originalFilename}」的变更申请吗？`, '撤回申请', {
      type: 'warning',
      confirmButtonText: '确认撤回',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  reviewingRequestId.value = req.id
  try {
    await withdrawFileChangeRequest(req.groupId, req.id)
    ElMessage.success('已撤回申请')
    await selectGroup(req.groupId)
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '撤回申请失败'))
  } finally {
    reviewingRequestId.value = null
  }
}

function openEditGroupDialog() {
  if (!activeGroup.value) return
  editGroupForm.value = {
    name: activeGroup.value.name,
    description: activeGroup.value.description || '',
  }
  editGroupVisible.value = true
}

async function handleUpdateGroup() {
  if (!activeGroup.value || !editGroupForm.value.name.trim()) {
    ElMessage.warning('请输入工作组名称')
    return
  }
  updatingGroup.value = true
  try {
    await updateWorkgroup(activeGroup.value.id, {
      name: editGroupForm.value.name.trim(),
      description: editGroupForm.value.description.trim() || undefined,
    })
    editGroupVisible.value = false
    ElMessage.success('已更新工作组信息')
    await selectGroup(activeGroup.value.id)
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '更新工作组信息失败'))
  } finally {
    updatingGroup.value = false
  }
}

async function handleChangeSharePermission(kbId: string, permission: SharePermission) {
  if (!activeGroup.value) return
  try {
    await shareKbToWorkgroup(activeGroup.value.id, { kbId, permission })
    ElMessage.success(`已调整共享权限为：${SHARE_PERM_LABELS[permission]}`)
    await selectGroup(activeGroup.value.id)
  } catch (error) {
    ElMessage.error(extractApiError(error, '调整知识库共享权限失败'))
    await selectGroup(activeGroup.value.id)
  }
}

async function handleCreateGroup() {
  if (!createForm.value.name.trim()) {
    ElMessage.warning('请输入工作组名称')
    return
  }
  creating.value = true
  try {
    const created = await createWorkgroup({
      name: createForm.value.name.trim(),
      description: createForm.value.description.trim() || undefined,
    })
    createVisible.value = false
    createForm.value = { name: '', description: '' }
    ElMessage.success(`已创建工作组「${created.name}」`)
    activeGroupId.value = created.id
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '创建工作组失败'))
  } finally {
    creating.value = false
  }
}

async function handleJoinByCode() {
  if (!joinCode.value.trim()) {
    ElMessage.warning('请输入工作组邀请码')
    return
  }
  joining.value = true
  try {
    const joined = await joinWorkgroupByCode(joinCode.value.trim())
    joinVisible.value = false
    joinCode.value = ''
    ElMessage.success(`已加入工作组「${joined.name}」`)
    activeGroupId.value = joined.id
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '加入工作组失败'))
  } finally {
    joining.value = false
  }
}

async function handleCopyInviteCode() {
  const code = activeGroup.value?.inviteCode
  if (!code) return
  try {
    await navigator.clipboard.writeText(code)
    ElMessage.success(`邀请码 ${code} 已复制到剪贴板`)
  } catch {
    ElMessage.info(`工作组邀请码：${code}`)
  }
}

async function handleRefreshInviteCode() {
  if (!activeGroup.value) return
  try {
    const nextCode = await refreshWorkgroupInviteCode(activeGroup.value.id)
    if (detail.value) {
      detail.value.group.inviteCode = nextCode
    }
    ElMessage.success(`已刷新邀请码：${nextCode}`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '刷新邀请码失败'))
  }
}

async function handleAddMember() {
  if (!activeGroup.value || !inviteForm.value.account.trim()) {
    ElMessage.warning('请输入对方的用户名或邮箱')
    return
  }
  inviting.value = true
  try {
    await addWorkgroupMember(activeGroup.value.id, {
      account: inviteForm.value.account.trim(),
      role: inviteForm.value.role,
    })
    inviteVisible.value = false
    inviteForm.value = { account: '', role: 'EDITOR' }
    ElMessage.success('已添加成员至工作组')
    await selectGroup(activeGroup.value.id)
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '邀请成员失败'))
  } finally {
    inviting.value = false
  }
}

async function handleRoleChange(member: WorkgroupMemberItem, nextRole: WorkgroupRole) {
  if (!activeGroup.value) return
  try {
    await updateWorkgroupMemberRole(activeGroup.value.id, member.userId, nextRole)
    ElMessage.success(`已将 ${member.nickname} 的角色调整为 ${ROLE_LABELS[nextRole]}`)
    await selectGroup(activeGroup.value.id)
  } catch (error) {
    ElMessage.error(extractApiError(error, '调整成员角色失败'))
    await selectGroup(activeGroup.value.id)
  }
}

async function handleTransferOwner(member: WorkgroupMemberItem) {
  if (!activeGroup.value) return
  try {
    await ElMessageBox.confirm(
      `确定将工作组「${activeGroup.value.name}」的组长所有权转让给 ${member.nickname}（${member.username}）吗？转让后您将自动变为管理员（ADMIN）。`,
      '确认转让组长所有权',
      { type: 'warning', confirmButtonText: '确认转让', cancelButtonText: '取消' },
    )
    await transferWorkgroupOwnership(activeGroup.value.id, member.userId)
    ElMessage.success(`已将组长所有权转让给 ${member.nickname}`)
    await loadGroups(true)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, '转让组长所有权失败'))
    }
  }
}

async function handleRemoveOrLeave(member: WorkgroupMemberItem) {
  if (!activeGroup.value) return
  const isSelf = member.userId === myUserId.value
  try {
    await ElMessageBox.confirm(
      isSelf
        ? `确定主动退出工作组「${activeGroup.value.name}」吗？退出后将失去该组共享知识库的访问权限。`
        : `确定将成员 ${member.nickname} 移出工作组「${activeGroup.value.name}」吗？`,
      isSelf ? '确认退出工作组' : '确认移除成员',
      { type: 'warning', confirmButtonText: '确认', cancelButtonText: '取消' },
    )
    await removeWorkgroupMember(activeGroup.value.id, member.userId)
    ElMessage.success(isSelf ? '已退出该工作组' : `已移除成员 ${member.nickname}`)
    await loadGroups(!isSelf)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, isSelf ? '退出工作组失败' : '移除成员失败'))
    }
  }
}

async function handleDissolveGroup() {
  if (!activeGroup.value) return
  try {
    await ElMessageBox.confirm(
      `确定解散工作组「${activeGroup.value.name}」吗？该操作将解除组内全部共享授权（不会删除各成员私有知识库原件），且不可撤销。`,
      '确认解散工作组',
      { type: 'error', confirmButtonText: '彻底解散', cancelButtonText: '取消' },
    )
    await dissolveWorkgroup(activeGroup.value.id)
    ElMessage.success('工作组已解散')
    await loadGroups(false)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, '解散工作组失败'))
    }
  }
}

async function openShareKbDialog() {
  shareVisible.value = true
  try {
    const all = await fetchKnowledgeBases({ archived: 'active' })
    ownedKbs.value = all.filter((k) => k.ownerUserId === myUserId.value || k.accessRole === 'OWNER')
    shareForm.value = {
      kbId: ownedKbs.value[0]?.id || '',
      permission: 'EDIT',
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载可共享知识库失败'))
  }
}

async function handleShareKb() {
  if (!activeGroup.value || !shareForm.value.kbId) {
    ElMessage.warning('请选择要共享的知识库')
    return
  }
  sharing.value = true
  try {
    await shareKbToWorkgroup(activeGroup.value.id, shareForm.value)
    shareVisible.value = false
    ElMessage.success('已将知识库共享至工作组')
    await selectGroup(activeGroup.value.id)
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '共享知识库失败'))
  } finally {
    sharing.value = false
  }
}

async function handleRevokeShare(kbId: string, kbName: string) {
  if (!activeGroup.value) return
  try {
    await ElMessageBox.confirm(
      `确定取消知识库「${kbName}」在当前工作组的共享授权吗？`,
      '取消共享确认',
      { type: 'warning', confirmButtonText: '确认取消共享', cancelButtonText: '保留' },
    )
    await revokeKbShareFromWorkgroup(activeGroup.value.id, kbId)
    ElMessage.success('已取消知识库共享')
    await selectGroup(activeGroup.value.id)
    await loadGroups(true)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, '取消共享失败'))
    }
  }
}

async function openPublishExamDialog() {
  publishExamVisible.value = true
  try {
    const papers = await fetchExamPapers()
    myPublishedPapers.value = papers.filter((p) => p.status === 'PUBLISHED')
    const defaultDeadline = new Date(Date.now() + 72 * 3600 * 1000).toISOString().slice(0, 19)
    publishExamForm.value = {
      paperId: myPublishedPapers.value[0]?.id || '',
      answerReleasePolicy: 'AFTER_DEADLINE',
      deadlineAt: defaultDeadline,
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载已发布试卷失败'))
  }
}

async function handlePublishGroupExam() {
  if (!activeGroup.value || !publishExamForm.value.paperId) {
    ElMessage.warning('请选择一份已审核发布的试卷')
    return
  }
  publishingExam.value = true
  try {
    await publishGroupExam(activeGroup.value.id, publishExamForm.value.paperId, {
      answerReleasePolicy: publishExamForm.value.answerReleasePolicy,
      deadlineAt:
        publishExamForm.value.answerReleasePolicy === 'AFTER_DEADLINE'
          ? publishExamForm.value.deadlineAt || null
          : publishExamForm.value.deadlineAt || null,
    })
    publishExamVisible.value = false
    ElMessage.success('已发布为工作组统考，全体成员均可进入作答')
    await selectGroup(activeGroup.value.id)
    await loadGroups(true)
  } catch (error) {
    ElMessage.error(extractApiError(error, '发布工作组统考失败'))
  } finally {
    publishingExam.value = false
  }
}

async function handleEnterGroupExam(exam: GroupExamItem) {
  if (startingExamPaperId.value) return
  startingExamPaperId.value = exam.paperId
  try {
    const taking = await startOrResumeAttempt(exam.paperId)
    if (taking.resumed) {
      ElMessage.info('已为您恢复未完成的统考作答会话')
    }
    await router.push(`/exams/attempts/${taking.attemptId}`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '进入工作组统考失败'))
  } finally {
    startingExamPaperId.value = null
  }
}

async function openScoreboard(exam: GroupExamItem) {
  if (!activeGroup.value) return
  scoreboardTitle.value = exam.title
  scoreboardVisible.value = true
  scoreboardLoading.value = true
  try {
    scoreboardRows.value = await fetchGroupExamScoreboard(activeGroup.value.id, exam.paperId)
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载统考成绩单失败'))
  } finally {
    scoreboardLoading.value = false
  }
}

onMounted(() => {
  void loadGroups(false)
})
</script>

<template>
  <div class="wg-page" :class="{ 'is-dark': isDark }">
    <!-- 左栏：我的工作组列表 -->
    <aside class="wg-sidebar">
      <div class="wg-side-head">
        <h3>我的工作组</h3>
        <div class="wg-side-acts">
          <button type="button" class="wg-primary-btn" @click="createVisible = true">
            <Plus :size="14" />
            <span>新建</span>
          </button>
          <button type="button" class="wg-ghost-btn" @click="joinVisible = true">
            <KeyRound :size="14" />
            <span>邀请码加入</span>
          </button>
        </div>
      </div>

      <div class="wg-list" v-loading="loadingList">
        <div v-if="groups.length === 0" class="wg-empty-side">
          <Users :size="26" />
          <p>暂未加入任何学习工作组</p>
          <span>创建一个课程学习小组，或输入队友分享的 8 位邀请码加入。</span>
        </div>

        <button
          v-for="g in groups"
          :key="g.id"
          type="button"
          class="wg-list-item"
          :class="{ 'is-active': g.id === activeGroupId }"
          @click="selectGroup(g.id)"
        >
          <div class="wg-item-top">
            <span class="wg-item-name">{{ g.name }}</span>
            <span class="wg-role-chip" :class="`role-${g.myRole.toLowerCase()}`">
              {{ g.myRole }}
            </span>
          </div>
          <div class="wg-item-meta">
            <span>{{ g.memberCount }} 成员</span>
            <span>·</span>
            <span>{{ g.sharedKbCount }} 共享库</span>
            <span>·</span>
            <span>{{ g.groupExamCount }} 统考</span>
          </div>
        </button>
      </div>
    </aside>

    <!-- 右栏：工作组协作空间主舞台 -->
    <main class="wg-main" v-loading="loadingDetail">
      <div v-if="!activeGroup" class="wg-stage-empty">
        <Users :size="40" />
        <h2>工作组 RBAC 协作与共享学习空间</h2>
        <p>
          支持 4 级精细权限（OWNER / ADMIN / EDITOR / VIEWER）、课程知识库多成员协同编辑、以及截止前零答案泄露的组内统考。
        </p>
        <div class="wg-empty-btns">
          <button type="button" class="wg-primary-btn lg" @click="createVisible = true">
            <Plus :size="15" />
            <span>创建第一个学习工作组</span>
          </button>
          <button type="button" class="wg-ghost-btn lg" @click="joinVisible = true">
            <KeyRound :size="15" />
            <span>输入邀请码加入</span>
          </button>
        </div>
      </div>

      <template v-else-if="detail">
        <!-- 工作组概览头部卡片 -->
        <section class="wg-hero-card">
          <div class="wg-hero-left">
            <div class="wg-hero-title-row">
              <h2>{{ activeGroup.name }}</h2>
              <span class="wg-role-chip lg" :class="`role-${activeGroup.myRole.toLowerCase()}`">
                {{ ROLE_LABELS[activeGroup.myRole] || activeGroup.myRole }}
              </span>
            </div>
            <p class="wg-hero-desc">
              {{ activeGroup.description || '课程学习与教研协作空间，共享知识库支持按角色精细控权与实时协同编辑。' }}
            </p>
            <div class="wg-hero-meta">
              <span>组长：<strong>{{ activeGroup.ownerName }}</strong></span>
              <span>·</span>
              <span>创建于 {{ formatTime(activeGroup.createdAt) }}</span>
              <template v-if="activeGroup.inviteCode">
                <span>·</span>
                <span class="invite-code-pill">
                  邀请码：<code>{{ activeGroup.inviteCode }}</code>
                  <button type="button" class="ic-mini" title="复制邀请码" @click="handleCopyInviteCode">
                    <Copy :size="12" />
                  </button>
                  <button type="button" class="ic-mini" title="刷新邀请码" @click="handleRefreshInviteCode">
                    <RefreshCw :size="12" />
                  </button>
                </span>
              </template>
            </div>
          </div>

          <div class="wg-hero-actions">
            <button type="button" class="wg-primary-btn" @click="openShareKbDialog">
              <Share2 :size="14" />
              <span>共享知识库</span>
            </button>
            <button v-if="isManager" type="button" class="wg-ghost-btn" @click="openEditGroupDialog">
              <Pencil :size="14" />
              <span>编辑信息</span>
            </button>
            <button v-if="isManager" type="button" class="wg-ghost-btn" @click="inviteVisible = true">
              <UserPlus :size="14" />
              <span>邀请成员</span>
            </button>
            <button v-if="isOwner" type="button" class="wg-danger-btn" @click="handleDissolveGroup">
              <Trash2 :size="14" />
              <span>解散工作组</span>
            </button>
            <button
              v-else
              type="button"
              class="wg-danger-btn"
              @click="
                handleRemoveOrLeave({
                  id: '',
                  userId: myUserId,
                  username: authStore.user?.username || '',
                  nickname: authStore.user?.nickname || '',
                  email: null,
                  role: activeGroup.myRole,
                  joinedAt: '',
                })
              "
            >
              <LogOut :size="14" />
              <span>退出工作组</span>
            </button>
          </div>
        </section>

        <!-- 三标签切换栏 -->
        <section class="wg-content-card">
          <div class="wg-tabs-bar">
            <div class="wg-tab-pills">
              <button
                type="button"
                class="wg-tab"
                :class="{ 'is-active': activeTab === 'kbs' }"
                @click="activeTab = 'kbs'"
              >
                <BookOpen :size="14" />
                <span>共享知识库（{{ detail.sharedKbs.length }}）</span>
              </button>
              <button
                type="button"
                class="wg-tab"
                :class="{ 'is-active': activeTab === 'requests' }"
                @click="activeTab = 'requests'"
              >
                <FileCheck2 :size="14" />
                <span>资料审核队列</span>
                <span v-if="pendingRequestCount > 0" class="wg-tab-badge">
                  {{ pendingRequestCount }}
                </span>
              </button>
              <button
                type="button"
                class="wg-tab"
                :class="{ 'is-active': activeTab === 'members' }"
                @click="activeTab = 'members'"
              >
                <Shield :size="14" />
                <span>成员与 RBAC 权限（{{ detail.members.length }}）</span>
              </button>
              <button
                type="button"
                class="wg-tab"
                :class="{ 'is-active': activeTab === 'exams' }"
                @click="activeTab = 'exams'"
              >
                <ClipboardCheck :size="14" />
                <span>组内统考（{{ detail.groupExams.length }}）</span>
              </button>
            </div>

            <button
              v-if="activeTab === 'requests' && canSubmitFileRequests && editableSharedKbs.length > 0"
              type="button"
              class="wg-primary-btn"
              @click="openUploadRequestDialog"
            >
              <Upload :size="14" />
              <span>提交资料上传申请</span>
            </button>
            <button
              v-if="activeTab === 'exams' && isManager"
              type="button"
              class="wg-primary-btn"
              @click="openPublishExamDialog"
            >
              <Plus :size="14" />
              <span>发布组内统考</span>
            </button>
          </div>

          <!-- TAB 1: 共享知识库 -->
          <div v-if="activeTab === 'kbs'" class="wg-tab-body">
            <div v-if="detail.sharedKbs.length === 0" class="wg-inner-empty">
              <BookOpen :size="28" />
              <p>工作组内尚未共享任何课程知识库</p>
              <button type="button" class="wg-primary-btn" @click="openShareKbDialog">
                <Share2 :size="14" />
                <span>立即共享我的知识库</span>
              </button>
            </div>
            <div v-else class="wg-kb-grid">
              <div v-for="item in detail.sharedKbs" :key="item.shareId" class="wg-kb-card">
                <div class="wg-kb-top">
                  <el-select
                    v-if="item.ownerUserId === myUserId"
                    :model-value="item.permission"
                    size="small"
                    style="width: 148px"
                    @change="(val: SharePermission) => handleChangeSharePermission(item.kbId, val)"
                  >
                    <el-option label="只读浏览 & RAG" value="READ" />
                    <el-option label="可上传 & 协同编辑" value="EDIT" />
                    <el-option label="管理权限" value="MANAGE" />
                  </el-select>
                  <span v-else class="wg-perm-badge" :class="`perm-${item.permission.toLowerCase()}`">
                    {{ SHARE_PERM_LABELS[item.permission] || item.permission }}
                  </span>
                  <button
                    v-if="isManager || item.ownerUserId === myUserId"
                    type="button"
                    class="wg-mini-del"
                    title="取消共享"
                    @click="handleRevokeShare(item.kbId, item.kbName)"
                  >
                    <Trash2 :size="13" />
                  </button>
                </div>
                <h4 class="wg-kb-title">{{ item.kbName }}</h4>
                <div class="wg-kb-sub">
                  <span>所有者：{{ item.ownerName }}</span>
                  <span v-if="item.category">· {{ item.category }}</span>
                </div>
                <div class="wg-kb-foot">
                  <span>{{ item.fileCount }} 原件 · {{ item.nodeCount }} 节点</span>
                  <button
                    type="button"
                    class="wg-enter-link"
                    @click="router.push(`/knowledge/${item.kbId}`)"
                  >
                    <span>进入知识库</span>
                    <ArrowRight :size="13" />
                  </button>
                </div>
              </div>
            </div>
          </div>

          <!-- TAB 2: 资料审核队列（TASK-020 原件变更审批流） -->
          <div v-else-if="activeTab === 'requests'" class="wg-tab-body">
            <div class="wg-rbac-hint">
              <strong>原件变更治理规则（REQ-010）：</strong>
              上传原件全员只读；组长 / 管理员与知识库原所有者可直通上传与删除原件；协作者（EDITOR）上传或删除原件将进入本队列待审（暂存不污染向量索引），管理员可先在线预览再批复；只读成员（VIEWER）严守纯只读不可投稿。
            </div>

            <div class="wg-req-toolbar">
              <div class="wg-req-filters">
                <button
                  v-for="opt in [
                    { key: 'ALL', label: '全部' },
                    { key: 'PENDING', label: '待审核' },
                    { key: 'APPROVED', label: '已通过' },
                    { key: 'REJECTED', label: '已驳回' },
                    { key: 'WITHDRAWN', label: '已撤回' },
                  ] as const"
                  :key="opt.key"
                  type="button"
                  class="wg-filter-pill"
                  :class="{ 'is-active': requestStatusFilter === opt.key }"
                  @click="handleRequestFilterChange(opt.key)"
                >
                  {{ opt.label }}
                </button>
              </div>
              <el-button size="small" :loading="loadingRequests" @click="loadFileRequests()">
                <RefreshCw :size="13" style="margin-right: 4px" />
                刷新队列
              </el-button>
            </div>

            <div v-if="!loadingRequests && fileRequests.length === 0" class="wg-inner-empty">
              <FileCheck2 :size="28" />
              <p>当前筛选条件下暂无资料变更申请</p>
              <span v-if="activeGroup.myRole === 'VIEWER'">
                您当前为只读成员（VIEWER），仅可浏览组内共享资料与参与问答/统考。
              </span>
              <span v-else>
                协作者（EDITOR）提交的原件上传或删除申请会汇总在此，管理员预览核验通过后才会正式并入知识库。
              </span>
            </div>

            <div v-else class="wg-req-list">
              <div v-for="req in fileRequests" :key="req.id" class="wg-req-card">
                <div class="wg-req-main">
                  <div class="wg-req-top">
                    <el-tag :type="req.requestType === 'ADD' ? 'primary' : 'danger'" size="small" effect="plain">
                      {{ req.requestType === 'ADD' ? '上传申请' : '删除申请' }}
                    </el-tag>
                    <el-tag :type="REQ_STATUS_LABELS[req.status]?.type || 'info'" size="small">
                      {{ REQ_STATUS_LABELS[req.status]?.text || req.status }}
                    </el-tag>
                    <DocTypeIcon :ext="req.fileExt" :filename="req.originalFilename" :size="17" />
                    <span class="wg-req-filename">{{ req.originalFilename }}</span>
                    <span class="wg-req-size">
                      {{ req.fileExt.toUpperCase() }} · {{ formatFileSize(req.fileSizeBytes) }}
                    </span>
                  </div>
                  <div class="wg-req-meta">
                    <span>目标库：《{{ req.kbName }}》</span>
                    <span>·</span>
                    <span>提交人：{{ req.requesterName }}</span>
                    <span>·</span>
                    <span>{{ formatTime(req.createdAt) }}</span>
                    <template v-if="req.reviewerName && req.status !== 'PENDING'">
                      <span>·</span>
                      <span>处理人：{{ req.reviewerName }}（{{ formatTime(req.reviewedAt) }}）</span>
                    </template>
                  </div>
                  <div v-if="req.reason" class="wg-req-reason">申请说明：{{ req.reason }}</div>
                  <div v-if="req.reviewComment" class="wg-req-comment">
                    审批意见：{{ req.reviewComment }}
                  </div>
                </div>

                <div class="wg-req-actions table-action-row">
                  <el-button
                    v-if="req.canPreview"
                    size="small"
                    type="primary"
                    plain
                    @click="openPreviewRequest(req)"
                  >
                    <Eye :size="13" style="margin-right: 4px" />
                    预览原件
                  </el-button>
                  <el-button
                    v-if="req.canApprove"
                    size="small"
                    type="success"
                    :loading="reviewingRequestId === req.id"
                    @click="handleApproveRequest(req)"
                  >
                    <Check :size="13" style="margin-right: 3px" />
                    通过
                  </el-button>
                  <el-button
                    v-if="req.canApprove"
                    size="small"
                    type="danger"
                    plain
                    :loading="reviewingRequestId === req.id"
                    @click="handleRejectRequest(req)"
                  >
                    <X :size="13" style="margin-right: 3px" />
                    驳回
                  </el-button>
                  <el-button
                    v-if="req.canWithdraw"
                    size="small"
                    :loading="reviewingRequestId === req.id"
                    @click="handleWithdrawRequest(req)"
                  >
                    <Undo2 :size="13" style="margin-right: 3px" />
                    撤回
                  </el-button>
                </div>
              </div>
            </div>
          </div>

          <!-- TAB 3: 成员与 RBAC 权限 -->
          <div v-else-if="activeTab === 'members'" class="wg-tab-body">
            <div class="wg-rbac-hint">
              <strong>权限矩阵说明：</strong>
              <code>VIEWER</code> 仅可阅读/RAG问答/导出；<code>EDITOR</code> 可在共享授权范围内上传资料与协同编辑文档；<code>ADMIN</code> 可管理成员与发布统考；<code>OWNER</code> 拥有所有权转让与解散权限。
            </div>

            <el-table :data="detail.members" style="width: 100%">
              <el-table-column label="成员" min-width="200">
                <template #default="{ row }">
                  <div class="wg-member-cell">
                    <strong>{{ row.nickname }}</strong>
                    <span class="wg-member-sub">@{{ row.username }}</span>
                    <span v-if="row.userId === myUserId" class="wg-me-tag">我</span>
                  </div>
                </template>
              </el-table-column>

              <el-table-column label="RBAC 角色" width="220">
                <template #default="{ row }">
                  <span v-if="row.role === 'OWNER'" class="wg-role-chip role-owner">
                    <Crown :size="11" /> 组长 (OWNER)
                  </span>
                  <el-select
                    v-else-if="isManager && (isOwner || row.role !== 'ADMIN')"
                    :model-value="row.role"
                    size="small"
                    style="width: 170px"
                    @change="handleRoleChange(row, $event)"
                  >
                    <el-option v-if="isOwner" label="管理员 (ADMIN)" value="ADMIN" />
                    <el-option label="协作者 (EDITOR)" value="EDITOR" />
                    <el-option label="只读成员 (VIEWER)" value="VIEWER" />
                  </el-select>
                  <span v-else class="wg-role-chip" :class="`role-${row.role.toLowerCase()}`">
                    {{ ROLE_LABELS[row.role] || row.role }}
                  </span>
                </template>
              </el-table-column>

              <el-table-column label="加入时间" width="165">
                <template #default="{ row }">
                  <span>{{ formatTime(row.joinedAt) }}</span>
                </template>
              </el-table-column>

              <el-table-column label="操作" width="210" align="right">
                <template #default="{ row }">
                  <div class="wg-row-acts">
                    <el-button
                      v-if="isOwner && row.userId !== myUserId"
                      link
                      type="primary"
                      size="small"
                      @click="handleTransferOwner(row)"
                    >
                      转让组长
                    </el-button>
                    <el-button
                      v-if="
                        row.role !== 'OWNER' &&
                        (row.userId === myUserId || (isManager && (isOwner || row.role !== 'ADMIN')))
                      "
                      link
                      type="danger"
                      size="small"
                      @click="handleRemoveOrLeave(row)"
                    >
                      {{ row.userId === myUserId ? '退出' : '移出' }}
                    </el-button>
                  </div>
                </template>
              </el-table-column>
            </el-table>
          </div>

          <!-- TAB 3: 组内统考 -->
          <div v-else class="wg-tab-body">
            <div v-if="detail.groupExams.length === 0" class="wg-inner-empty">
              <ClipboardCheck :size="28" />
              <p>工作组暂未发布统考试卷</p>
              <span>组长或管理员可将任意「已审核发布」的试卷推送给全体成员限时统考，支持截止后统一公开答案。</span>
            </div>
            <div v-else class="wg-exam-list">
              <div v-for="exam in detail.groupExams" :key="exam.paperId" class="wg-exam-card">
                <div class="wg-exam-main">
                  <div class="wg-exam-top">
                    <h4>{{ exam.title }}</h4>
                    <span
                      class="wg-policy-chip"
                      :class="{ 'is-locked': exam.answerReleasePolicy === 'AFTER_DEADLINE' }"
                    >
                      {{ policyLabel(exam.answerReleasePolicy) }}
                    </span>
                  </div>
                  <div class="wg-exam-meta">
                    <span>知识库：{{ exam.kbName }}</span>
                    <span>·</span>
                    <span>{{ exam.questionCount }} 题 / {{ exam.totalScore }} 分 / {{ exam.durationMinutes }} 分钟</span>
                    <span>·</span>
                    <span>已交卷 {{ exam.submissionCount }} 人</span>
                    <span v-if="exam.averageScore !== null">· 均分 {{ exam.averageScore }}</span>
                    <span v-if="exam.deadlineAt">· 截止 {{ formatTime(exam.deadlineAt) }}</span>
                  </div>
                </div>

                <div class="wg-exam-actions">
                  <button
                    type="button"
                    class="wg-primary-btn"
                    :disabled="startingExamPaperId === exam.paperId"
                    @click="handleEnterGroupExam(exam)"
                  >
                    <span>
                      {{
                        startingExamPaperId === exam.paperId
                          ? '正在进入...'
                          : exam.myLatestStatus === 'IN_PROGRESS'
                            ? '继续作答'
                            : exam.myLatestStatus
                              ? '再次作答'
                              : '进入作答'
                      }}
                    </span>
                  </button>
                  <button
                    v-if="exam.myLatestAttemptId && exam.myLatestStatus && exam.myLatestStatus !== 'IN_PROGRESS'"
                    type="button"
                    class="wg-ghost-btn"
                    @click="router.push(`/exams/attempts/${exam.myLatestAttemptId}/report`)"
                  >
                    <span>我的报告</span>
                  </button>
                  <button
                    v-if="isManager"
                    type="button"
                    class="wg-ghost-btn"
                    @click="openScoreboard(exam)"
                  >
                    <Trophy :size="13" />
                    <span>成绩单</span>
                  </button>
                </div>
              </div>
            </div>
          </div>
        </section>
      </template>
    </main>

    <!-- 提交资料上传审核申请弹窗 -->
    <el-dialog v-model="uploadReqVisible" title="提交共享知识库原件上传申请" width="500px">
      <el-form label-position="top">
        <el-form-item label="目标共享知识库 *">
          <el-select v-model="uploadReqKbId" style="width: 100%" placeholder="选择允许协作的共享知识库">
            <el-option
              v-for="item in editableSharedKbs"
              :key="item.kbId"
              :label="`${item.kbName}（${SHARE_PERM_LABELS[item.permission]}）`"
              :value="item.kbId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="选择待审核原件（PDF / Office / MD / 图片，≤ 50MB）*">
          <input
            ref="uploadReqInputRef"
            type="file"
            style="display: none"
            accept=".pdf,.doc,.docx,.txt,.md,.rtf,.xls,.xlsx,.csv,.ppt,.pptx,.png,.jpg,.jpeg,.webp"
            @change="onUploadReqFilePick"
          />
          <div class="wg-upload-pick-row">
            <el-button size="small" @click="uploadReqInputRef?.click()">
              <Upload :size="13" style="margin-right: 4px" />
              选择文件
            </el-button>
            <span class="wg-upload-pick-name">
              {{ uploadReqFile ? `${uploadReqFile.name} (${formatFileSize(uploadReqFile.size)})` : '尚未选择文件' }}
            </span>
          </div>
        </el-form-item>
        <el-form-item label="申请说明（推荐填写，便于管理员审核）">
          <el-input
            v-model="uploadReqReason"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="说明资料来源、涵盖章节或质量核验要点..."
          />
        </el-form-item>
        <el-checkbox v-model="uploadReqAutoStage2">
          审批通过后自动规划阶段 2 知识目录深化
        </el-checkbox>
      </el-form>
      <template #footer>
        <el-button @click="uploadReqVisible = false">取消</el-button>
        <el-button type="primary" :loading="submittingUploadReq" @click="handleSubmitUploadRequest">
          提交审核（暂存不入库）
        </el-button>
      </template>
    </el-dialog>

    <!-- 待审原件在线预览与快速审批弹窗 -->
    <FileRequestPreviewDialog
      v-model:visible="previewDialogVisible"
      :request="previewTargetRequest"
      :is-dark="isDark"
      :submitting="Boolean(reviewingRequestId)"
      @approve="(req, comment) => handleApproveRequest(req, comment)"
      @reject="(req, comment) => handleRejectRequest(req, comment)"
    />

    <!-- 新建工作组弹窗 -->
    <el-dialog v-model="createVisible" title="创建学习工作组" width="460px">
      <el-form label-position="top">
        <el-form-item label="工作组名称 *">
          <el-input v-model="createForm.name" placeholder="如：408 计算机考研冲刺小组" maxlength="120" />
        </el-form-item>
        <el-form-item label="简介（可选）">
          <el-input
            v-model="createForm.description"
            type="textarea"
            :rows="3"
            placeholder="说明学习目标、共享资料范围或统考节奏..."
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="handleCreateGroup">确认创建</el-button>
      </template>
    </el-dialog>

    <!-- 邀请码加入弹窗 -->
    <el-dialog v-model="joinVisible" title="通过邀请码加入工作组" width="420px">
      <el-form label-position="top">
        <el-form-item label="8 位工作组邀请码">
          <el-input v-model="joinCode" placeholder="输入组长分享的邀请码，如 A8K2M9PQ" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="joinVisible = false">取消</el-button>
        <el-button type="primary" :loading="joining" @click="handleJoinByCode">立即加入</el-button>
      </template>
    </el-dialog>

    <!-- 邀请成员弹窗 -->
    <el-dialog v-model="inviteVisible" title="邀请成员加入工作组" width="440px">
      <el-form label-position="top">
        <el-form-item label="用户名或邮箱 *">
          <el-input v-model="inviteForm.account" placeholder="输入对方已注册的用户名或邮箱" />
        </el-form-item>
        <el-form-item label="分配初始角色">
          <el-select v-model="inviteForm.role" style="width: 100%">
            <el-option v-if="isOwner" label="管理员 (ADMIN) — 可管成员与发统考" value="ADMIN" />
            <el-option label="协作者 (EDITOR) — 可协同编辑共享知识库" value="EDITOR" />
            <el-option label="只读成员 (VIEWER) — 仅阅读/RAG/导出/参加统考" value="VIEWER" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="inviteVisible = false">取消</el-button>
        <el-button type="primary" :loading="inviting" @click="handleAddMember">确认添加</el-button>
      </template>
    </el-dialog>

    <!-- 共享知识库弹窗 -->
    <el-dialog v-model="shareVisible" title="将我的知识库共享至工作组" width="460px">
      <el-form label-position="top">
        <el-form-item label="选择自有知识库 *">
          <el-select v-model="shareForm.kbId" placeholder="选择要共享的知识库" style="width: 100%">
            <el-option v-for="kb in ownedKbs" :key="kb.id" :label="kb.name" :value="kb.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="授予工作组权限上限">
          <el-select v-model="shareForm.permission" style="width: 100%">
            <el-option label="READ — 组员仅可阅读、RAG 问答与导出" value="READ" />
            <el-option label="EDIT — 协作者及以上可上传资料、编辑节点与文档" value="EDIT" />
            <el-option label="MANAGE — 管理员及以上可管理知识库与删除原件" value="MANAGE" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="shareVisible = false">取消</el-button>
        <el-button type="primary" :loading="sharing" @click="handleShareKb">确认共享</el-button>
      </template>
    </el-dialog>

    <!-- 发布工作组统考弹窗 -->
    <el-dialog v-model="publishExamVisible" title="发布工作组限时统考" width="480px">
      <el-form label-position="top">
        <el-form-item label="选择已审核发布的试卷 *">
          <el-select v-model="publishExamForm.paperId" placeholder="请先在智能组卷页审核发布试卷" style="width: 100%">
            <el-option
              v-for="p in myPublishedPapers"
              :key="p.id"
              :label="`${p.title}（${p.questionCount}题 / ${p.totalScore}分）`"
              :value="p.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="答案公开策略（防泄露控制）">
          <el-select v-model="publishExamForm.answerReleasePolicy" style="width: 100%">
            <el-option label="截止后统一公开答案与解析（推荐防泄露）" value="AFTER_DEADLINE" />
            <el-option label="交卷后立即查看答案与批改报告" value="IMMEDIATE_AFTER_SUBMIT" />
          </el-select>
        </el-form-item>
        <el-form-item label="最晚截止时间（选 AFTER_DEADLINE 时必填）">
          <el-date-picker
            v-model="publishExamForm.deadlineAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="选择截止时间"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="publishExamVisible = false">取消</el-button>
        <el-button type="primary" :loading="publishingExam" @click="handlePublishGroupExam">
          确认发布统考
        </el-button>
      </template>
    </el-dialog>

    <!-- 编辑工作组信息弹窗 -->
    <el-dialog v-model="editGroupVisible" title="编辑工作组信息" width="460px">
      <el-form label-position="top">
        <el-form-item label="工作组名称" required>
          <el-input v-model="editGroupForm.name" maxlength="120" show-word-limit />
        </el-form-item>
        <el-form-item label="工作组简介">
          <el-input
            v-model="editGroupForm.description"
            type="textarea"
            :rows="3"
            maxlength="1000"
            show-word-limit
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editGroupVisible = false">取消</el-button>
        <el-button type="primary" :loading="updatingGroup" @click="handleUpdateGroup">保存修改</el-button>
      </template>
    </el-dialog>

    <!-- 组内统考成绩单弹窗 -->
    <el-dialog v-model="scoreboardVisible" :title="`统考成绩单 · ${scoreboardTitle}`" width="680px">
      <el-table :data="scoreboardRows" v-loading="scoreboardLoading" max-height="55vh" style="width: 100%">
        <el-table-column label="成员" min-width="150">
          <template #default="{ row }">
            <strong>{{ row.nickname }}</strong>
            <small style="margin-left: 6px; color: var(--color-text-muted)">@{{ row.username }}</small>
          </template>
        </el-table-column>
        <el-table-column label="角色" width="95">
          <template #default="{ row }">
            <span class="wg-role-chip" :class="`role-${row.role.toLowerCase()}`">{{ row.role }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="
                row.status === 'GRADED'
                  ? 'success'
                  : row.status === 'IN_PROGRESS'
                    ? 'warning'
                    : 'info'
              "
            >
              {{
                row.status === 'GRADED'
                  ? '已批改'
                  : row.status === 'SUBMITTED'
                    ? '待批改'
                    : row.status === 'IN_PROGRESS'
                      ? '作答中'
                      : '未作答'
              }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="得分" width="115">
          <template #default="{ row }">
            <strong>{{ row.score !== null ? `${row.score} / ${row.maxScore}` : '--' }}</strong>
          </template>
        </el-table-column>
        <el-table-column label="复核" width="110" align="right">
          <template #default="{ row }">
            <el-button
              v-if="row.attemptId && row.status !== 'IN_PROGRESS'"
              link
              type="primary"
              size="small"
              @click="
                scoreboardVisible = false;
                router.push(`/exams/attempts/${row.attemptId}/report`)
              "
            >
              批改/调分
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<style scoped src="@/styles/pages/workgroup.css"></style>
