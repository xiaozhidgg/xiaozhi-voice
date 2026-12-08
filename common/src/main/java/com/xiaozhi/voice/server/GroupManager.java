package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.data.VoiceGroup;
import com.xiaozhi.voice.protocol.packet.GroupRangePacket;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;

/**
 * 语音群组管理。
 *
 * <p>群组内的成员无视距离互相可听（转发逻辑见 {@link DistanceFilter}）。
 * 群组是临时的：服务端重启即全部解散，不落盘——群组本质是"组队聊天"，
 * 不需要跨重启持久化。
 *
 * <p>群组 ID 是 6 位大写字母数字，便于玩家口头分享（"进房间 ABC123"）。
 *
 * <p>密码存 SHA-256 哈希而非明文：即使服务端内存被 dump，
 * 也不会泄漏玩家设置的房间密码（很多人会复用其他地方的密码）。
 */
public class GroupManager {

    /** 群组 ID 长度。6 位在 36^6 ≈ 22 亿空间里足够，且好念。 */
    private static final int ID_LENGTH = 6;
    private static final String ID_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";  // 去掉易混的 I/O/0/1
    /** 群组名长度上限。 */
    private static final int MAX_NAME_LENGTH = 32;

    private final Map<String, GroupEntry> groups = new ConcurrentHashMap<>();
    private final Map<UUID, String> playerGroup = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    private final IntSupplier maxGroupSize;

    public GroupManager(int maxGroupSize) {
        this(() -> maxGroupSize);
    }

    public GroupManager(IntSupplier maxGroupSize) {
        this.maxGroupSize = maxGroupSize;
    }

    /** 内部条目：群组数据 + 密码哈希。 */
    private record GroupEntry(VoiceGroup group, byte[] passwordHash, int range) {
    }

    /**
     * 操作结果。
     *
     * @param success 是否成功
     * @param message 结果说明（失败原因是给玩家看的）
     * @param group   操作后的群组状态，失败时可能为 null
     */
    public record Result(boolean success, String message, VoiceGroup group) {

        static Result ok(String msg, VoiceGroup g) {
            return new Result(true, msg, g);
        }

        static Result fail(String msg) {
            return new Result(false, msg, null);
        }
    }

    // ── 创建 ────────────────────────────────────────────────

    /**
     * 创建群组。
     *
     * @param owner    创建者
     * @param name     群组名（可为空，自动生成）
     * @param password 密码（空串表示无密码）
     * @param open     是否公开（公开群组可被搜索并直接加入）
     */
    public synchronized Result create(UUID owner, String name, String password, boolean open) {
        if (playerGroup.containsKey(owner)) {
            return Result.fail("你已在群组中，请先离开");
        }
        // 不需要额外限制"每人创建数"：playerGroup 已经保证一人只能在一个群组里，
        // 离开时所有权会转移给别人或群组直接解散，所以不可能同时拥有多个群组。

        String cleanName = sanitizeName(name);
        String id = generateId();

        VoiceGroup group = new VoiceGroup(
                id,
                cleanName,
                owner,
                !password.isEmpty(),
                List.of(owner),
                open);

        groups.put(id, new GroupEntry(group, hash(password), GroupRangePacket.UNLIMITED));
        playerGroup.put(owner, id);

        return Result.ok("已创建群组 " + cleanName + "（ID: " + id + "）", group);
    }

    // ── 加入 / 离开 ─────────────────────────────────────────

    public synchronized Result join(UUID player, String groupId, String password) {
        return join(player, groupId, password, false);
    }

    synchronized Result joinInvited(UUID player, String groupId) {
        return join(player, groupId, "", true);
    }

    private Result join(UUID player, String groupId, String password, boolean invited) {
        if (playerGroup.containsKey(player)) {
            return Result.fail("你已在群组中，请先离开");
        }
        GroupEntry entry = groups.get(normalizeId(groupId));
        if (entry == null) {
            return Result.fail("群组不存在: " + groupId);
        }

        VoiceGroup group = entry.group();
        int limit = Math.max(2, maxGroupSize.getAsInt());
        if (group.members().size() >= limit) {
            return Result.fail("群组已满（上限 " + limit + " 人）");
        }
        if (!invited && group.passwordProtected() && !verify(password, entry.passwordHash())) {
            return Result.fail("密码错误");
        }

        List<UUID> members = new ArrayList<>(group.members());
        members.add(player);
        VoiceGroup updated = withMembers(group, members);

        groups.put(group.id(), new GroupEntry(updated, entry.passwordHash(), entry.range()));
        playerGroup.put(player, group.id());

        return Result.ok("已加入群组 " + group.name(), updated);
    }

    public synchronized Result leave(UUID player) {
        String groupId = playerGroup.get(player);
        if (groupId == null) {
            return Result.fail("你不在任何群组中");
        }
        GroupEntry entry = groups.get(groupId);
        if (entry == null) {
            playerGroup.remove(player);
            return Result.fail("群组已不存在");
        }

        VoiceGroup group = entry.group();
        List<UUID> members = new ArrayList<>(group.members());
        members.remove(player);
        playerGroup.remove(player);

        if (members.isEmpty()) {
            // 最后一人离开，解散群组
            groups.remove(groupId);
            return Result.ok("已解散群组 " + group.name(), null);
        }

        // 所有者离开则转移给第一个剩余成员
        UUID newOwner = group.owner().equals(player) ? members.get(0) : group.owner();
        VoiceGroup updated = new VoiceGroup(
                group.id(), group.name(), newOwner, group.passwordProtected(),
                List.copyOf(members), group.open());

        groups.put(groupId, new GroupEntry(updated, entry.passwordHash(), entry.range()));
        return Result.ok("已离开群组 " + group.name(), updated);
    }

    // ── 管理 ────────────────────────────────────────────────

    /** 踢出成员（仅所有者）。 */
    public synchronized Result kick(UUID requester, String groupId, UUID target) {
        GroupEntry entry = groups.get(normalizeId(groupId));
        if (entry == null) {
            return Result.fail("群组不存在");
        }
        VoiceGroup group = entry.group();
        if (!group.owner().equals(requester)) {
            return Result.fail("只有群组创建者才能踢人");
        }
        if (target.equals(requester)) {
            return Result.fail("不能踢自己，请用离开群组");
        }
        if (!group.members().contains(target)) {
            return Result.fail("该玩家不在此群组");
        }

        List<UUID> members = new ArrayList<>(group.members());
        members.remove(target);
        playerGroup.remove(target);

        VoiceGroup updated = withMembers(group, members);
        groups.put(groupId, new GroupEntry(updated, entry.passwordHash(), entry.range()));
        return Result.ok("已踢出玩家", updated);
    }

    /** 转让群主。 */
    public synchronized Result transferOwner(UUID requester, String groupId, UUID newOwner) {
        GroupEntry entry = groups.get(normalizeId(groupId));
        if (entry == null) {
            return Result.fail("群组不存在");
        }
        VoiceGroup group = entry.group();
        if (!group.owner().equals(requester)) {
            return Result.fail("只有群组创建者才能转让");
        }
        if (!group.members().contains(newOwner)) {
            return Result.fail("目标玩家不在此群组");
        }

        VoiceGroup updated = new VoiceGroup(
                group.id(), group.name(), newOwner, group.passwordProtected(),
                group.members(), group.open());
        groups.put(groupId, new GroupEntry(updated, entry.passwordHash(), entry.range()));
        return Result.ok("已转让群主", updated);
    }

    /** 解散群组（仅所有者）。 */
    public synchronized Result disband(UUID requester, String groupId) {
        GroupEntry entry = groups.get(normalizeId(groupId));
        if (entry == null) {
            return Result.fail("群组不存在");
        }
        if (!entry.group().owner().equals(requester)) {
            return Result.fail("只有群组创建者才能解散");
        }
        for (UUID m : entry.group().members()) {
            playerGroup.remove(m);
        }
        groups.remove(entry.group().id());
        return Result.ok("已解散群组 " + entry.group().name(), null);
    }

    // ── 查询 ────────────────────────────────────────────────

    public int range(String groupId) {
        GroupEntry entry = groups.get(normalizeId(groupId));
        return entry == null ? GroupRangePacket.UNLIMITED : entry.range();
    }

    public synchronized boolean setRange(UUID requester, String groupId, int distance) {
        GroupEntry entry = groups.get(normalizeId(groupId));
        if (entry == null || !entry.group().owner().equals(requester) || !GroupRangePacket.valid(distance)) return false;
        groups.put(entry.group().id(), new GroupEntry(entry.group(), entry.passwordHash(), distance));
        return true;
    }

    /** 玩家所在群组，不在群组返回 null。 */
    public VoiceGroup groupOf(UUID player) {
        String id = playerGroup.get(player);
        if (id == null) {
            return null;
        }
        GroupEntry e = groups.get(id);
        return e == null ? null : e.group();
    }

    public VoiceGroup get(String groupId) {
        GroupEntry e = groups.get(normalizeId(groupId));
        return e == null ? null : e.group();
    }

    /** 公开群组列表（可被搜索加入）。 */
    public List<VoiceGroup> publicGroups() {
        List<VoiceGroup> out = new ArrayList<>();
        for (GroupEntry e : groups.values()) {
            if (e.group().open()) {
                out.add(e.group());
            }
        }
        return out;
    }

    /** 全部群组（管理用）。 */
    public List<VoiceGroup> allGroups() {
        List<VoiceGroup> out = new ArrayList<>();
        for (GroupEntry e : groups.values()) {
            out.add(e.group());
        }
        return out;
    }

    public int groupCount() {
        return groups.size();
    }

    /** 玩家离开服务器时清理（自动离开群组）。 */
    public synchronized void onPlayerLeave(UUID player) {
        leave(player);
    }

    // ── 内部 ────────────────────────────────────────────────

    private VoiceGroup withMembers(VoiceGroup group, List<UUID> members) {
        return new VoiceGroup(
                group.id(), group.name(), group.owner(),
                group.passwordProtected(), List.copyOf(members), group.open());
    }

    private String generateId() {
        StringBuilder sb = new StringBuilder(ID_LENGTH);
        for (int i = 0; i < ID_LENGTH; i++) {
            sb.append(ID_CHARS.charAt(random.nextInt(ID_CHARS.length())));
        }
        String id = sb.toString();
        // 极小概率碰撞，撞了就重生成
        return groups.containsKey(id) ? generateId() : id;
    }

    private static String normalizeId(String id) {
        return id == null ? "" : id.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static String sanitizeName(String name) {
        if (name == null || name.isBlank()) {
            return "未命名群组";
        }
        String trimmed = name.trim();
        return trimmed.length() > MAX_NAME_LENGTH
                ? trimmed.substring(0, MAX_NAME_LENGTH)
                : trimmed;
    }

    private static byte[] hash(String password) {
        if (password == null || password.isEmpty()) {
            return new byte[0];
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(password.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    private static boolean verify(String password, byte[] expected) {
        if (expected == null || expected.length == 0) {
            return true;  // 无密码
        }
        return Crypto.constantTimeEquals(hash(password), expected);
    }
}
