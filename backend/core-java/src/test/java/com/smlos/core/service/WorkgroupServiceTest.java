package com.smlos.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.BusinessException;
import com.smlos.core.dto.WorkgroupDtos;
import com.smlos.core.entity.KnowledgeBase;
import com.smlos.core.entity.Workgroup;
import com.smlos.core.entity.WorkgroupKbShare;
import com.smlos.core.entity.WorkgroupMember;
import com.smlos.core.mapper.ExamAttemptMapper;
import com.smlos.core.mapper.ExamPaperMapper;
import com.smlos.core.mapper.KbNodeMapper;
import com.smlos.core.mapper.KbSourceFileMapper;
import com.smlos.core.mapper.KnowledgeBaseMapper;
import com.smlos.core.mapper.SysUserMapper;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkgroupServiceTest {

    @Mock private WorkgroupMapper workgroupMapper;
    @Mock private WorkgroupMemberMapper memberMapper;
    @Mock private WorkgroupKbShareMapper shareMapper;
    @Mock private KnowledgeBaseMapper knowledgeBaseMapper;
    @Mock private KbSourceFileMapper sourceFileMapper;
    @Mock private KbNodeMapper kbNodeMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private ExamPaperMapper examPaperMapper;
    @Mock private ExamAttemptMapper examAttemptMapper;

    private WorkgroupService service;
    private AuthenticatedUser owner;
    private AuthenticatedUser member;

    @BeforeEach
    void setUp() {
        service = new WorkgroupService(
                workgroupMapper, memberMapper, shareMapper,
                knowledgeBaseMapper, sourceFileMapper, kbNodeMapper,
                sysUserMapper, examPaperMapper, examAttemptMapper
        );
        owner = new AuthenticatedUser(1L, "owner", "USER", 1L, "j1", Instant.now().plusSeconds(3600));
        member = new AuthenticatedUser(2L, "member", "USER", 2L, "j2", Instant.now().plusSeconds(3600));
    }

    @Test
    void transferOwnershipSwapsOwnerToAdminAndPromotesTarget() {
        Workgroup grp = new Workgroup();
        grp.setId(10L);
        grp.setName("408 学习小组");
        grp.setOwnerUserId(1L);

        WorkgroupMember mOwner = new WorkgroupMember();
        mOwner.setId(100L);
        mOwner.setGroupId(10L);
        mOwner.setUserId(1L);
        mOwner.setRole("OWNER");

        WorkgroupMember mTarget = new WorkgroupMember();
        mTarget.setId(101L);
        mTarget.setGroupId(10L);
        mTarget.setUserId(2L);
        mTarget.setRole("EDITOR");

        when(workgroupMapper.selectById(10L)).thenReturn(grp);
        when(memberMapper.selectOne(any())).thenReturn(mOwner, mTarget);

        service.transferOwnership(owner, 10L, new WorkgroupDtos.TransferOwnershipRequest(2L));

        assertThat(mOwner.getRole()).isEqualTo("ADMIN");
        assertThat(mTarget.getRole()).isEqualTo("OWNER");
        assertThat(grp.getOwnerUserId()).isEqualTo(2L);
        verify(workgroupMapper).updateById(grp);
    }

    @Test
    void nonOwnerCannotDissolveWorkgroup() {
        Workgroup grp = new Workgroup();
        grp.setId(10L);
        grp.setOwnerUserId(1L);
        when(workgroupMapper.selectById(10L)).thenReturn(grp);

        assertThatThrownBy(() -> service.dissolveWorkgroup(member, 10L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void shareKbRequestDeserializes19DigitSnowflakeStringWithoutPrecisionLoss() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        WorkgroupDtos.ShareKbRequest req = mapper.readValue(
                "{\"kbId\":\"2031234567890123457\",\"permission\":\"EDIT\"}",
                WorkgroupDtos.ShareKbRequest.class
        );
        assertThat(req.kbId()).isEqualTo(2031234567890123457L);
        assertThat(req.permission()).isEqualTo("EDIT");
    }

    @Test
    void removeMemberAutoRevokesOwnedSharedKbsAndAllowsNonMemberKbOwnerToRevoke() {
        Workgroup grp = new Workgroup();
        grp.setId(10L);
        grp.setOwnerUserId(1L);

        WorkgroupMember mMember = new WorkgroupMember();
        mMember.setId(101L);
        mMember.setGroupId(10L);
        mMember.setUserId(2L);
        mMember.setRole("EDITOR");

        WorkgroupKbShare share = new WorkgroupKbShare();
        share.setId(501L);
        share.setGroupId(10L);
        share.setKbId(300L);

        KnowledgeBase memberKb = new KnowledgeBase();
        memberKb.setId(300L);
        memberKb.setOwnerUserId(2L);

        when(workgroupMapper.selectById(10L)).thenReturn(grp);
        when(memberMapper.selectOne(any())).thenReturn(mMember, mMember);
        when(shareMapper.selectList(any())).thenReturn(List.of(share));
        when(knowledgeBaseMapper.selectByIds(any())).thenReturn(List.of(memberKb));
        when(shareMapper.selectCount(any())).thenReturn(0L);
        when(knowledgeBaseMapper.selectById(300L)).thenReturn(memberKb);

        // 成员主动退出时，名下共享 KB 自动被回收
        service.removeOrLeaveMember(member, 10L, 2L);
        verify(memberMapper).deleteById(101L);
        verify(shareMapper).deleteById(501L);

        // 非成员的 KB 所有者依然可以直接撤销历史遗留共享
        service.revokeKnowledgeBaseShare(member, 10L, 300L);
        verify(shareMapper).delete(any());
    }
}
