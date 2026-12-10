package com.xiaozhi.voice.mc.client;

import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.protocol.packet.GroupAction;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Owner's recipient picker and invitee's explicit confirmation dialog. */
final class VoiceInviteScreen extends Screen {
    static final String KEY = "screen.xiaozhi_voice.invite.";
    private final Screen parent;
    private final ClientManager voice;
    private final GroupPacket invitation;
    private GroupPacket seen;
    private UUID waiting;
    private long waitingSince;
    private int page, left, top, widthOfPanel, bottom;
    private Component notice = Component.empty();
    private record Player(UUID id, String name) { }

    VoiceInviteScreen(Screen parent, ClientManager voice, GroupPacket invitation) {
        super(text(invitation == null ? "title" : "confirm"));
        this.parent = parent;
        this.voice = voice;
        this.invitation = invitation;
    }

    static Component text(String key, Object... args) { return Component.translatable(KEY + key, args); }
    @Override protected void init() { rebuild(); }

    private void rebuild() {
        clearWidgets();
        setFocused(null);
        widthOfPanel = Math.min(320, width - 24);
        left = (width - widthOfPanel) / 2;
        int heightOfPanel = Math.min(invitation == null ? 218 : 128, height - 14);
        top = (height - heightOfPanel) / 2;
        bottom = top + heightOfPanel;
        int footer = bottom - 31;
        addRenderableOnly((gui, x, y, partial) -> {
            VoiceSkin.panel(gui,invitation==null?"panel_invite":"panel_confirm",left-6,top,left+widthOfPanel+6,bottom,0xF01A2232,voice.clientSettings().panelOpacity());
            VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, title, width / 2, top + 11, 0xFFFFFFFF);
            if (invitation != null) {
                var connection = minecraft.getConnection();
                var info = connection == null || invitation.targetPlayer() == null ? null : connection.getPlayerInfo(invitation.targetPlayer());
                String name = info == null ? "—" : info.getProfile().getName();
                VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, text("prompt", name, invitation.group().name()), width / 2, top + 37, 0xFFE3EAF8);
            }
            if (!notice.getString().isEmpty()) VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, notice, width / 2, footer - 13, 0xFFFFD597);
        });
        if (invitation != null) {
            int half = (widthOfPanel - 6) / 2;
            button(text("accept"), left, footer, half, waiting == null, () -> request(
                    GroupPacket.replyInvite(invitation.groupId(), true), invitation.targetPlayer()));
            button(text("decline"), left + half + 6, footer, half, waiting == null, () -> {
                voice.sendGroupRequest(GroupPacket.replyInvite(invitation.groupId(), false));
                onClose();
            });
            return;
        }
        var connection = minecraft.getConnection();
        var group = voice.currentGroup();
        List<Player> players = connection == null || group == null || minecraft.player == null ? List.of() :
                connection.getOnlinePlayers().stream().filter(info -> !group.members().contains(info.getProfile().getId()))
                        .map(info -> new Player(info.getProfile().getId(), info.getProfile().getName()))
                        .sorted(Comparator.comparing(Player::name, String.CASE_INSENSITIVE_ORDER)).toList();
        int perPage = Math.max(1, (footer - (top + 31) - 17) / 22);
        int pages = Math.max(1, (players.size() + perPage - 1) / perPage);
        page = Math.min(page, pages - 1);
        if (players.isEmpty()) addRenderableOnly((gui, x, y, partial) ->
                VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, text("empty"), width / 2, top + 37, 0xFFE3EAF8));
        for (int i = 0; i < perPage && page * perPage + i < players.size(); i++) {
            Player player = players.get(page * perPage + i);
            button(text("send_to", player.name()), left, top + 29 + i * 22, widthOfPanel,
                    waiting == null && voice.supportsGroupInvites() && minecraft.player.getUUID().equals(group.owner()),
                    () -> request(GroupPacket.invite(group.id(), player.id()), player.id()));
        }
        if (pages > 1) {
            button(Component.literal("<"), left, footer, 25, page > 0, () -> { page--; rebuild(); });
            button(Component.literal(">"), left + 29, footer, 25, page + 1 < pages, () -> { page++; rebuild(); });
        }
        button(text("back"), left + widthOfPanel - 93, footer, 93, true, this::onClose);
    }

    private void button(Component name, int x, int y, int width, boolean active, Runnable onClick) {
        addRenderableWidget(VoiceSkin.button(x,y,width,name,onClick)).active = active;
    }

    private void request(GroupPacket packet, UUID target) {
        if (!voice.supportsGroupInvites() || !voice.sendGroupRequest(packet)) return;
        seen = voice.latestGroupUpdate();
        waiting = target == null ? new UUID(0, 0) : target;
        waitingSince = System.nanoTime();
        notice = text("waiting");
        rebuild();
    }

    @Override public void tick() {
        if (minecraft.player == null) { minecraft.setScreen(null); return; }
        if (waiting == null) return;
        GroupPacket update = voice.latestGroupUpdate();
        if (invitation != null && voice.currentGroup() != null && voice.currentGroup().id().equals(invitation.group().id())) {
            onClose();
            return;
        }
        if (update != null && update != seen) {
            seen = update;
            if (update.isError() && update.action() == (invitation == null ? GroupAction.INVITE : GroupAction.INVITE_ACCEPT)) {
                waiting = null;
                notice = Component.literal(update.error());
                rebuild();
                return;
            }
            if (invitation == null && update.action() == GroupAction.INVITE_SENT && waiting.equals(update.targetPlayer())) {
                waiting = null;
                notice = text("sent");
                rebuild();
                return;
            }
        }
        if (System.nanoTime() - waitingSince > 5_000_000_000L) {
            waiting = null;
            notice = text("timeout");
            rebuild();
        }
    }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
