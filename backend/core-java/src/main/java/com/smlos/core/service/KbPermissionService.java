package com.smlos.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.Workgroup;
import com.smlos.core.entity.WorkgroupKbShare;
import com.smlos.core.entity.WorkgroupMember;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.WorkgroupKbShareMapper;
import com.smlos.core.mapper.WorkgroupMapper;
import com.smlos.core.mapper.WorkgroupMemberMapper;
import com.smlos.core.security.AuthenticatedUser;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 统一知识库与工作组 RBAC 权限计算服务（TASK-017 / REQ-002 & REQ-003）。
 * 权限阶梯：OWNER(4) > MANAGE(3) > EDIT(2) > READ(1) > NONE(0)。
 */
@Service
public class KbPermissionService {

    public enum AccessLevel {
        NONE(0),
        READ(1),
        EDIT(2),
        MANAGE(3),
        OWNER(4);

        private final int rank;

        AccessLevel(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }

        public boolean atLeast(AccessLevel required) {
            return this.rank >= required.rank;
        }
    }

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final WorkgroupMapper workgroupMapper;
    private final WorkgroupMemberMapper workgroupMemberMapper;
    private final WorkgroupKbShareMapper workgroupKbShareMapper;

    public KbPermissionService(
            KnowledgeBaseMapper knowledgeBaseMapper,
            WorkgroupMapper workgroupMapper,
            WorkgroupMemberMapper workgroupMemberMapper,
            WorkgroupKbShareMapper workgroupKbShareMapper
    ) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.workgroupMapper = workgroupMapper;
        this.workgroupMemberMapper = workgroupMemberMapper;
        this.workgroupKbShareMapper = workgroupKbShareMapper;
    }

    public KnowledgeBase requireReadAccess(AuthenticatedUser user, Long kbId) {
        return requireAccess(user, kbId, AccessLevel.READ, "无权访问该知识库");
    }

    public KnowledgeBase requireEditAccess(AuthenticatedUser user, Long kbId) {
        return requireAccess(user, kbId, AccessLevel.EDIT, "您仅拥有该知识库的只读权限，无权上传资料或编辑内容");
    }

    public KnowledgeBase requireManageAccess(AuthenticatedUser user, Long kbId) {
        return requireAccess(user, kbId, AccessLevel.MANAGE, "无权管理该知识库的配置或资料删除");
    }

    public KnowledgeBase requireOwnerAccess(AuthenticatedUser user, Long kbId) {
        return requireAccess(user, kbId, AccessLevel.OWNER, "仅知识库所有者可执行该操作");
    }

    /**
     * TASK-020 / REQ-010: 判断用户是否对知识库拥有「原件直通增删与全量节点删除」权限。
     * 仅知识库原所有者（OWNER）、拥有 MANAGE 权限的协作者，或在任一以 EDIT/MANAGE 共享该库的工作组中担任 OWNER/ADMIN 的成员拥有直通权；
     * 工作组普通 EDITOR 不可直通增删原件（需走原件变更审批流），且仅可删除本人创建的原生自建文档。
     */
    public boolean canDirectManageSourceFiles(AuthenticatedUser user, KnowledgeBase kb) {
        if (user == null || kb == null) {
            return false;
        }
        if (user.userId().equals(kb.getOwnerUserId())) {
            return true;
        }
        List<WorkgroupMember> memberships = workgroupMemberMapper.selectList(
                new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getUserId, user.userId())
        );
        if (memberships.isEmpty()) {
            return false;
        }
        Map<Long, String> roleByGroup = new HashMap<>();
        for (WorkgroupMember m : memberships) {
            roleByGroup.put(m.getGroupId(), m.getRole());
        }
        List<Workgroup> activeGroups = workgroupMapper.selectByIds(roleByGroup.keySet());
        Set<Long> activeGroupIds = activeGroups.stream().map(Workgroup::getId).collect(Collectors.toSet());
        if (activeGroupIds.isEmpty()) {
            return false;
        }
        List<WorkgroupKbShare> shares = workgroupKbShareMapper.selectList(
                new LambdaQueryWrapper<WorkgroupKbShare>()
                        .eq(WorkgroupKbShare::getKbId, kb.getId())
                        .in(WorkgroupKbShare::getGroupId, activeGroupIds)
        );
        for (WorkgroupKbShare share : shares) {
            String role = roleByGroup.get(share.getGroupId());
            if (role == null) {
                continue;
            }
            String upperRole = role.trim().toUpperCase(Locale.ROOT);
            AccessLevel shareCap = sharePermissionToCap(share.getPermission());
            if (("OWNER".equals(upperRole) || "ADMIN".equals(upperRole)) && shareCap.atLeast(AccessLevel.EDIT)) {
                return true;
            }
        }
        return false;
    }

    public KnowledgeBase requireDirectFileManageAccess(AuthenticatedUser user, Long kbId, String forbiddenMessage) {
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw BusinessException.notFound(40420, "课程知识库不存在");
        }
        if (!canDirectManageSourceFiles(user, kb)) {
            throw BusinessException.forbidden(40325, forbiddenMessage);
        }
        return kb;
    }

    /**
     * 当用户作为工作组 EDITOR 访问共享知识库时，返回首个可提交原件变更审批的工作组 ID；
     * 若用户已拥有直通权或仅拥有只读权限，返回 null。
     */
    public Long findApprovalGroupIdForEditor(AuthenticatedUser user, KnowledgeBase kb) {
        if (user == null || kb == null || canDirectManageSourceFiles(user, kb)) {
            return null;
        }
        List<WorkgroupMember> memberships = workgroupMemberMapper.selectList(
                new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getUserId, user.userId())
        );
        if (memberships.isEmpty()) {
            return null;
        }
        Map<Long, String> roleByGroup = new HashMap<>();
        for (WorkgroupMember m : memberships) {
            roleByGroup.put(m.getGroupId(), m.getRole());
        }
        List<Workgroup> activeGroups = workgroupMapper.selectByIds(roleByGroup.keySet());
        Set<Long> activeGroupIds = activeGroups.stream().map(Workgroup::getId).collect(Collectors.toSet());
        if (activeGroupIds.isEmpty()) {
            return null;
        }
        List<WorkgroupKbShare> shares = workgroupKbShareMapper.selectList(
                new LambdaQueryWrapper<WorkgroupKbShare>()
                        .eq(WorkgroupKbShare::getKbId, kb.getId())
                        .in(WorkgroupKbShare::getGroupId, activeGroupIds)
        );
        for (WorkgroupKbShare share : shares) {
            String role = roleByGroup.get(share.getGroupId());
            if (role != null && "EDITOR".equalsIgnoreCase(role.trim())
                    && sharePermissionToCap(share.getPermission()).atLeast(AccessLevel.EDIT)) {
                return share.getGroupId();
            }
        }
        return null;
    }

    public boolean canApproveRequestsForKb(AuthenticatedUser user, Long groupId, KnowledgeBase kb) {
        if (user == null || kb == null) {
            return false;
        }
        if (user.userId().equals(kb.getOwnerUserId())) {
            return true;
        }
        return groupId != null && isGroupAdminOrOwner(user.userId(), groupId);
    }

    public String getMemberRole(Long userId, Long groupId) {
        if (userId == null || groupId == null) {
            return null;
        }
        Workgroup group = workgroupMapper.selectById(groupId);
        if (group == null) {
            return null;
        }
        WorkgroupMember member = workgroupMemberMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .eq(WorkgroupMember::getUserId, userId)
        );
        return member != null && member.getRole() != null ? member.getRole().trim().toUpperCase(Locale.ROOT) : null;
    }

    public KnowledgeBase requireAccess(
            AuthenticatedUser user,
            Long kbId,
            AccessLevel required,
            String forbiddenMessage
    ) {
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw BusinessException.notFound(40420, "课程知识库不存在");
        }
        AccessLevel effective = resolveAccessLevel(user, kb);
        if (!effective.atLeast(required)) {
            throw BusinessException.forbidden(40320, forbiddenMessage);
        }
        return kb;
    }

    public AccessLevel resolveAccessLevel(AuthenticatedUser user, KnowledgeBase kb) {
        if (user == null || kb == null) {
            return AccessLevel.NONE;
        }
        if (user.userId().equals(kb.getOwnerUserId())) {
            return AccessLevel.OWNER;
        }
        List<WorkgroupMember> memberships = workgroupMemberMapper.selectList(
                new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getUserId, user.userId())
        );
        if (memberships.isEmpty()) {
            return AccessLevel.NONE;
        }
        Map<Long, String> roleByGroup = new HashMap<>();
        for (WorkgroupMember m : memberships) {
            roleByGroup.put(m.getGroupId(), m.getRole());
        }
        List<Workgroup> activeGroups = workgroupMapper.selectByIds(roleByGroup.keySet());
        Set<Long> activeGroupIds = activeGroups.stream().map(Workgroup::getId).collect(Collectors.toSet());
        if (activeGroupIds.isEmpty()) {
            return AccessLevel.NONE;
        }

        List<WorkgroupKbShare> shares = workgroupKbShareMapper.selectList(
                new LambdaQueryWrapper<WorkgroupKbShare>()
                        .eq(WorkgroupKbShare::getKbId, kb.getId())
                        .in(WorkgroupKbShare::getGroupId, activeGroupIds)
        );
        AccessLevel best = AccessLevel.NONE;
        for (WorkgroupKbShare share : shares) {
            AccessLevel memberCap = memberRoleToCap(roleByGroup.get(share.getGroupId()));
            AccessLevel shareCap = sharePermissionToCap(share.getPermission());
            AccessLevel granted = memberCap.rank() <= shareCap.rank() ? memberCap : shareCap;
            if (granted.rank() > best.rank()) {
                best = granted;
            }
        }
        return best;
    }

    /**
     * 批量解析用户通过工作组共享可访问的全部知识库及对应最高有效权限。
     */
    public Map<Long, AccessLevel> resolveSharedKbAccessMap(Long userId) {
        if (userId == null) {
            return Collections.emptyMap();
        }
        List<WorkgroupMember> memberships = workgroupMemberMapper.selectList(
                new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getUserId, userId)
        );
        if (memberships.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, String> roleByGroup = new HashMap<>();
        for (WorkgroupMember m : memberships) {
            roleByGroup.put(m.getGroupId(), m.getRole());
        }
        List<Workgroup> activeGroups = workgroupMapper.selectByIds(roleByGroup.keySet());
        Set<Long> activeGroupIds = activeGroups.stream().map(Workgroup::getId).collect(Collectors.toSet());
        if (activeGroupIds.isEmpty()) {
            return Collections.emptyMap();
        }

        List<WorkgroupKbShare> shares = workgroupKbShareMapper.selectList(
                new LambdaQueryWrapper<WorkgroupKbShare>().in(WorkgroupKbShare::getGroupId, activeGroupIds)
        );
        Map<Long, AccessLevel> result = new HashMap<>();
        for (WorkgroupKbShare share : shares) {
            AccessLevel memberCap = memberRoleToCap(roleByGroup.get(share.getGroupId()));
            AccessLevel shareCap = sharePermissionToCap(share.getPermission());
            AccessLevel granted = memberCap.rank() <= shareCap.rank() ? memberCap : shareCap;
            if (granted == AccessLevel.NONE) {
                continue;
            }
            AccessLevel prev = result.getOrDefault(share.getKbId(), AccessLevel.NONE);
            if (granted.rank() > prev.rank()) {
                result.put(share.getKbId(), granted);
            }
        }
        return result;
    }

    public boolean isGroupMember(Long userId, Long groupId) {
        if (userId == null || groupId == null) {
            return false;
        }
        Workgroup group = workgroupMapper.selectById(groupId);
        if (group == null) {
            return false;
        }
        Long cnt = workgroupMemberMapper.selectCount(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .eq(WorkgroupMember::getUserId, userId)
        );
        return cnt != null && cnt > 0;
    }

    public boolean isGroupAdminOrOwner(Long userId, Long groupId) {
        if (userId == null || groupId == null) {
            return false;
        }
        Workgroup group = workgroupMapper.selectById(groupId);
        if (group == null) {
            return false;
        }
        WorkgroupMember member = workgroupMemberMapper.selectOne(
                new LambdaQueryWrapper<WorkgroupMember>()
                        .eq(WorkgroupMember::getGroupId, groupId)
                        .eq(WorkgroupMember::getUserId, userId)
        );
        if (member == null || member.getRole() == null) {
            return false;
        }
        String r = member.getRole().toUpperCase(Locale.ROOT);
        return "OWNER".equals(r) || "ADMIN".equals(r);
    }

    public Set<Long> listUserGroupIds(Long userId) {
        if (userId == null) {
            return Collections.emptySet();
        }
        List<WorkgroupMember> memberships = workgroupMemberMapper.selectList(
                new LambdaQueryWrapper<WorkgroupMember>().eq(WorkgroupMember::getUserId, userId)
        );
        if (memberships.isEmpty()) {
            return Collections.emptySet();
        }
        Set<Long> rawIds = memberships.stream().map(WorkgroupMember::getGroupId).collect(Collectors.toSet());
        List<Workgroup> active = workgroupMapper.selectByIds(rawIds);
        return active.stream().map(Workgroup::getId).collect(Collectors.toCollection(HashSet::new));
    }

    public static AccessLevel memberRoleToCap(String role) {
        if (role == null) return AccessLevel.NONE;
        return switch (role.trim().toUpperCase(Locale.ROOT)) {
            case "OWNER", "ADMIN" -> AccessLevel.MANAGE;
            case "EDITOR" -> AccessLevel.EDIT;
            case "VIEWER" -> AccessLevel.READ;
            default -> AccessLevel.NONE;
        };
    }

    public static AccessLevel sharePermissionToCap(String permission) {
        if (permission == null) return AccessLevel.READ;
        return switch (permission.trim().toUpperCase(Locale.ROOT)) {
            case "MANAGE" -> AccessLevel.MANAGE;
            case "EDIT" -> AccessLevel.EDIT;
            case "READ" -> AccessLevel.READ;
            default -> AccessLevel.READ;
        };
    }
}
