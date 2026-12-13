package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.WorkgroupDtos;
import com.smlos.core.entity.ExamAttempt;
import com.smlos.core.entity.ExamPaper;
import com.smlos.core.entity.KbFileChangeRequest;
import com.smlos.core.entity.KbNode;
import com.smlos.core.entity.KbSourceFile;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.SysUser;
import com.smlos.core.entity.Workgroup;
import com.smlos.core.entity.WorkgroupKbShare;
import com.smlos.core.entity.WorkgroupMember;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.mapper.KbFileChangeRequestMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.mapper.WorkgroupKbShareMapper;
import com.smlos.core.mapper.WorkgroupMapper;
import com.smlos.core.mapper.WorkgroupMemberMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 工作组协作空间、成员 RBAC 角色授权、知识库共享与组内统考管理服务（TASK-017 / REQ-002~004）。
 */
@Service
public class WorkgroupService {

    private static final String INVITE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> ASSIGNABLE_ROLES = Set.of("ADMIN", "EDITOR", "VIEWER");
    private static final Set<String> VALID_SHARE_PERMS = Set.of("READ", "EDIT", "MANAGE");
    private static final Set<String> VALID_RELEASE_POLICIES = Set.of("IMMEDIATE_AFTER_SUBMIT", "AFTER_DEADLINE", "MANUAL");

    private final WorkgroupMapper workgroupMapper;
    private final WorkgroupMemberMapper memberMapper;
    private final WorkgroupKbShareMapper shareMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbSourceFileMapper sourceFileMapper;
    private final KbNodeMapper kbNodeMapper;
    private final SysUserMapper sysUserMapper;
    private final ExamPaperMapper examPaperMapper;
    private final ExamAttemptMapper examAttemptMapper;
    private KbFileChangeRequestMapper fileChangeRequestMapper;

    public WorkgroupService(
            WorkgroupMapper workgroupMapper,
            WorkgroupMemberMapper memberMapper,
            WorkgroupKbShareMapper shareMapper,
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbSourceFileMapper sourceFileMapper,
            KbNodeMapper kbNodeMapper,
            SysUserMapper sysUserMapper,
            ExamPaperMapper examPaperMapper,
            ExamAttemptMapper examAttemptMapper
    ) {
        this.workgroupMapper = workgroupMapper;
        this.memberMapper = memberMapper;
        this.shareMapper = shareMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.sourceFileMapper = sourceFileMapper;
        this.kbNodeMapper = kbNodeMapper;
        this.sysUserMapper = sysUserMapper;
        this.examPaperMapper = examPaperMapper;
        this.examAttemptMapper = examAttemptMapper;
    }

    @Autowired(required = false)
    public void setFileChangeRequestMapper(KbFileChangeRequestMapper fileChangeRequestMapper) {
        this.fileChangeRequestMapper = fileChangeRequestMapper;
    }

    public List<WorkgroupDtos.WorkgroupSummaryDto> listMyWorkgroups(AuthenticatedUser currentUser) {
        List<WorkgroupMember> myMemberships = memberMapper.selectList(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getUserId, currentUser.userId())
                        .orderByDesc(WorkgroupMember::getJoinedAt)
        );
        if (myMemberships.isEmpty()) {
            return List.of();
        }
        Map<Long, String> myRoleMap = new HashMap<>();
        for (WorkgroupMember m : myMemberships) {
            myRoleMap.put(m.getGroupId(), m.getRole());
        }
        List<Workgroup> groups = workgroupMapper.selectByIds(myRoleMap.keySet());
        if (groups.isEmpty()) {
            return List.of();
        }
        groups.sort(Comparator.comparing(Workgroup::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        Map<Long, SysUser> owners = loadUserMap(groups.stream().map(Workgroup::getOwnerUserId).collect(Collectors.toSet()));
        return groups.stream()
                .map(g -> buildSummary(g, myRoleMap.getOrDefault(g.getId(), "VIEWER"), owners))
                .toList();
    }

    @Transactional
    public WorkgroupDtos.WorkgroupSummaryDto createWorkgroup(
            AuthenticatedUser currentUser,
            WorkgroupDtos.CreateWorkgroupRequest request
    ) {
        Workgroup group = new Workgroup();
        group.setName(request.name().trim());
        group.setDescription(trimToNull(request.description()));
        group.setOwnerUserId(currentUser.userId());
        group.setInviteCode(generateUniqueInviteCode());
        workgroupMapper.insert(group);

        WorkgroupMember ownerMember = new WorkgroupMember();
        ownerMember.setGroupId(group.getId());
        ownerMember.setUserId(currentUser.userId());
        ownerMember.setRole("OWNER");
        ownerMember.setJoinedAt(LocalDateTime.now());
        ownerMember.setUpdatedAt(LocalDateTime.now());
        memberMapper.insert(ownerMember);

        Workgroup saved = workgroupMapper.selectById(group.getId());
        Map<Long, SysUser> owners = loadUserMap(Set.of(currentUser.userId()));
        return buildSummary(saved, "OWNER", owners);
    }

    public WorkgroupDtos.WorkgroupDetailDto getWorkgroupDetail(AuthenticatedUser currentUser, Long groupId) {
        Workgroup group = requireActiveGroup(groupId);
        WorkgroupMember myMember = requireMembership(currentUser.userId(), groupId);

        List<WorkgroupMember> members = memberMapper.selectList(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .orderByAsc(WorkgroupMember::getJoinedAt)
        );
        List<WorkgroupKbShare> shares = shareMapper.selectList(
                new LambdaQueryWrapper<WorkgroupKbShare>()
                        .eq(WorkgroupKbShare::getGroupId, groupId)
                        .orderByDesc(WorkgroupKbShare::getCreatedAt)
        );
        List<ExamPaper> groupPapers = examPaperMapper.selectList(
                new LambdaQueryWrapper<ExamPaper>()
                        .eq(ExamPaper::getExamScope, "GROUP")
                        .eq(ExamPaper::getTargetGroupId, groupId)
                        .eq(ExamPaper::getStatus, "PUBLISHED")
                        .orderByDesc(ExamPaper::getUpdatedAt)
        );

        Set<Long> userIds = new HashSet<>();
        userIds.add(group.getOwnerUserId());
        members.forEach(m -> userIds.add(m.getUserId()));
        groupPapers.forEach(p -> userIds.add(p.getUserId()));

        Map<Long, KnowledgeBase> kbMap = new HashMap<>();
        Set<Long> kbIds = new HashSet<>();
        shares.forEach(s -> kbIds.add(s.getKbId()));
        groupPapers.forEach(p -> kbIds.add(p.getKbId()));
        if (!kbIds.isEmpty()) {
            for (KnowledgeBase kb : knowledgeBaseMapper.selectByIds(kbIds)) {
                kbMap.put(kb.getId(), kb);
                userIds.add(kb.getOwnerUserId());
            }
        }
        Map<Long, SysUser> userMap = loadUserMap(userIds);

        List<WorkgroupDtos.WorkgroupMemberDto> memberDtos = members.stream()
                .sorted(Comparator.comparingInt((WorkgroupMember m) -> roleSortRank(m.getRole()))
                        .thenComparing(WorkgroupMember::getJoinedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(m -> {
                    SysUser u = userMap.get(m.getUserId());
                    return new WorkgroupDtos.WorkgroupMemberDto(
                            String.valueOf(m.getId()),
                            String.valueOf(m.getUserId()),
                            u != null ? u.getUsername() : "user-" + m.getUserId(),
                            u != null ? displayName(u) : "成员",
                            u != null ? u.getEmail() : null,
                            m.getRole(),
                            m.getJoinedAt()
                    );
                })
                .toList();

        List<WorkgroupDtos.SharedKbItemDto> shareDtos = new ArrayList<>();
        for (WorkgroupKbShare s : shares) {
            KnowledgeBase kb = kbMap.get(s.getKbId());
            if (kb == null) continue;
            SysUser owner = userMap.get(kb.getOwnerUserId());
            Long fCnt = sourceFileMapper.selectCount(new LambdaQueryWrapper<KbSourceFile>().eq(KbSourceFile::getKbId, kb.getId()));
            Long nCnt = kbNodeMapper.selectCount(new LambdaQueryWrapper<KbNode>().eq(KbNode::getKbId, kb.getId()));
            shareDtos.add(new WorkgroupDtos.SharedKbItemDto(
                    String.valueOf(s.getId()),
                    String.valueOf(kb.getId()),
                    kb.getName(),
                    kb.getCategory(),
                    String.valueOf(kb.getOwnerUserId()),
                    owner != null ? displayName(owner) : "所有者",
                    s.getPermission(),
                    fCnt != null ? fCnt.intValue() : 0,
                    nCnt != null ? nCnt.intValue() : 0,
                    s.getCreatedAt()
            ));
        }

        List<WorkgroupDtos.GroupExamItemDto> examDtos = buildGroupExamItems(currentUser, groupPapers, kbMap, userMap);
        WorkgroupDtos.WorkgroupSummaryDto summary = buildSummary(group, myMember.getRole(), userMap);
        return new WorkgroupDtos.WorkgroupDetailDto(summary, memberDtos, shareDtos, examDtos);
    }

    @Transactional
    public WorkgroupDtos.WorkgroupSummaryDto updateWorkgroup(
            AuthenticatedUser currentUser,
            Long groupId,
            WorkgroupDtos.UpdateWorkgroupRequest request
    ) {
        Workgroup group = requireActiveGroup(groupId);
        WorkgroupMember myMember = requireAdminOrOwner(currentUser.userId(), groupId);
        group.setName(request.name().trim());
        group.setDescription(trimToNull(request.description()));
        workgroupMapper.updateById(group);

        Workgroup saved = workgroupMapper.selectById(groupId);
        return buildSummary(saved, myMember.getRole(), loadUserMap(Set.of(saved.getOwnerUserId())));
    }

    @Transactional
    public String refreshInviteCode(AuthenticatedUser currentUser, Long groupId) {
        Workgroup group = requireActiveGroup(groupId);
        requireAdminOrOwner(currentUser.userId(), groupId);
        String nextCode = generateUniqueInviteCode();
        group.setInviteCode(nextCode);
        workgroupMapper.updateById(group);
        return nextCode;
    }

    @Transactional
    public WorkgroupDtos.WorkgroupSummaryDto joinByInviteCode(
            AuthenticatedUser currentUser,
            WorkgroupDtos.JoinByCodeRequest request
    ) {
        String code = request.inviteCode().trim().toUpperCase(Locale.ROOT);
        Workgroup group = workgroupMapper.selectOne(
                new LambdaQueryWrapper<Workgroup>().eq(Workgroup::getInviteCode, code).last("LIMIT 1")
        );
        if (group == null) {
            throw BusinessException.notFound(40460, "邀请码无效或对应工作组已解散");
        }
        WorkgroupMember existing = memberMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, group.getId())
                        .eq(WorkgroupMember::getUserId, currentUser.userId())
        );
        if (existing != null) {
            return buildSummary(group, existing.getRole(), loadUserMap(Set.of(group.getOwnerUserId())));
        }

        WorkgroupMember member = new WorkgroupMember();
        member.setGroupId(group.getId());
        member.setUserId(currentUser.userId());
        member.setRole("VIEWER");
        member.setJoinedAt(LocalDateTime.now());
        member.setUpdatedAt(LocalDateTime.now());
        memberMapper.insert(member);
        return buildSummary(group, "VIEWER", loadUserMap(Set.of(group.getOwnerUserId())));
    }

    @Transactional
    public WorkgroupDtos.WorkgroupMemberDto addMember(
            AuthenticatedUser currentUser,
            Long groupId,
            WorkgroupDtos.AddMemberRequest request
    ) {
        requireActiveGroup(groupId);
        WorkgroupMember operator = requireAdminOrOwner(currentUser.userId(), groupId);

        String targetRole = normalizeAssignableRole(request.role(), "VIEWER");
        if ("ADMIN".equals(targetRole) && !"OWNER".equalsIgnoreCase(operator.getRole())) {
            throw BusinessException.forbidden(40361, "仅工作组组长（OWNER）可直接任命管理员（ADMIN）");
        }

        String acc = request.account().trim();
        SysUser targetUser = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>()
                        .and(w -> w.eq(SysUser::getUsername, acc).or().eq(SysUser::getEmail, acc))
                        .eq(SysUser::getStatus, 1)
                        .last("LIMIT 1")
        );
        if (targetUser == null) {
            throw BusinessException.notFound(40461, "未找到该用户名或邮箱对应的有效账号：" + acc);
        }

        WorkgroupMember existing = memberMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .eq(WorkgroupMember::getUserId, targetUser.getId())
        );
        if (existing != null) {
            throw BusinessException.conflict(40960, "该用户已是工作组成员");
        }

        WorkgroupMember created = new WorkgroupMember();
        created.setGroupId(groupId);
        created.setUserId(targetUser.getId());
        created.setRole(targetRole);
        created.setJoinedAt(LocalDateTime.now());
        created.setUpdatedAt(LocalDateTime.now());
        memberMapper.insert(created);

        return new WorkgroupDtos.WorkgroupMemberDto(
                String.valueOf(created.getId()),
                String.valueOf(targetUser.getId()),
                targetUser.getUsername(),
                displayName(targetUser),
                targetUser.getEmail(),
                created.getRole(),
                created.getJoinedAt()
        );
    }

    @Transactional
    public WorkgroupDtos.WorkgroupMemberDto updateMemberRole(
            AuthenticatedUser currentUser,
            Long groupId,
            Long targetUserId,
            WorkgroupDtos.UpdateMemberRoleRequest request
    ) {
        requireActiveGroup(groupId);
        WorkgroupMember operator = requireAdminOrOwner(currentUser.userId(), groupId);
        WorkgroupMember target = memberMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .eq(WorkgroupMember::getUserId, targetUserId)
        );
        if (target == null) {
            throw BusinessException.notFound(40462, "该成员不在当前工作组中");
        }
        if ("OWNER".equalsIgnoreCase(target.getRole())) {
            throw BusinessException.badRequest(40065, "不能直接修改组长角色，请使用「转让组长所有权」功能");
        }

        String nextRole = normalizeAssignableRole(request.role(), null);
        if (nextRole == null) {
            throw BusinessException.badRequest(40066, "无效角色，仅支持 ADMIN / EDITOR / VIEWER");
        }
        if (!"OWNER".equalsIgnoreCase(operator.getRole())) {
            if ("ADMIN".equalsIgnoreCase(target.getRole()) || "ADMIN".equals(nextRole)) {
                throw BusinessException.forbidden(40361, "仅组长（OWNER）可任命或撤销管理员角色");
            }
        }

        target.setRole(nextRole);
        target.setUpdatedAt(LocalDateTime.now());
        memberMapper.updateById(target);

        SysUser u = sysUserMapper.selectById(targetUserId);
        return new WorkgroupDtos.WorkgroupMemberDto(
                String.valueOf(target.getId()),
                String.valueOf(target.getUserId()),
                u != null ? u.getUsername() : "user-" + targetUserId,
                u != null ? displayName(u) : "成员",
                u != null ? u.getEmail() : null,
                target.getRole(),
                target.getJoinedAt()
        );
    }

    @Transactional
    public void removeOrLeaveMember(AuthenticatedUser currentUser, Long groupId, Long targetUserId) {
        requireActiveGroup(groupId);
        WorkgroupMember operator = requireMembership(currentUser.userId(), groupId);
        WorkgroupMember target = memberMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .eq(WorkgroupMember::getUserId, targetUserId)
        );
        if (target == null) {
            throw BusinessException.notFound(40462, "成员不存在");
        }

        boolean isSelf = Objects.equals(currentUser.userId(), targetUserId);
        if ("OWNER".equalsIgnoreCase(target.getRole())) {
            throw BusinessException.conflict(40961, "组长不可直接退出或被移除，请先转让组长所有权或解散工作组");
        }

        if (!isSelf) {
            if (!"OWNER".equalsIgnoreCase(operator.getRole()) && !"ADMIN".equalsIgnoreCase(operator.getRole())) {
                throw BusinessException.forbidden(40362, "仅组长或管理员可移除成员");
            }
            if ("ADMIN".equalsIgnoreCase(operator.getRole()) && "ADMIN".equalsIgnoreCase(target.getRole())) {
                throw BusinessException.forbidden(40362, "管理员不能移除其他管理员，需由组长操作");
            }
        }

        memberMapper.deleteById(target.getId());

        // P0-3: 成员主动退组或被移出时，自动收回该成员共享给当前工作组的私有知识库，防止失去控制权
        List<WorkgroupKbShare> groupShares = shareMapper.selectList(
                new LambdaQueryWrapper<WorkgroupKbShare>().eq(WorkgroupKbShare::getGroupId, groupId)
        );
        if (!groupShares.isEmpty()) {
            Set<Long> sharedKbIds = groupShares.stream().map(WorkgroupKbShare::getKbId).collect(Collectors.toSet());
            Map<Long, KnowledgeBase> kbById = new HashMap<>();
            for (KnowledgeBase kb : knowledgeBaseMapper.selectByIds(sharedKbIds)) {
                kbById.put(kb.getId(), kb);
            }
            for (WorkgroupKbShare share : groupShares) {
                KnowledgeBase kb = kbById.get(share.getKbId());
                if (kb != null && Objects.equals(kb.getOwnerUserId(), targetUserId)) {
                    shareMapper.deleteById(share.getId());
                    recomputeKbSharedGroupCount(kb.getId());
                }
            }
        }
    }

    @Transactional
    public void transferOwnership(
            AuthenticatedUser currentUser,
            Long groupId,
            WorkgroupDtos.TransferOwnershipRequest request
    ) {
        Workgroup group = requireActiveGroup(groupId);
        if (!Objects.equals(group.getOwnerUserId(), currentUser.userId())) {
            throw BusinessException.forbidden(40363, "仅当前组长（OWNER）可转让工作组所有权");
        }
        Long targetUserId = request.targetUserId();
        if (Objects.equals(targetUserId, currentUser.userId())) {
            throw BusinessException.badRequest(40067, "目标用户已是当前组长");
        }
        WorkgroupMember oldOwner = requireMembership(currentUser.userId(), groupId);
        WorkgroupMember newOwner = memberMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .eq(WorkgroupMember::getUserId, targetUserId)
        );
        if (newOwner == null) {
            throw BusinessException.notFound(40462, "目标用户必须是当前工作组成员");
        }

        oldOwner.setRole("ADMIN");
        oldOwner.setUpdatedAt(LocalDateTime.now());
        memberMapper.updateById(oldOwner);

        newOwner.setRole("OWNER");
        newOwner.setUpdatedAt(LocalDateTime.now());
        memberMapper.updateById(newOwner);

        group.setOwnerUserId(targetUserId);
        workgroupMapper.updateById(group);
    }

    @Transactional
    public void dissolveWorkgroup(AuthenticatedUser currentUser, Long groupId) {
        Workgroup group = requireActiveGroup(groupId);
        if (!Objects.equals(group.getOwnerUserId(), currentUser.userId())) {
            throw BusinessException.forbidden(40364, "仅工作组组长（OWNER）可解散工作组");
        }

        List<WorkgroupKbShare> shares = shareMapper.selectList(
                new LambdaQueryWrapper<WorkgroupKbShare>().eq(WorkgroupKbShare::getGroupId, groupId)
        );
        Set<Long> affectedKbIds = shares.stream().map(WorkgroupKbShare::getKbId).collect(Collectors.toSet());
        shareMapper.delete(new LambdaQueryWrapper<WorkgroupKbShare>().eq(WorkgroupKbShare::getGroupId, groupId));
        memberMapper.delete(new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getGroupId, groupId));
        workgroupMapper.deleteById(groupId);

        for (Long kbId : affectedKbIds) {
            recomputeKbSharedGroupCount(kbId);
        }
    }

    @Transactional
    public WorkgroupDtos.SharedKbItemDto shareKnowledgeBase(
            AuthenticatedUser currentUser,
            Long groupId,
            WorkgroupDtos.ShareKbRequest request
    ) {
        requireActiveGroup(groupId);
        requireMembership(currentUser.userId(), groupId);

        KnowledgeBase kb = knowledgeBaseMapper.selectById(request.kbId());
        if (kb == null) {
            throw BusinessException.notFound(40420, "知识库不存在");
        }
        if (!Objects.equals(kb.getOwnerUserId(), currentUser.userId())) {
            throw BusinessException.forbidden(40365, "仅知识库所有者可将知识库共享至工作组");
        }

        String perm = normalizeSharePerm(request.permission());
        WorkgroupKbShare existing = shareMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupKbShare>()
                        .eq(WorkgroupKbShare::getGroupId, groupId)
                        .eq(WorkgroupKbShare::getKbId, kb.getId())
        );
        if (existing != null) {
            existing.setPermission(perm);
            existing.setUpdatedAt(LocalDateTime.now());
            shareMapper.updateById(existing);
        } else {
            existing = new WorkgroupKbShare();
            existing.setGroupId(groupId);
            existing.setKbId(kb.getId());
            existing.setPermission(perm);
            existing.setSharedByUserId(currentUser.userId());
            existing.setCreatedAt(LocalDateTime.now());
            existing.setUpdatedAt(LocalDateTime.now());
            shareMapper.insert(existing);
        }

        recomputeKbSharedGroupCount(kb.getId());
        SysUser owner = sysUserMapper.selectById(kb.getOwnerUserId());
        Long fCnt = sourceFileMapper.selectCount(new LambdaQueryWrapper<KbSourceFile>().eq(KbSourceFile::getKbId, kb.getId()));
        Long nCnt = kbNodeMapper.selectCount(new LambdaQueryWrapper<KbNode>().eq(KbNode::getKbId, kb.getId()));
        return new WorkgroupDtos.SharedKbItemDto(
                String.valueOf(existing.getId()),
                String.valueOf(kb.getId()),
                kb.getName(),
                kb.getCategory(),
                String.valueOf(kb.getOwnerUserId()),
                owner != null ? displayName(owner) : currentUser.username(),
                existing.getPermission(),
                fCnt != null ? fCnt.intValue() : 0,
                nCnt != null ? nCnt.intValue() : 0,
                existing.getCreatedAt()
        );
    }

    @Transactional
    public void revokeKnowledgeBaseShare(AuthenticatedUser currentUser, Long groupId, Long kbId) {
        requireActiveGroup(groupId);
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        boolean isKbOwner = kb != null && Objects.equals(kb.getOwnerUserId(), currentUser.userId());
        // P0-3: 允许知识库所有者在任何情况下（包括历史遗留已退组场景）直接撤销自己的共享授权
        if (!isKbOwner) {
            WorkgroupMember member = requireMembership(currentUser.userId(), groupId);
            boolean isGroupManager = "OWNER".equalsIgnoreCase(member.getRole()) || "ADMIN".equalsIgnoreCase(member.getRole());
            if (!isGroupManager) {
                throw BusinessException.forbidden(40366, "仅知识库所有者或工作组管理员可取消共享");
            }
        }
        shareMapper.delete(
                new LambdaQueryWrapper<WorkgroupKbShare>()
                        .eq(WorkgroupKbShare::getGroupId, groupId)
                        .eq(WorkgroupKbShare::getKbId, kbId)
        );
        recomputeKbSharedGroupCount(kbId);
    }

    @Transactional
    public WorkgroupDtos.GroupExamItemDto publishGroupExam(
            AuthenticatedUser currentUser,
            Long groupId,
            Long paperId,
            WorkgroupDtos.PublishGroupExamRequest request
    ) {
        requireActiveGroup(groupId);
        requireAdminOrOwner(currentUser.userId(), groupId);

        ExamPaper paper = examPaperMapper.selectById(paperId);
        if (paper == null) {
            throw BusinessException.notFound(40440, "试卷不存在");
        }
        if (!Objects.equals(paper.getUserId(), currentUser.userId())) {
            throw BusinessException.forbidden(40367, "仅可将自己创建的试卷发布为工作组统考");
        }
        if (!"PUBLISHED".equalsIgnoreCase(paper.getStatus())) {
            throw BusinessException.badRequest(40068, "请先在考前预览页审核并发布该试卷后再推送至工作组");
        }
        if ("GROUP".equalsIgnoreCase(paper.getExamScope())
                && paper.getTargetGroupId() != null
                && !Objects.equals(paper.getTargetGroupId(), groupId)) {
            throw BusinessException.conflict(40963, "该试卷已发布至其他工作组，请重新生成试卷后再发布");
        }

        String policy = request != null && request.answerReleasePolicy() != null && !request.answerReleasePolicy().isBlank()
                ? request.answerReleasePolicy().trim().toUpperCase(Locale.ROOT)
                : "IMMEDIATE_AFTER_SUBMIT";
        if (!VALID_RELEASE_POLICIES.contains(policy)) {
            throw BusinessException.badRequest(40069, "无效的答案公开策略：" + policy);
        }

        paper.setExamScope("GROUP");
        paper.setTargetGroupId(groupId);
        paper.setAnswerReleasePolicy(policy);
        if (request != null && request.openAt() != null) {
            paper.setOpenAt(request.openAt());
        }
        if (request != null && request.deadlineAt() != null) {
            paper.setDeadlineAt(request.deadlineAt());
        }
        if ("AFTER_DEADLINE".equals(policy) && paper.getDeadlineAt() == null) {
            throw BusinessException.badRequest(40070, "选择「截止后统一公开答案」策略时必须设置考试截止时间");
        }
        examPaperMapper.updateById(paper);

        KnowledgeBase kb = knowledgeBaseMapper.selectById(paper.getKbId());
        Map<Long, KnowledgeBase> kbMap = kb != null ? Map.of(kb.getId(), kb) : Collections.emptyMap();
        Map<Long, SysUser> userMap = loadUserMap(Set.of(paper.getUserId()));
        return buildGroupExamItems(currentUser, List.of(paper), kbMap, userMap).get(0);
    }

    public List<WorkgroupDtos.GroupExamScoreboardRowDto> getGroupExamScoreboard(
            AuthenticatedUser currentUser,
            Long groupId,
            Long paperId
    ) {
        requireActiveGroup(groupId);
        requireAdminOrOwner(currentUser.userId(), groupId);

        ExamPaper paper = examPaperMapper.selectById(paperId);
        if (paper == null || !"GROUP".equalsIgnoreCase(paper.getExamScope()) || !Objects.equals(groupId, paper.getTargetGroupId())) {
            throw BusinessException.notFound(40440, "该工作组下未找到此统考试卷");
        }

        List<WorkgroupMember> members = memberMapper.selectList(
                new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getGroupId, groupId)
        );
        List<ExamAttempt> attempts = examAttemptMapper.selectList(
                new LambdaQueryWrapper<ExamAttempt>()
                        .eq(ExamAttempt::getPaperId, paperId)
                        .orderByDesc(ExamAttempt::getUpdatedAt)
        );
        Map<Long, ExamAttempt> latestByUser = new HashMap<>();
        for (ExamAttempt a : attempts) {
            latestByUser.putIfAbsent(a.getUserId(), a);
        }
        Map<Long, SysUser> userMap = loadUserMap(members.stream().map(WorkgroupMember::getUserId).collect(Collectors.toSet()));

        List<WorkgroupDtos.GroupExamScoreboardRowDto> rows = new ArrayList<>();
        for (WorkgroupMember m : members) {
            SysUser u = userMap.get(m.getUserId());
            ExamAttempt att = latestByUser.get(m.getUserId());
            rows.add(new WorkgroupDtos.GroupExamScoreboardRowDto(
                    String.valueOf(m.getUserId()),
                    u != null ? u.getUsername() : "user-" + m.getUserId(),
                    u != null ? displayName(u) : "成员",
                    m.getRole(),
                    att != null ? String.valueOf(att.getId()) : null,
                    att != null ? att.getStatus() : "NOT_STARTED",
                    att != null && att.getTotalScore() != null ? att.getTotalScore().doubleValue() : null,
                    att != null && att.getMaxScore() != null
                            ? att.getMaxScore().doubleValue()
                            : (paper.getTotalScore() != null ? paper.getTotalScore().doubleValue() : 100.0),
                    att != null ? att.getSubmittedAt() : null
            ));
        }
        rows.sort(Comparator.comparing(
                WorkgroupDtos.GroupExamScoreboardRowDto::score,
                Comparator.nullsLast(Comparator.reverseOrder())
        ));
        return rows;
    }

    // ==================== Helpers ====================

    private List<WorkgroupDtos.GroupExamItemDto> buildGroupExamItems(
            AuthenticatedUser currentUser,
            List<ExamPaper> papers,
            Map<Long, KnowledgeBase> kbMap,
            Map<Long, SysUser> userMap
    ) {
        if (papers.isEmpty()) return List.of();
        Set<Long> paperIds = papers.stream().map(ExamPaper::getId).collect(Collectors.toSet());
        List<ExamAttempt> attempts = examAttemptMapper.selectList(
                new LambdaQueryWrapper<ExamAttempt>()
                        .in(ExamAttempt::getPaperId, paperIds)
                        .orderByDesc(ExamAttempt::getUpdatedAt)
        );
        Map<Long, List<ExamAttempt>> attemptsByPaper = attempts.stream()
                .collect(Collectors.groupingBy(ExamAttempt::getPaperId));

        List<WorkgroupDtos.GroupExamItemDto> out = new ArrayList<>();
        for (ExamPaper p : papers) {
            List<ExamAttempt> pAttempts = attemptsByPaper.getOrDefault(p.getId(), List.of());
            List<ExamAttempt> submitted = pAttempts.stream()
                    .filter(a -> !ExamAttemptService.STATUS_IN_PROGRESS.equals(a.getStatus()))
                    .toList();
            Set<Long> submittedUsers = submitted.stream().map(ExamAttempt::getUserId).collect(Collectors.toSet());
            List<Double> gradedScores = submitted.stream()
                    .filter(a -> ExamAttemptService.STATUS_GRADED.equals(a.getStatus()) && a.getTotalScore() != null)
                    .map(a -> a.getTotalScore().doubleValue())
                    .toList();
            Double avgScore = gradedScores.isEmpty()
                    ? null
                    : Math.round(gradedScores.stream().mapToDouble(Double::doubleValue).average().orElse(0.0) * 10.0) / 10.0;

            ExamAttempt myLatest = pAttempts.stream()
                    .filter(a -> Objects.equals(a.getUserId(), currentUser.userId()))
                    .findFirst()
                    .orElse(null);

            KnowledgeBase kb = kbMap.get(p.getKbId());
            SysUser creator = userMap.get(p.getUserId());
            out.add(new WorkgroupDtos.GroupExamItemDto(
                    String.valueOf(p.getId()),
                    p.getTitle(),
                    String.valueOf(p.getKbId()),
                    kb != null ? kb.getName() : "关联知识库",
                    String.valueOf(p.getUserId()),
                    creator != null ? displayName(creator) : "出卷人",
                    p.getQuestionCount() != null ? p.getQuestionCount() : 0,
                    p.getTotalScore() != null ? p.getTotalScore().doubleValue() : 0.0,
                    p.getDurationMinutes() != null ? p.getDurationMinutes() : 60,
                    p.getAnswerReleasePolicy() != null ? p.getAnswerReleasePolicy() : "IMMEDIATE_AFTER_SUBMIT",
                    p.getOpenAt(),
                    p.getDeadlineAt(),
                    submittedUsers.size(),
                    avgScore,
                    myLatest != null ? String.valueOf(myLatest.getId()) : null,
                    myLatest != null ? myLatest.getStatus() : null,
                    myLatest != null && myLatest.getTotalScore() != null ? myLatest.getTotalScore().doubleValue() : null
            ));
        }
        return out;
    }

    private WorkgroupDtos.WorkgroupSummaryDto buildSummary(
            Workgroup group,
            String myRole,
            Map<Long, SysUser> owners
    ) {
        Long mCnt = memberMapper.selectCount(new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getGroupId, group.getId()));
        Long sCnt = shareMapper.selectCount(new LambdaQueryWrapper<WorkgroupKbShare>().eq(WorkgroupKbShare::getGroupId, group.getId()));
        Long eCnt = examPaperMapper.selectCount(
                new LambdaQueryWrapper<ExamPaper>()
                        .eq(ExamPaper::getExamScope, "GROUP")
                        .eq(ExamPaper::getTargetGroupId, group.getId())
                        .eq(ExamPaper::getStatus, "PUBLISHED")
        );
        Long pCnt = fileChangeRequestMapper != null
                ? fileChangeRequestMapper.selectCount(
                        new LambdaQueryWrapper<KbFileChangeRequest>()
                                .eq(KbFileChangeRequest::getGroupId, group.getId())
                                .eq(KbFileChangeRequest::getStatus, "PENDING")
                )
                : 0L;
        boolean canSeeCode = "OWNER".equalsIgnoreCase(myRole) || "ADMIN".equalsIgnoreCase(myRole);
        SysUser owner = owners.get(group.getOwnerUserId());
        return new WorkgroupDtos.WorkgroupSummaryDto(
                String.valueOf(group.getId()),
                group.getName(),
                group.getDescription(),
                String.valueOf(group.getOwnerUserId()),
                owner != null ? displayName(owner) : "组长",
                myRole,
                canSeeCode ? group.getInviteCode() : null,
                mCnt != null ? mCnt.intValue() : 0,
                sCnt != null ? sCnt.intValue() : 0,
                eCnt != null ? eCnt.intValue() : 0,
                pCnt != null ? pCnt.intValue() : 0,
                group.getCreatedAt(),
                group.getUpdatedAt()
        );
    }

    private void recomputeKbSharedGroupCount(Long kbId) {
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) return;
        Long cnt = shareMapper.selectCount(new LambdaQueryWrapper<WorkgroupKbShare>().eq(WorkgroupKbShare::getKbId, kbId));
        kb.setSharedGroupCount(cnt != null ? cnt.intValue() : 0);
        knowledgeBaseMapper.updateById(kb);
    }

    private Workgroup requireActiveGroup(Long groupId) {
        Workgroup group = workgroupMapper.selectById(groupId);
        if (group == null) {
            throw BusinessException.notFound(40460, "工作组不存在或已解散");
        }
        return group;
    }

    private WorkgroupMember requireMembership(Long userId, Long groupId) {
        WorkgroupMember member = memberMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .eq(WorkgroupMember::getUserId, userId)
        );
        if (member == null) {
            throw BusinessException.forbidden(40360, "您不是该工作组成员，无权访问");
        }
        return member;
    }

    private WorkgroupMember requireAdminOrOwner(Long userId, Long groupId) {
        WorkgroupMember member = requireMembership(userId, groupId);
        if (!"OWNER".equalsIgnoreCase(member.getRole()) && !"ADMIN".equalsIgnoreCase(member.getRole())) {
            throw BusinessException.forbidden(40361, "仅工作组组长（OWNER）或管理员（ADMIN）可执行该操作");
        }
        return member;
    }

    private Map<Long, SysUser> loadUserMap(Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) return Collections.emptyMap();
        List<SysUser> users = sysUserMapper.selectByIds(userIds);
        Map<Long, SysUser> map = new HashMap<>();
        for (SysUser u : users) {
            map.put(u.getId(), u);
        }
        return map;
    }

    private String generateUniqueInviteCode() {
        for (int attempt = 0; attempt < 10; attempt++) {
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 8; i++) {
                sb.append(INVITE_ALPHABET.charAt(RANDOM.nextInt(INVITE_ALPHABET.length())));
            }
            String candidate = sb.toString();
            Long exists = workgroupMapper.selectCount(
                    new LambdaQueryWrapper<Workgroup>().eq(Workgroup::getInviteCode, candidate)
            );
            if (exists == null || exists == 0L) {
                return candidate;
            }
        }
        return "WG" + Long.toHexString(System.nanoTime()).toUpperCase(Locale.ROOT).substring(0, 6);
    }

    private String normalizeAssignableRole(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return ASSIGNABLE_ROLES.contains(upper) ? upper : fallback;
    }

    private String normalizeSharePerm(String raw) {
        if (raw == null || raw.isBlank()) return "READ";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_SHARE_PERMS.contains(upper)) {
            throw BusinessException.badRequest(40066, "无效的共享权限级别，仅支持 READ / EDIT / MANAGE");
        }
        return upper;
    }

    private int roleSortRank(String role) {
        if ("OWNER".equalsIgnoreCase(role)) return 0;
        if ("ADMIN".equalsIgnoreCase(role)) return 1;
        if ("EDITOR".equalsIgnoreCase(role)) return 2;
        return 3;
    }

    private String displayName(SysUser u) {
        if (u.getNickname() != null && !u.getNickname().isBlank()) return u.getNickname();
        return u.getUsername();
    }

    private String trimToNull(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }
}
