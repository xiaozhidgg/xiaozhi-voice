package com.xiaozhi.voice.server;

import com.xiaozhi.voice.protocol.data.VoiceGroup;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 群组管理测试。 */
class GroupManagerTest {

    private static GroupManager manager() {
        return new GroupManager(16);
    }

    // ── 创建 ────────────────────────────────────────────────

    @Test
    void createSucceeds() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();

        GroupManager.Result r = m.create(owner, "小队", "", false);

        assertTrue(r.success(), r.message());
        assertNotNull(r.group());
        assertEquals("小队", r.group().name());
        assertEquals(owner, r.group().owner());
        assertEquals(1, r.group().members().size());
        assertFalse(r.group().passwordProtected());
    }

    @Test
    void createdIdIsSixCharsAndReadable() {
        GroupManager m = manager();
        GroupManager.Result r = m.create(UUID.randomUUID(), "x", "", false);

        String id = r.group().id();
        assertEquals(6, id.length(), "ID 应为 6 位便于口头分享");
        // 不含易混字符
        assertFalse(id.contains("I"));
        assertFalse(id.contains("O"));
        assertFalse(id.contains("0"));
        assertFalse(id.contains("1"));
    }

    @Test
    void emptyNameGetsDefault() {
        GroupManager m = manager();
        GroupManager.Result r = m.create(UUID.randomUUID(), "   ", "", false);
        assertEquals("未命名群组", r.group().name());
    }

    @Test
    void longNameIsTruncated() {
        GroupManager m = manager();
        String longName = "名".repeat(100);
        GroupManager.Result r = m.create(UUID.randomUUID(), longName, "", false);
        assertEquals(32, r.group().name().length(), "群组名应截断到 32 字符");
    }

    @Test
    void cannotCreateWhileInGroup() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        m.create(owner, "a", "", false);

        GroupManager.Result r = m.create(owner, "b", "", false);
        assertFalse(r.success());
        assertTrue(r.message().contains("已在群组"));
    }

    // ── 加入 ────────────────────────────────────────────────

    @Test
    void joinWithoutPassword() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);

        GroupManager.Result r = m.join(other, created.group().id(), "");

        assertTrue(r.success(), r.message());
        assertEquals(2, r.group().members().size());
        assertTrue(r.group().members().contains(other));
    }

    @Test
    void joinWithCorrectPassword() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "secret", false);

        assertTrue(created.group().passwordProtected(), "设了密码应标记为受保护");
        assertTrue(m.join(other, created.group().id(), "secret").success());
    }

    @Test
    void joinWithWrongPasswordFails() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "secret", false);

        GroupManager.Result r = m.join(UUID.randomUUID(), created.group().id(), "wrong");

        assertFalse(r.success());
        assertTrue(r.message().contains("密码"));
    }

    @Test
    void joinWithEmptyPasswordOnProtectedGroupFails() {
        GroupManager m = manager();
        GroupManager.Result created = m.create(UUID.randomUUID(), "a", "secret", false);

        assertFalse(m.join(UUID.randomUUID(), created.group().id(), "").success());
    }

    @Test
    void joinNonexistentGroupFails() {
        GroupManager m = manager();
        GroupManager.Result r = m.join(UUID.randomUUID(), "ZZZZZZ", "");
        assertFalse(r.success());
        assertTrue(r.message().contains("不存在"));
    }

    @Test
    void joinFullGroupFails() {
        GroupManager m = new GroupManager(2);  // 上限 2 人
        UUID owner = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);

        assertTrue(m.join(UUID.randomUUID(), created.group().id(), "").success());

        GroupManager.Result r = m.join(UUID.randomUUID(), created.group().id(), "");
        assertFalse(r.success());
        assertTrue(r.message().contains("已满"));
    }

    @Test
    void groupIdIsCaseInsensitive() {
        GroupManager m = manager();
        GroupManager.Result created = m.create(UUID.randomUUID(), "a", "", false);
        String id = created.group().id();

        GroupManager.Result r = m.join(UUID.randomUUID(), id.toLowerCase(java.util.Locale.ROOT), "");
        assertTrue(r.success(), "输入小写 ID 也应能加入");
    }

    @Test
    void cannotJoinTwoGroups() {
        GroupManager m = manager();
        UUID p = UUID.randomUUID();
        GroupManager.Result g1 = m.create(UUID.randomUUID(), "a", "", false);
        GroupManager.Result g2 = m.create(UUID.randomUUID(), "b", "", false);

        m.join(p, g1.group().id(), "");
        GroupManager.Result r = m.join(p, g2.group().id(), "");

        assertFalse(r.success());
        assertTrue(r.message().contains("已在群组"));
    }

    // ── 离开 ────────────────────────────────────────────────

    @Test
    void leaveRemovesFromGroup() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(other, created.group().id(), "");

        GroupManager.Result r = m.leave(other);

        assertTrue(r.success());
        assertFalse(r.group().members().contains(other));
        assertNull(m.groupOf(other));
    }

    @Test
    void lastMemberLeavingDisbandsGroup() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        String id = created.group().id();

        m.leave(owner);

        assertNull(m.get(id), "最后一人离开应解散群组");
        assertEquals(0, m.groupCount());
    }

    @Test
    void ownerLeavingTransfersOwnership() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(other, created.group().id(), "");

        GroupManager.Result r = m.leave(owner);

        assertTrue(r.success());
        assertEquals(other, r.group().owner(), "群主离开应转移给剩余成员");
    }

    @Test
    void leaveWithoutGroupFails() {
        assertFalse(manager().leave(UUID.randomUUID()).success());
    }

    // ── 踢人与转让 ──────────────────────────────────────────

    @Test
    void ownerCanKick() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(other, created.group().id(), "");

        GroupManager.Result r = m.kick(owner, created.group().id(), other);

        assertTrue(r.success());
        assertFalse(r.group().members().contains(other));
        assertNull(m.groupOf(other), "被踢者应失去群组归属");
    }

    @Test
    void nonOwnerCannotKick() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(member, created.group().id(), "");
        m.join(target, created.group().id(), "");

        GroupManager.Result r = m.kick(member, created.group().id(), target);

        assertFalse(r.success());
        assertTrue(r.message().contains("创建者"));
    }

    @Test
    void cannotKickSelf() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);

        assertFalse(m.kick(owner, created.group().id(), owner).success());
    }

    @Test
    void transferOwnerWorks() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(other, created.group().id(), "");

        GroupManager.Result r = m.transferOwner(owner, created.group().id(), other);

        assertTrue(r.success());
        assertEquals(other, r.group().owner());
    }

    @Test
    void nonOwnerCannotTransfer() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(member, created.group().id(), "");

        assertFalse(m.transferOwner(member, created.group().id(), member).success());
    }

    @Test
    void disbandRemovesEveryone() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(other, created.group().id(), "");

        assertTrue(m.disband(owner, created.group().id()).success());

        assertNull(m.get(created.group().id()));
        assertNull(m.groupOf(owner));
        assertNull(m.groupOf(other), "解散后所有成员都应失去归属");
    }

    @Test
    void nonOwnerCannotDisband() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(member, created.group().id(), "");

        assertFalse(m.disband(member, created.group().id()).success());
    }

    // ── 查询 ────────────────────────────────────────────────

    @Test
    void publicGroupsListed() {
        GroupManager m = manager();
        m.create(UUID.randomUUID(), "公开", "", true);
        m.create(UUID.randomUUID(), "私密", "", false);

        assertEquals(1, m.publicGroups().size());
        assertEquals("公开", m.publicGroups().get(0).name());
    }

    @Test
    void allGroupsIncludesPrivate() {
        GroupManager m = manager();
        m.create(UUID.randomUUID(), "公开", "", true);
        m.create(UUID.randomUUID(), "私密", "", false);

        assertEquals(2, m.allGroups().size());
    }

    @Test
    void groupOfReturnsNullWhenNotInGroup() {
        assertNull(manager().groupOf(UUID.randomUUID()));
    }

    @Test
    void onPlayerLeaveCleansUp() {
        GroupManager m = manager();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        GroupManager.Result created = m.create(owner, "a", "", false);
        m.join(other, created.group().id(), "");

        m.onPlayerLeave(other);

        assertNull(m.groupOf(other));
        assertEquals(1, m.get(created.group().id()).members().size());
    }

    // ── 隔离性 ──────────────────────────────────────────────

    @Test
    void groupsAreIndependent() {
        GroupManager m = manager();
        GroupManager.Result g1 = m.create(UUID.randomUUID(), "一号", "", false);
        GroupManager.Result g2 = m.create(UUID.randomUUID(), "二号", "", false);

        assertFalse(g1.group().id().equals(g2.group().id()), "群组 ID 必须唯一");

        UUID p = UUID.randomUUID();
        m.join(p, g1.group().id(), "");

        assertEquals(g1.group().id(), m.groupOf(p).id());
        assertEquals(1, m.get(g2.group().id()).members().size(),
                "加入一个群组不该影响另一个");
    }

    @Test
    void passwordNotStoredInPlaintext() {
        // 行为验证：GroupManager 内部存 SHA-256，VoiceGroup 只记录"是否受保护"
        GroupManager m = manager();
        GroupManager.Result created = m.create(UUID.randomUUID(), "a", "mySecret123", false);

        assertTrue(created.group().passwordProtected());
        // VoiceGroup 结构里根本没有密码字段，从设计上就不可能泄漏
        assertFalse(created.group().toString().contains("mySecret123"),
                "群组对象不该包含明文密码");
    }

    @Test
    void emptyPasswordMeansUnprotected() {
        GroupManager m = manager();
        GroupManager.Result created = m.create(UUID.randomUUID(), "a", "", false);
        assertFalse(created.group().passwordProtected());
    }
}
