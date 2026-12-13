package me.lendev.flow.pms.department;

import static me.lendev.flow.pms.department.DepartmentModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import me.lendev.flow.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 固定部门树和成员版本，验证层级、批量校验及失败时的写入边界。
 */
class DepartmentServiceTest {
    private final DepartmentRepository repository = mock(DepartmentRepository.class);
    private final DepartmentService service = new DepartmentService(repository);

    private static Department department(long id, Long parent, boolean enabled) {
        return new Department(id, parent, "部门" + id, 0, enabled, null, null);
    }

    private static Member member(long id, long version) {
        return new Member(id, "user" + id, null, null, null, 1L, "部门1", true, version,
                List.of(new DepartmentRef(1L, "部门1")), List.of());
    }

    private static void rejected(String key, Executable action) {
        assertEquals("error.department." + key, assertThrows(BadRequestException.class, action).getMessage());
    }

    @Test
    void unchangedLeaderAndTrimmedNameDoNotWriteButClearingAndReorderingDo() {
        var current = new Department(1L, null, "总部", 0, true, 7L, "负责人");
        when(repository.list()).thenReturn(List.of(current));
        when(repository.members(List.of(7L))).thenReturn(List.of(member(7, 1)));
        service.setLeader(1L, new LeaderRequest(7L));
        service.update(1L, new DepartmentRequest(null, " 总部 ", 0, true));
        verify(repository, never()).setLeader(anyLong(), nullable(Long.class));
        verify(repository, never()).update(anyLong(), any(), anyString());
        service.setLeader(1L, new LeaderRequest(null));
        verify(repository).setLeader(1L, null);
        var reorder = new DepartmentRequest(null, "总部", 2, true);
        service.update(1L, reorder);
        verify(repository).update(1L, reorder, "总部");
    }

    @Test
    void inactiveChildMayBeRenamedButCannotMoveUnderAnotherInactiveParent() {
        when(repository.list()).thenReturn(List.of(department(1, null, false),
                department(2, 1L, false), department(3, null, false)));
        var rename = new DepartmentRequest(1L, " 新名称 ", 0, false);
        service.update(2L, rename);
        verify(repository).update(2L, rename, "新名称");
        var move = new DepartmentRequest(3L, "部门2", 0, false);
        rejected("inactive", () -> service.update(2L, move));
        rejected("inactive", () -> service.create(move));
        verify(repository, never()).update(eq(2L), eq(move), anyString());
        verify(repository, never()).insert(any(), anyString());
    }

    private static List<Department> chain(int depth) {
        return LongStream.rangeClosed(1, depth).mapToObj(id -> department(id, id == 1 ? null : id - 1, true)).toList();
    }

    @Test
    void movingSubtreeCountsDeepestDescendantAtDepthLimit() {
        var tree = new ArrayList<>(chain(11));
        tree.add(department(20, null, true));
        tree.add(department(21, 20L, true));
        when(repository.list()).thenReturn(tree);
        var tooDeep = new DepartmentRequest(11L, "部门20", 0, true);
        rejected("depth", () -> service.update(20L, tooDeep));
        verify(repository, never()).update(anyLong(), any(), anyString());
        var allowed = new DepartmentRequest(10L, "部门20", 0, true);
        service.update(20L, allowed);
        verify(repository).update(20L, allowed, "部门20");
    }

    @Test
    void invalidStoredHierarchyStopsBeforeReadingMemberPage() {
        when(repository.list()).thenReturn(chain(13));
        var query = new MemberQuery(1L, false, true, null, null, 1, 10);
        assertThrows(IllegalStateException.class, () -> service.members(query));
        verify(repository, never()).page(any(), anyList());
    }

    @Test
    void invalidPrimaryOrDuplicateDepartmentsDoNotReplaceMemberships() {
        var user = member(7, 3);
        when(repository.members(List.of(7L))).thenReturn(List.of(user));
        var duplicate = List.of(1L, 1L);
        var one = List.of(1L);
        List<Long> none = List.of();
        rejected("member.primary", () -> service.applyMemberships(7L, duplicate, 1L, 3L));
        rejected("member.primary", () -> service.applyMemberships(7L, none, 1L, 3L));
        rejected("member.primary", () -> service.applyMemberships(7L, one, null, 3L));
        rejected("member.primary", () -> service.applyMemberships(7L, one, 2L, 3L));
        verify(repository, never()).replaceMemberships(any(), anySet(), nullable(Long.class));
        service.applyMemberships(7L, none, null, 3L);
        verify(repository).replaceMemberships(user, Set.of(), null);
    }

    @ParameterizedTest
    @CsvSource({"ADD,ADD,1,2", "ADD,ADD,,", "REMOVE,REMOVE,,", "REMOVE,REMOVE,1,2",
            "TRANSFER,TRANSFER,,2", "TRANSFER,TRANSFER,1,", "TRANSFER,TRANSFER,1,1",
            "ADD,REMOVE,,2", "REMOVE,TRANSFER,1,", "TRANSFER,ADD,1,2"})
    void invalidActionOrEndpointsFailBeforeMemberLookup(MemberAction operation, MemberAction requested,
                                                        Long source, Long target) {
        var request = new MemberChangeRequest(requested, source, target, List.of(new VersionedUser(7L, 1L)));
        switch (operation) {
            case ADD -> rejected("member.action", () -> service.addMembers(request));
            case REMOVE -> rejected("member.action", () -> service.removeMembers(request));
            case TRANSFER -> rejected("member.action", () -> service.transferMembers(request));
        }
        verifyNoInteractions(repository);
    }

    static Stream<List<Long>> invalidBatches() {
        return Stream.of(null, List.<Long>of(), Collections.<Long>singletonList(null), List.of(0L), List.of(-1L),
                LongStream.rangeClosed(1, MAX_MEMBER_BATCH + 1L).boxed().toList());
    }

    @ParameterizedTest
    @MethodSource("invalidBatches")
    void invalidBatchDoesNotQueryUsers(List<Long> ids) {
        var request = new MembersRequest(ids, null);
        rejected("member.batch", () -> service.moveMembers(request));
        verifyNoInteractions(repository);
    }

    @Test
    void staleLastMemberPreventsAnyTransferInFullBatch() {
        var users = LongStream.rangeClosed(1, MAX_MEMBER_BATCH).mapToObj(id -> new VersionedUser(id, 1L)).toList();
        var ids = users.stream().map(VersionedUser::userId).toList();
        var members = ids.stream().map(id -> member(id, id == MAX_MEMBER_BATCH ? 2 : 1)).toList();
        when(repository.list()).thenReturn(List.of(department(1, null, true), department(2, null, true)));
        when(repository.members(ids)).thenReturn(members);
        var request = new MemberChangeRequest(MemberAction.TRANSFER, 1L, 2L, users);
        assertThrows(MembershipConflictException.class, () -> service.transferMembers(request));
        verify(repository, never()).replaceMemberships(any(), anySet(), nullable(Long.class));
    }
}
