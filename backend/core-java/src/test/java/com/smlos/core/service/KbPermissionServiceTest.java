package com.smlos.core.service;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KbPermissionServiceTest {

    @Mock
    private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock
    private WorkgroupMapper workgroupMapper;
    @Mock
    private WorkgroupMemberMapper workgroupMemberMapper;
    @Mock
    private WorkgroupKbShareMapper workgroupKbShareMapper;

    private KbPermissionService service;
    private AuthenticatedUser owner;
    private AuthenticatedUser editor;
    private AuthenticatedUser viewer;
    private AuthenticatedUser outsider;
    private KnowledgeBase kb;

    @BeforeEach
    void setUp() {
        service = new KbPermissionService(knowledgeBaseMapper, workgroupMapper, workgroupMemberMapper, workgroupKbShareMapper);
        owner = new AuthenticatedUser(1L, "owner", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        editor = new AuthenticatedUser(2L, "editor", "USER", 2L, "j2", Instant.now().plusSeconds(3600));
        viewer = new AuthenticatedUser(3L, "viewer", "USER", 3L, "j3", Instant.now().plusSeconds(3600));
        outsider = new AuthenticatedUser(4L, "outsider", "USER", 4L, "j4", Instant.now().plusSeconds(3600));
        kb = new KnowledgeBase();
        kb.setId(100L);
        kb.setOwnerUserId(1L);
        kb.setName("算法与数据结构");
    }

    @Test
    void enforcesRbacMatrixForOwnerEditorViewerAndOutsider() {
        Workgroup grp = new Workgroup();
        grp.setId(50L);
        grp.setName("考研冲刺组");

        WorkgroupKbShare editShare = new WorkgroupKbShare();
        editShare.setGroupId(50L);
        editShare.setKbId(100L);
        editShare.setPermission("EDIT");

        // Owner always has OWNER access
        when(knowledgeBaseMapper.selectById(100L)).thenReturn(kb);
        assertThat(service.resolveAccessLevel(owner, kb)).isEqualTo(KbPermissionService.AccessLevel.OWNER);
        assertThat(service.requireOwnerAccess(owner, 100L)).isEqualTo(kb);

        // Editor in EDIT-shared group gets EDIT (can read & edit, cannot manage/delete)
        WorkgroupMember mEditor = new WorkgroupMember();
        mEditor.setGroupId(50L);
        mEditor.setUserId(2L);
        mEditor.setRole("EDITOR");
        when(workgroupMemberMapper.selectList(any())).thenReturn(List.of(mEditor));
        when(workgroupMapper.selectByIds(any())).thenReturn(List.of(grp));
        when(workgroupKbShareMapper.selectList(any())).thenReturn(List.of(editShare));

        assertThat(service.resolveAccessLevel(editor, kb)).isEqualTo(KbPermissionService.AccessLevel.EDIT);
        assertThat(service.requireEditAccess(editor, 100L)).isEqualTo(kb);
        assertThatThrownBy(() -> service.requireManageAccess(editor, 100L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // Viewer in EDIT-shared group is capped at READ (can read, 403 on edit)
        WorkgroupMember mViewer = new WorkgroupMember();
        mViewer.setGroupId(50L);
        mViewer.setUserId(3L);
        mViewer.setRole("VIEWER");
        when(workgroupMemberMapper.selectList(any())).thenReturn(List.of(mViewer));
        assertThat(service.resolveAccessLevel(viewer, kb)).isEqualTo(KbPermissionService.AccessLevel.READ);
        assertThat(service.requireReadAccess(viewer, 100L)).isEqualTo(kb);
        assertThatThrownBy(() -> service.requireEditAccess(viewer, 100L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // Outsider has NONE -> 403 on read
        when(workgroupMemberMapper.selectList(any())).thenReturn(List.of());
        assertThat(service.resolveAccessLevel(outsider, kb)).isEqualTo(KbPermissionService.AccessLevel.NONE);
        assertThatThrownBy(() -> service.requireReadAccess(outsider, 100L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void enforcesDirectFileManageAndApprovalGroupRules() {
        Workgroup grp = new Workgroup();
        grp.setId(50L);
        grp.setName("考研冲刺组");

        WorkgroupKbShare editShare = new WorkgroupKbShare();
        editShare.setGroupId(50L);
        editShare.setKbId(100L);
        editShare.setPermission("EDIT");

        // Owner always has direct file manage access
        assertThat(service.canDirectManageSourceFiles(owner, kb)).isTrue();
        assertThat(service.findApprovalGroupIdForEditor(owner, kb)).isNull();

        // Group ADMIN on EDIT-shared KB has direct file manage access
        AuthenticatedUser groupAdmin = new AuthenticatedUser(5L, "gadmin", "USER", 5L, "j5", Instant.now().plusSeconds(3600));
        WorkgroupMember mAdmin = new WorkgroupMember();
        mAdmin.setGroupId(50L);
        mAdmin.setUserId(5L);
        mAdmin.setRole("ADMIN");
        when(workgroupMemberMapper.selectList(any())).thenReturn(List.of(mAdmin));
        when(workgroupMapper.selectByIds(any())).thenReturn(List.of(grp));
        when(workgroupKbShareMapper.selectList(any())).thenReturn(List.of(editShare));
        assertThat(service.canDirectManageSourceFiles(groupAdmin, kb)).isTrue();

        // Group EDITOR on EDIT-shared KB cannot direct manage files, gets approvalGroupId = 50L
        WorkgroupMember mEditor = new WorkgroupMember();
        mEditor.setGroupId(50L);
        mEditor.setUserId(2L);
        mEditor.setRole("EDITOR");
        when(workgroupMemberMapper.selectList(any())).thenReturn(List.of(mEditor));
        assertThat(service.canDirectManageSourceFiles(editor, kb)).isFalse();
        assertThat(service.findApprovalGroupIdForEditor(editor, kb)).isEqualTo(50L);

        // Group VIEWER gets neither direct manage nor approval group
        WorkgroupMember mViewer = new WorkgroupMember();
        mViewer.setGroupId(50L);
        mViewer.setUserId(3L);
        mViewer.setRole("VIEWER");
        when(workgroupMemberMapper.selectList(any())).thenReturn(List.of(mViewer));
        assertThat(service.canDirectManageSourceFiles(viewer, kb)).isFalse();
        assertThat(service.findApprovalGroupIdForEditor(viewer, kb)).isNull();
    }
}
