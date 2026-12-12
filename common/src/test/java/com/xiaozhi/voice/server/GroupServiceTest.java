package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.McCodec;
import com.xiaozhi.voice.protocol.data.PlayerVoiceState;
import com.xiaozhi.voice.protocol.data.VoiceGroup;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GroupServiceTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID member = UUID.randomUUID();
    private final UUID outsider = UUID.randomUUID();
    private final PlayerStateManager states = new PlayerStateManager();
    private final Map<UUID, GroupPacket> replies = new HashMap<>();
    private boolean enabled = true;
    private final GroupService service = new GroupService(new GroupManager(8), states,
            () -> enabled, (player, packet) -> replies.put(player, roundTrip(packet)));

    @BeforeEach
    void registerPlayers() {
        List.of(owner, member, outsider).forEach(states::register);
    }

    @Test
    void listShowsOnlyPublicGroupsAndPasswordIsNeverReturned() {
        VoiceGroup visible = create(owner, "公开小队", "secret", true);
        create(outsider, "私密小队", "", false);
        send(member, GroupPacket.list());
        assertEquals(List.of(visible), replies.get(member).groups());
        assertEquals("", replies.get(member).password());

        send(member, GroupPacket.join(visible.id(), "incorrect"));
        assertTrue(replies.get(member).isError());
        assertNull(states.get(member).groupId());
        send(member, GroupPacket.join(visible.id().toLowerCase(Locale.ROOT), "secret"));
        assertEquals(visible.id(), states.get(member).groupId());
        assertEquals(List.of(owner, member), replies.get(owner).group().members());
    }

    @Test
    void kickAndDisbandClearRemovedPlayersOnServerAndClient() {
        VoiceGroup group = create(owner, "小队", "", true);
        send(member, GroupPacket.join(group.id(), ""));
        send(member, GroupPacket.disband(group.id()));
        assertTrue(replies.get(member).isError());
        assertEquals(group.id(), states.get(member).groupId());

        send(owner, GroupPacket.kick(group.id(), member));
        assertNull(replies.get(member).group());
        assertNull(states.get(member).groupId());
        assertEquals(List.of(owner), replies.get(owner).group().members());

        send(member, GroupPacket.join(group.id(), ""));
        send(owner, GroupPacket.disband(group.id().toLowerCase(Locale.ROOT)));
        assertNull(replies.get(owner).group());
        assertNull(replies.get(member).group());
        assertNull(states.get(member).groupId());
        send(outsider, GroupPacket.list());
        assertTrue(replies.get(outsider).groups().isEmpty());
    }

    @Test
    void leaveAndDisconnectPushNewOwnerAndClearOldMembership() {
        VoiceGroup group = create(owner, "小队", "", true);
        send(member, GroupPacket.join(group.id(), ""));
        send(outsider, GroupPacket.join(group.id(), ""));
        send(owner, GroupPacket.leave());
        assertNull(replies.get(owner).group());
        assertNull(states.get(owner).groupId());
        assertEquals(member, replies.get(outsider).group().owner());

        states.unregister(member);
        replies.clear();
        service.onPlayerLeave(member);
        assertFalse(replies.containsKey(member));
        assertEquals(outsider, replies.get(outsider).group().owner());
        assertEquals(2, states.size());
    }

    @Test
    void clientStateReportDoesNotReplaceServerGroupOrDisabledFlag() {
        VoiceGroup group = create(owner, "小队", "", true);
        states.setDisabled(owner, true);
        states.applyClientReport(owner, new PlayerVoiceState(true, false, true, "other"));
        assertEquals(new PlayerVoiceState(true, true, true, group.id()), states.get(owner));
    }

    @Test
    void disablingGroupsPreservesMembershipUntilExplicitLeave() {
        VoiceGroup group = create(owner, "小队", "", true);
        send(member, GroupPacket.join(group.id(), ""));
        enabled = false;
        send(outsider, GroupPacket.join(group.id(), ""));
        assertTrue(replies.get(outsider).isError());
        assertNull(states.get(outsider).groupId());
        service.syncClient(owner);
        assertEquals(group.id(), replies.get(owner).group().id());
        send(owner, GroupPacket.leave());
        assertFalse(replies.get(owner).isError());
        assertNull(replies.get(owner).group());
        assertNull(states.get(owner).groupId());
        assertEquals(member, replies.get(member).group().owner());
        assertEquals(group.id(), states.get(member).groupId());
        send(member, GroupPacket.leave());
        assertFalse(replies.get(member).isError());
        assertNull(states.get(member).groupId());
    }

    @Test
    void disabledGroupsReturnAnErrorWithoutMutatingState() {
        enabled = false;
        send(owner, GroupPacket.list());
        assertTrue(replies.get(owner).isError());
        send(owner, GroupPacket.create("队伍", "", true));
        assertTrue(replies.get(owner).isError());
        assertNull(states.get(owner).groupId());
    }

    @Test
    void inviteIsBoundToRecipientAndNotifiesOnlyExistingMembersOnSuccess() {
        var invitations = new java.util.ArrayList<GroupService.Invitation>();
        var accepted = new java.util.ArrayList<Map.Entry<UUID, UUID>>();
        UUID uninvolved = UUID.randomUUID();
        states.register(uninvolved);
        var service = new GroupService(new GroupManager(8), states,
                () -> true, (player, packet) -> replies.put(player, roundTrip(packet)),
                id -> true, invitations::add,
                (recipient, joined) -> accepted.add(Map.entry(recipient, joined)), () -> 1000L);
        service.handle(owner, GroupPacket.create("邀请队", "password", false));
        var group = replies.get(owner).group();
        service.handle(outsider, GroupPacket.join(group.id(), "password"));
        assertTrue(accepted.isEmpty(), "ordinary join is not an invitation acceptance");
        service.handle(owner, GroupPacket.invite(group.id(), member));
        assertEquals(1, invitations.size());
        String token = invitations.get(0).token().toString();
        assertFalse(service.openInvite(uninvolved, token));
        assertTrue(service.openInvite(member, token));
        assertTrue(accepted.isEmpty(), "opening the confirmation must not announce a join");
        assertNull(states.get(member).groupId());
        assertEquals("", replies.get(member).password());
        service.handle(member, GroupPacket.replyInvite(token, true));
        assertEquals(group.id(), states.get(member).groupId());
        assertEquals(List.of(Map.entry(owner, member), Map.entry(outsider, member)), accepted);
        assertFalse(service.openInvite(member, token));
        service.handle(member, GroupPacket.replyInvite(token, true));
        assertEquals(2, accepted.size(), "no duplicate notification after a replay");
    }

    @Test
    void invitesRejectOldClientsAndExpireOrVanishOnOwnerLeave() {
        var notices = new java.util.ArrayList<GroupService.Invitation>();
        long[] clock = {1000L};
        var service = new GroupService(new GroupManager(8), states,
                () -> true, (player, packet) -> replies.put(player, packet),
                id -> !id.equals(outsider), notices::add, () -> clock[0]);
        service.handle(owner, GroupPacket.create("队伍", "", false));
        var group = replies.get(owner).group();
        service.handle(owner, GroupPacket.invite(group.id(), outsider));
        assertTrue(replies.get(owner).isError());
        service.handle(owner, GroupPacket.invite(group.id(), member));
        clock[0] += GroupService.INVITE_SECONDS * 1000L;
        assertFalse(service.openInvite(member, notices.get(0).token().toString()));
        service.handle(owner, GroupPacket.invite(group.id(), member));
        service.onPlayerLeave(owner);
        assertFalse(service.openInvite(member, notices.get(1).token().toString()));
    }

    private VoiceGroup create(UUID player, String name, String password, boolean open) {
        send(player, GroupPacket.create(name, password, open));
        return replies.get(player).group();
    }

    private void send(UUID player, GroupPacket packet) {
        service.handle(player, roundTrip(packet));
    }

    private static GroupPacket roundTrip(GroupPacket packet) {
        return (GroupPacket) McCodec.decode(McCodec.encode(packet));
    }
}
