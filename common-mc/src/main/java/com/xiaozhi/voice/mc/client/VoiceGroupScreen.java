package com.xiaozhi.voice.mc.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.xiaozhi.voice.client.ClientManager;
import com.xiaozhi.voice.protocol.data.VoiceGroup;
import com.xiaozhi.voice.protocol.packet.GroupAction;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import com.xiaozhi.voice.protocol.packet.GroupRangePacket;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 原生 Minecraft 群组界面；三种加载器共用，不经过聊天指令。 */
public final class VoiceGroupScreen extends Screen {
    private static final String KEY = "screen.xiaozhi_voice.groups.";
    private static final int ROW = 24;
    private static final int MAX_PANEL_HEIGHT = 226;
    private static final long RESPONSE_TIMEOUT_NANOS = 5_000_000_000L;

    private enum View { HOME, PUBLIC, CREATE, JOIN, CONFIRM }

    private final ClientManager voice;
    private final UUID self;
    private View view = View.HOME;
    private VoiceGroup current;
    private List<VoiceGroup> groups = List.of();
    private GroupPacket seenList, seenUpdate, pending;
    private long listSince, pendingSince;
    private boolean listLoaded;
    private Component listError;
    private GroupPacket confirmation;
    private Component confirmationText;
    private Component notice;
    private int noticeColor;
    private String input = "", password = "";
    private boolean open = true;
    private int page, pageCount, top, bottom, left, panelWidth, rowTop, footer;
    private boolean ready;
    private boolean showSettings;
    private String rangeGroup = "";
    private int groupRange;
    private boolean rangeLoaded;
    private long rangeSaveAt;
    private GroupRangePacket seenRange;

    private VoiceGroupScreen(ClientManager voice, UUID self) {
        super(text("title"));
        this.voice = voice;
        this.self = self;
        current = voice.currentGroup();
        seenList = voice.latestGroupList();
        seenUpdate = voice.latestGroupUpdate();
    }

    public static KeyMapping createKeyMapping() {
        return new KeyMapping("key.xiaozhi_voice.groups", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_G, "category.xiaozhi_voice");
    }

    /** 各加载器在客户端 tick 结束时调用；只从游戏画面打开，不抢占其他界面。 */
    public static void handleKey(Minecraft mc, KeyMapping key, ClientManager voice) {
        VoiceQuickControls.handle(mc, voice);
        if (voice != null && mc.player != null) {
            GroupPacket invite = voice.takeIncomingInvite();
            if (invite != null && invite.group() != null) {
                var previous = mc.screen instanceof net.minecraft.client.gui.screens.ChatScreen ? null : mc.screen;
                mc.setScreen(new VoiceInviteScreen(previous, voice, invite));
                return;
            }
        }
        if (key == null || !key.consumeClick()) return;
        while (key.consumeClick()) { /* 丢弃同一 tick 内多次按下。 */ }
        if (mc.screen == null && mc.player != null && voice != null) {
            mc.setScreen(new VoiceGroupScreen(voice, mc.player.getUUID()));
        }
    }

    @Override
    protected void init() {
        if (voice.groupMenuReady() && !ready) {
            ready = true;
            requestList();
        }
        syncRange();
        rebuild();
    }

    @Override
    public void tick() {
        if (minecraft.player == null) {
            onClose();
            return;
        }
        boolean redraw = false;
        boolean nowReady = voice.groupMenuReady();
        if (ready != nowReady) {
            ready = nowReady;
            if (ready) {
                requestList();
            } else {
                listSince = 0;
                listLoaded = false;
                listError = null;
                groups = List.of();
            }
            redraw = true;
        }
        var update = voice.latestGroupUpdate();
        var nextGroup = voice.currentGroup();
        boolean changed = !Objects.equals(current, nextGroup);
        current = nextGroup;
        if (update != null && update != seenUpdate) {
            seenUpdate = update;
            if (update.isError() && pending != null && update.action() == pending.action()) {
                pending = null;
                show(Component.literal(update.error()), 0xFFFFAAAA);
                redraw = true;
            } else if (!update.isError() && pending != null && completed(pending)) {
                pending = null;
                backHome();
                show(text("saved"), 0xFFAAFFAA);
                requestList();
                redraw = true;
            }
        }
        if (changed) {
            // 群主变更、被踢、解散或成员退出时同步界面，不重置正在输入的表单。
            if (view == View.HOME || view == View.PUBLIC) page = 0;
            if (externalListVisible() && listSince == 0) requestList();
            redraw = true;
        }
        var list = voice.latestGroupList();
        if (list != null && list != seenList) {
            seenList = list;
            listSince = 0;
            listLoaded = !list.isError();
            listError = list.isError() ? Component.literal(list.error()) : null;
            groups = listLoaded ? list.groups() : List.of();
            redraw |= externalListVisible();
        }
        long now = System.nanoTime();
        if (pending != null && now - pendingSince > RESPONSE_TIMEOUT_NANOS) {
            pending = null;
            show(text("timeout"), 0xFFFFAAAA);
            redraw = true;
        }
        if (listSince != 0 && now - listSince > RESPONSE_TIMEOUT_NANOS) {
            listSince = 0;
            listLoaded = false;
            groups = List.of();
            listError = text("timeout");
            redraw |= externalListVisible();
        }
        redraw |= syncRange();
        if (rangeSaveAt != 0 && now >= rangeSaveAt) submitRange();
        if (redraw || showSettings != canOpenSettings()) rebuild();
    }

    private boolean syncRange() {
        String id = current != null && voice.supportsGroupRange() ? current.id() : "";
        boolean changed = !id.equals(rangeGroup);
        if (changed) {
            rangeGroup = id;
            groupRange = 0;
            rangeLoaded = false;
            rangeSaveAt = 0;
            seenRange = null;
            if (!id.isEmpty()) voice.requestGroupRange(id, null);
        }
        var response = voice.latestGroupRange();
        if (response != null && response != seenRange && id.equals(response.groupId())) {
            seenRange = response;
            if (rangeSaveAt == 0 && GroupRangePacket.valid(response.distance())) {
                rangeLoaded = true;
                groupRange = response.distance();
                if (!response.error().isEmpty()) show(Component.literal(response.error()), 0xFFFFAAAA);
                changed = true;
            }
        }
        return changed;
    }

    private void submitRange() {
        if (rangeSaveAt != 0 && voice.currentGroup() != null && rangeGroup.equals(voice.currentGroup().id())
                && self.equals(voice.currentGroup().owner())) voice.requestGroupRange(rangeGroup, groupRange);
        rangeSaveAt = 0;
    }

    @Override public void removed() { submitRange(); }

    private final class GroupDistanceSlider extends VoiceSkin.Slider {
        private static final int STEPS = GroupRangePacket.MAX - GroupRangePacket.MIN + 1;
        GroupDistanceSlider(int x, int y, int w) {
            super(x, y, w, 20, Component.empty(), groupRange == 0 ? 1.0 : (groupRange - GroupRangePacket.MIN) / (double) STEPS);
            updateMessage();
        }
        private int distance() {
            int step = (int) Math.round(value * STEPS);
            return step == STEPS ? GroupRangePacket.UNLIMITED : GroupRangePacket.MIN + step;
        }
        @Override protected void updateMessage() {
            setMessage(!rangeLoaded ? text("range_loading") : text("receive_range",
                    distance() == 0 ? text("range_unlimited") : text("range_blocks", distance())));
        }
        @Override protected void applyValue() {
            if (rangeLoaded && distance() != groupRange) {
                groupRange = distance();
                rangeSaveAt = System.nanoTime() + 350_000_000L;
            }
        }
    }

    private boolean completed(GroupPacket request) {
        return switch (request.action()) {
            case CREATE -> current != null && self.equals(current.owner());
            case JOIN -> current != null && request.groupId().equalsIgnoreCase(current.id());
            case LEAVE, DISBAND -> current == null;
            case KICK -> current != null && request.groupId().equals(current.id())
                    && !current.members().contains(request.targetPlayer());
            default -> false;
        };
    }

    private void requestList() {
        if (voice.sendGroupRequest(GroupPacket.list())) {
            listSince = System.nanoTime();
            listError = null;
        }
    }

    private void submit(GroupPacket request) {
        if (pending != null) return;
        if (voice.sendGroupRequest(request)) {
            pending = request;
            pendingSince = System.nanoTime();
            show(text("sending"), 0xFFD1D9EB);
        }
        rebuild();
    }

    private void show(Component message, int color) {
        notice = message;
        noticeColor = color;
    }

    private void backHome() {
        view = View.HOME;
        confirmation = null;
        input = "";
        password = "";
        page = 0;
        notice = null;
    }

    private void openForm(View form, String id) {
        view = form;
        notice = null;
        input = id;
        password = "";
        open = true;
        rebuild();
    }

    private void confirm(GroupPacket request, Component message) {
        confirmation = request;
        confirmationText = message;
        view = View.CONFIRM;
        notice = null;
        rebuild();
    }

    private boolean externalListVisible() {
        return view == View.PUBLIC || (view == View.HOME && current == null);
    }

    private boolean canOpenSettings() {
        return minecraft.player != null && minecraft.player.hasPermissions(2) && voice.supportsAdminConfig();
    }

    private void rebuild() {
        showSettings = canOpenSettings();
        setFocused(null);
        clearWidgets();
        panelWidth = Math.min(344, width - 20);
        left = (width - panelWidth) / 2;
        int panelHeight = Math.min(MAX_PANEL_HEIGHT, height - 10);
        top = (height - panelHeight) / 2;
        bottom = top + panelHeight;
        footer = bottom - 37;
        rowTop = top + 53;
        // Screen 先处理原版背景，再依注册顺序绘制装饰及控件；装饰不参与焦点或点击。
        addRenderableOnly((gui, x, y, tick) -> drawPanel(gui));
        switch (view) {
            case HOME, PUBLIC -> buildHome();
            case CREATE, JOIN -> buildForm();
            case CONFIRM -> buildConfirmation();
        }
    }

    private void buildHome() {
        int half = (panelWidth - 6) / 2;
        int second = left + half + 6;
        int footerWidth = showSettings ? (panelWidth - 12) / 4 : (panelWidth - 8) / 3;
        boolean canSend = ready && pending == null;
        int actionsY = top + 25;
        if (externalListVisible()) {
            if (current == null) {
                button(text("create"), left, actionsY, half, canSend, () -> openForm(View.CREATE, ""));
                button(text("join_id"), second, actionsY, half, canSend, () -> openForm(View.JOIN, ""));
            } else {
                button(text("my_group"), left, actionsY, half, true, () -> { backHome(); rebuild(); });
            }
            buildList(groups.size(), (index, y) -> {
                VoiceGroup group = groups.get(index);
                Component label = text("public_row", group.name(), group.id(), group.members().size(),
                        group.passwordProtected() ? text("locked") : Component.empty());
                button(shorten(label, panelWidth - 12), left, y, panelWidth, canSend && current == null,
                        () -> openForm(View.JOIN, group.id()));
            });
            button(text("refresh"), left, footer, footerWidth, ready && listSince == 0, () -> {
                notice = null;
                requestList();
                rebuild();
            });
        } else {
            VoiceGroup group = current;
            boolean owner = self.equals(group.owner());
            boolean invite = owner && voice.supportsGroupInvites();
            int gap = 4;
            int third = invite ? (panelWidth - 3 * gap) / 4 : (panelWidth - 2 * gap) / 3;
            button(text("copy_id"), left, actionsY, third, true, () -> {
                minecraft.keyboardHandler.setClipboard(group.id());
                show(text("copied", group.id()), 0xFFAAFFAA);
            });
            if (invite) button(VoiceInviteScreen.text("title"), left + third + gap, actionsY, third, canSend,
                    () -> minecraft.setScreen(new VoiceInviteScreen(this, voice, null)));
            int offset = invite ? 2 : 1;
            button(text("leave"), left + (third + gap) * offset, actionsY, third, canSend,
                    () -> confirm(GroupPacket.leave(), text("confirm_leave")));
            button(text("disband"), left + (third + gap) * (offset + 1), actionsY, third, canSend && owner,
                    () -> confirm(GroupPacket.disband(group.id()), text("confirm_disband")));
            if (voice.supportsGroupRange()) {
                var slider = addRenderableWidget(new GroupDistanceSlider(left, rowTop, panelWidth));
                slider.active = canSend && owner && rangeLoaded;
                rowTop += ROW;
            }
            buildList(group.members().size(), (index, y) -> {
                UUID player = group.members().get(index);
                String name = playerName(player);
                boolean other = !self.equals(player);
                boolean canKick = owner && other;
                int muteX = left + panelWidth - (canKick ? 132 : 64);
                int nameWidth = other ? muteX-left-4 : panelWidth;
                Component label = player.equals(group.owner()) ? text("owner_row", name) : Component.literal(name);
                button(shorten(label, nameWidth - 12),left,y,nameWidth,false,() -> {});
                if (other) button(VoiceHudEditScreen.text(voice.isLocalMuted(player)?"unmute_player":"mute_player"),muteX,y,64,true,() -> {
                    voice.setLocalMuted(player,!voice.isLocalMuted(player));rebuild();
                });
                if (canKick) button(text("kick"),left+panelWidth-64,y,64,canSend,
                        () -> confirm(GroupPacket.kick(group.id(),player),text("confirm_kick",name)));
            });
            button(text("public"), left, footer, footerWidth, ready, () -> {
                view = View.PUBLIC;
                page = 0;
                notice = null;
                requestList();
                rebuild();
            });
        }
        button(VoiceClientSettingsScreen.text("title"), left + footerWidth + 4, footer, footerWidth, true,
                () -> minecraft.setScreen(new VoiceClientSettingsScreen(this, voice)));
        if (showSettings) {
            button(VoiceConfigScreen.text("title"), left + 2 * (footerWidth + 4), footer, footerWidth, true,
                    () -> minecraft.setScreen(new VoiceConfigScreen(this, voice)));
        }
        button(text("close"), left + panelWidth - footerWidth, footer, footerWidth, true, this::onClose);
    }

    @FunctionalInterface
    private interface ListRow { void build(int index, int y); }

    private void buildList(int count, ListRow row) {
        int perPage = Math.max(1, (footer - rowTop - 30) / ROW);
        pageCount = Math.max(1, (count + perPage - 1) / perPage);
        page = Math.min(page, pageCount - 1);
        for (int i = 0; i < perPage && page * perPage + i < count; i++) {
            row.build(page * perPage + i, rowTop + i * ROW);
        }
        if (pageCount > 1) {
            button(Component.literal("<"), left, footer - 23, 28, page > 0,
                    () -> { page--; rebuild(); });
            button(Component.literal(">"), left + panelWidth - 28, footer - 23, 28, page + 1 < pageCount,
                    () -> { page++; rebuild(); });
        }
    }

    private void buildForm() {
        boolean create = view == View.CREATE;
        boolean editable = ready && pending == null && current == null;
        int formTop = Math.max(top + 23, height / 2 - 55);
        EditBox primary = field(text(create ? "name" : "id"), formTop, create ? 32 : 6, input, false);
        EditBox secret = field(text("password_optional"), formTop + 26, 64, password, true);
        primary.setEditable(editable);
        secret.setEditable(editable);
        int half = (panelWidth - 6) / 2;
        Button send = button(text(create ? "create" : "join"), left, footer, half, editable, () -> {
            String value = input.trim();
            submit(create ? GroupPacket.create(value, password, open)
                    : GroupPacket.join(value, password));
        });
        send.active = editable && validInput(create);
        primary.setResponder(value -> {
            input = value;
            send.active = editable && validInput(create);
        });
        secret.setResponder(value -> password = value);
        if (create) {
            Button visibility = addRenderableWidget(VoiceSkin.button(left,formTop+52,panelWidth,
                    text(open ? "visibility_public" : "visibility_private"), () -> { open = !open; rebuild(); }));
            visibility.active = editable;
        }
        button(text("back"), left + half + 6, footer, half, pending == null,
                () -> { backHome(); rebuild(); });
        if (editable) setInitialFocus(create || input.isEmpty() ? primary : secret);
    }

    private boolean validInput(boolean create) {
        return create ? !input.isBlank() : input.matches("[A-Za-z0-9]{6}");
    }

    private EditBox field(Component label, int y, int limit, String initial, boolean masked) {
        EditBox box;
        if (masked) {
            box = new EditBox(font, left, y, panelWidth, 20, label) {
                @Override
                public void updateWidgetNarration(NarrationElementOutput output) {
                    output.add(NarratedElementType.TITLE, getMessage());
                }

                @Override
                public boolean keyPressed(int key, int scanCode, int modifiers) {
                    return Screen.isCopy(key) || Screen.isCut(key) || super.keyPressed(key, scanCode, modifiers);
                }
            };
            box.setFormatter((value, offset) -> FormattedCharSequence.forward("*".repeat(value.length()), Style.EMPTY));
        } else {
            box = new EditBox(font, left, y, panelWidth, 20, label);
        }
        box.setMaxLength(limit);
        box.setHint(label);
        box.setValue(initial);
        return addRenderableWidget(box);
    }

    private void buildConfirmation() {
        int half = (panelWidth - 6) / 2;
        boolean allowed = current != null && (confirmation.action() == GroupAction.LEAVE
                || (self.equals(current.owner()) && current.id().equals(confirmation.groupId())
                && (confirmation.action() != GroupAction.KICK || current.members().contains(confirmation.targetPlayer()))));
        button(text("confirm"), left, footer, half, ready && pending == null && allowed,
                () -> submit(confirmation));
        button(text("back"), left + half + 6, footer, half, pending == null,
                () -> { backHome(); rebuild(); });
    }

    private Button button(Component label, int x, int y, int w, boolean active, Runnable press) {
        Button button = addRenderableWidget(VoiceSkin.button(x,y,w,label,press));
        button.active = active;
        return button;
    }

    private String playerName(UUID id) {
        var connection = minecraft.getConnection();
        var player = connection == null ? null : connection.getPlayerInfo(id);
        if (player != null) return player.getProfile().getName();
        return id.toString();
    }

    private Component shorten(Component label, int space) {
        String plain = label.getString();
        return font.width(plain) <= space ? label
                : Component.literal(font.plainSubstrByWidth(plain, Math.max(0, space - font.width("…"))) + "…");
    }

    private void drawPanel(GuiGraphics gui) {
        gui.fill(0, 0, width, height, 0x660B0E14);
        VoiceSkin.panel(gui,"panel_group",left-5,top,left+panelWidth+5,bottom,0xF31D2533,voice.clientSettings().panelOpacity());
        Component heading = switch (view) {
            case HOME -> current == null ? title : text("group_title", current.name(), current.id());
            case PUBLIC -> text("public");
            case CREATE -> text("create");
            case JOIN -> text("join");
            case CONFIRM -> text("title");
        };
        VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, shorten(heading, panelWidth), width / 2, top + 10, 0xFFFFFFFF);
        if (view == View.CONFIRM) {
            VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, shorten(confirmationText, panelWidth), width / 2, height / 2 - 5, 0xFFFFFFFF);
        }
        if (view == View.HOME || view == View.PUBLIC) {
            if (pageCount > 1) VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, (page + 1) + " / " + pageCount,
                    width / 2, footer - 17, 0xFFD1D9EB);
            if (externalListVisible() && groups.isEmpty()) {
                Component message = !ready ? text("unavailable") : listError != null ? listError
                        : listLoaded && listSince == 0 ? text("empty") : text("loading");
                VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, shorten(message, panelWidth), width / 2, rowTop + 6,
                        listError != null ? 0xFFFFAAAA : 0xFFD1D9EB);
            }
        }
        if (notice != null) VoiceSkin.panelCentered(gui,voice.clientSettings().panelOpacity(),font, shorten(notice, panelWidth), width / 2, bottom - 12,
                noticeColor);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static Component text(String key, Object... args) {
        return Component.translatable(KEY + key, args);
    }
}
