package com.xiaozhi.voice.server;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.protocol.data.PlayerVoiceState;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 转发决策测试。
 *
 * <p>这是整个语音服务最核心也最容易出错的逻辑——
 * 距离、维度、群组、耳语、观战、静音六种条件交织。
 */
class DistanceFilterTest {

    private static final double MAX = 48.0;
    private static final double WHISPER = 24.0;

    // ── 测试替身 ────────────────────────────────────────────

    private static final class FakePlayer implements PlayerView {
        private final UUID uuid;
        private final Vec3 position;
        private final boolean spectator;
        private final boolean online;
        private final String dimension;

        FakePlayer(UUID uuid, Vec3 position, boolean spectator, boolean online, String dimension) {
            this.uuid = uuid;
            this.position = position;
            this.spectator = spectator;
            this.online = online;
            this.dimension = dimension;
        }

        @Override
        public UUID uuid() {
            return uuid;
        }

        @Override
        public Vec3 position() {
            return position;
        }

        @Override
        public boolean isSpectator() {
            return spectator;
        }

        @Override
        public boolean isOnline() {
            return online;
        }

        @Override
        public String dimension() {
            return dimension;
        }

        static FakePlayer at(double x, double y, double z) {
            return new FakePlayer(UUID.randomUUID(), new Vec3(x, y, z), false, true, "minecraft:overworld");
        }

        static FakePlayer at(String dim, double x, double y, double z) {
            return new FakePlayer(UUID.randomUUID(), new Vec3(x, y, z), false, true, dim);
        }

        FakePlayer asSpectator() {
            return new FakePlayer(uuid, position, true, online, dimension);
        }

        FakePlayer offline() {
            return new FakePlayer(uuid, position, spectator, false, dimension);
        }
    }

    private static final PlayerVoiceState NORMAL = PlayerVoiceState.DEFAULT;

    private static DistanceFilter.Decision decide(
            PlayerView speaker, PlayerView listener,
            PlayerVoiceState ss, PlayerVoiceState ls) {
        return decide(speaker, listener, ss, ls, false, false, true);
    }

    private static DistanceFilter.Decision decide(
            PlayerView speaker, PlayerView listener,
            PlayerVoiceState ss, PlayerVoiceState ls,
            boolean whisper, boolean groupOnly, boolean spectatorInteraction) {
        return DistanceFilter.decide(speaker, listener, ss, ls,
                whisper, groupOnly, MAX, WHISPER, spectatorInteraction);
    }

    // ── 距离 ────────────────────────────────────────────────

    @Test
    void closePlayersHearEachOther() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(10, 64, 0);

        DistanceFilter.Decision d = decide(a, b, NORMAL, NORMAL);

        assertTrue(d.send());
        assertEquals(10.0F, d.distance(), 1e-4);
    }

    @Test
    void farPlayersDoNotHear() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(100, 64, 0);

        assertFalse(decide(a, b, NORMAL, NORMAL).send());
    }

    @Test
    void exactlyAtMaxDistanceIsAudible() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(48, 64, 0);

        assertTrue(decide(a, b, NORMAL, NORMAL).send(),
                "正好等于最大距离应可听（边界包含）");
    }

    @Test
    void justBeyondMaxDistanceIsSilent() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(48.01, 64, 0);

        assertFalse(decide(a, b, NORMAL, NORMAL).send());
    }

    @Test
    void distanceIsThreeDimensional() {
        // 水平 3、垂直 4，实际距离 5
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(3, 68, 0);

        assertEquals(5.0F, decide(a, b, NORMAL, NORMAL).distance(), 1e-4);
    }

    // ── 维度 ────────────────────────────────────────────────

    @Test
    void differentDimensionsNeverHear() {
        // 主世界和下界的 x=0 不是同一处，坐标接近也不能互通
        FakePlayer a = FakePlayer.at("minecraft:overworld", 0, 64, 0);
        FakePlayer b = FakePlayer.at("minecraft:the_nether", 0, 64, 0);

        assertFalse(decide(a, b, NORMAL, NORMAL).send(),
                "跨维度不应可听，即使坐标相同");
    }

    @Test
    void nullPositionIsNotAudible() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        PlayerView noPos = new PlayerView() {
            public UUID uuid() {
                return UUID.randomUUID();
            }

            public Vec3 position() {
                return null;
            }

            public boolean isSpectator() {
                return false;
            }

            public boolean isOnline() {
                return true;
            }

            public String dimension() {
                return "minecraft:overworld";
            }
        };

        assertFalse(decide(a, noPos, NORMAL, NORMAL).send(),
                "位置未知（跨维度未加载）不应可听");
    }

    // ── 静音与禁用 ──────────────────────────────────────────

    @Test
    void mutedSpeakerIsSilentToEveryone() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(5, 64, 0);
        PlayerVoiceState muted = new PlayerVoiceState(true, false, false, null);

        assertFalse(decide(a, b, muted, NORMAL).send(), "自己静音了就不该发出去");
    }

    @Test
    void disabledSpeakerIsSilent() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(5, 64, 0);
        PlayerVoiceState disabled = new PlayerVoiceState(false, true, false, null);

        assertFalse(decide(a, b, disabled, NORMAL).send());
    }

    @Test
    void disabledListenerHearsNothing() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(5, 64, 0);
        PlayerVoiceState disabled = new PlayerVoiceState(false, true, false, null);

        assertFalse(decide(a, b, NORMAL, disabled).send());
    }

    @Test
    void mutedListenerStillHears() {
        // 静音是"我不说话"，不是"我不听"
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(5, 64, 0);
        PlayerVoiceState muted = new PlayerVoiceState(true, false, false, null);

        assertTrue(decide(a, b, NORMAL, muted).send(),
                "听者自己静音不影响他听到别人");
    }

    // ── 观战 ────────────────────────────────────────────────

    @Test
    void spectatorExcludedByDefault() {
        FakePlayer speaker = FakePlayer.at(0, 64, 0);
        FakePlayer spectator = FakePlayer.at(5, 64, 0).asSpectator();

        assertFalse(decide(speaker, spectator, NORMAL, NORMAL, false, false, false).send());
    }

    @Test
    void spectatorAllowedWhenConfigured() {
        FakePlayer speaker = FakePlayer.at(0, 64, 0);
        FakePlayer spectator = FakePlayer.at(5, 64, 0).asSpectator();

        assertTrue(decide(speaker, spectator, NORMAL, NORMAL, false, false, true).send());
    }

    @Test
    void spectatorSpeakerExcludedByDefault() {
        FakePlayer spectator = FakePlayer.at(0, 64, 0).asSpectator();
        FakePlayer listener = FakePlayer.at(5, 64, 0);

        assertFalse(decide(spectator, listener, NORMAL, NORMAL, false, false, false).send());
    }

    // ── 耳语 ────────────────────────────────────────────────

    @Test
    void whisperReachesOnlyNearby() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer near = FakePlayer.at(10, 64, 0);
        FakePlayer far = FakePlayer.at(30, 64, 0);

        assertTrue(decide(a, near, NORMAL, NORMAL, true, false, true).send(),
                "耳语应传到 10 格内");
        assertFalse(decide(a, far, NORMAL, NORMAL, true, false, true).send(),
                "耳语不应传到 30 格外（虽在 48 格最大距离内）");
    }

    @Test
    void whisperStateImpliesWhisper() {
        // 玩家长期处于耳语模式时，即使包未标记 whisper 也应按耳语处理
        // （这个判断在 VoiceServer 里做：whisper = packet.whisper || state.whispering）
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(30, 64, 0);
        PlayerVoiceState whispering = new PlayerVoiceState(false, false, true, null);

        // 传入 whisper=true 模拟服务端合并后的结果
        assertFalse(decide(a, b, whispering, NORMAL, true, false, true).send());
    }

    @Test
    void whisperRangeNeverExceedsMaxDistance() {
        // 若配置错误地把耳语距离设成大于最大距离，取较小值
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(40, 64, 0);

        DistanceFilter.Decision d = DistanceFilter.decide(
                a, b, NORMAL, NORMAL, true, false, 48.0, 100.0, true);

        assertTrue(d.send(), "耳语距离大于最大距离时，应受最大距离约束（40 < 48）");
    }

    // ── 群组 ────────────────────────────────────────────────

    @Test
    void groupMembersHearRegardlessOfDistance() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(1000, 64, 0);  // 远超最大距离
        PlayerVoiceState sa = new PlayerVoiceState(false, false, false, "g1");
        PlayerVoiceState sb = new PlayerVoiceState(false, false, false, "g1");

        DistanceFilter.Decision d = decide(a, b, sa, sb, false, true, true);

        assertTrue(d.send(), "同群组应无视距离");
        assertEquals(0F, d.distance(), "群组包距离应为 0（不衰减）");
    }

    @Test
    void groupRangeFiltersByDistanceAndDimensionUnlessUnlimited() {
        FakePlayer source = FakePlayer.at(0, 64, 0);
        FakePlayer edge = FakePlayer.at(5, 64, 0);
        FakePlayer far = FakePlayer.at(6, 64, 0);
        var elsewhere = new FakePlayer(UUID.randomUUID(), new Vec3(0, 64, 0), false, true, "minecraft:the_nether");
        var state = new PlayerVoiceState(false, false, false, "group");
        assertTrue(DistanceFilter.decide(source, edge, state, state, false, true, 48, 24, true, 5).send());
        assertFalse(DistanceFilter.decide(source, far, state, state, false, true, 48, 24, true, 5).send());
        assertFalse(DistanceFilter.decide(source, elsewhere, state, state, false, true, 48, 24, true, 5).send());
        assertTrue(DistanceFilter.decide(source, elsewhere, state, state, false, true, 48, 24, true, 0).send());
    }

    @Test
    void groupPacketDoesNotLeakToNonMembers() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(5, 64, 0);  // 很近
        PlayerVoiceState sa = new PlayerVoiceState(false, false, false, "g1");
        PlayerVoiceState sb = new PlayerVoiceState(false, false, false, "g2");

        assertFalse(decide(a, b, sa, sb, false, true, true).send(),
                "群组包不应发给其他群组成员，即使距离很近");
    }

    @Test
    void groupPacketDoesNotLeakToGrouplessPlayer() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(5, 64, 0);
        PlayerVoiceState sa = new PlayerVoiceState(false, false, false, "g1");

        assertFalse(decide(a, b, sa, NORMAL, false, true, true).send());
    }

    @Test
    void normalPacketStillWorksForGroupMembers() {
        // 群组成员之间说普通（非群组）话时，仍走距离规则
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(100, 64, 0);
        PlayerVoiceState sa = new PlayerVoiceState(false, false, false, "g1");
        PlayerVoiceState sb = new PlayerVoiceState(false, false, false, "g1");

        assertFalse(decide(a, b, sa, sb, false, false, true).send(),
                "普通包不应因为同群组就无视距离");
    }

    // ── 其他 ────────────────────────────────────────────────

    @Test
    void selfIsNeverAudible() {
        UUID id = UUID.randomUUID();
        PlayerView a = new FakePlayer(id, new Vec3(0, 64, 0), false, true, "minecraft:overworld");
        PlayerView same = new FakePlayer(id, new Vec3(0, 64, 0), false, true, "minecraft:overworld");

        assertFalse(decide(a, same, NORMAL, NORMAL).send(), "不该听到自己");
    }

    @Test
    void offlinePlayersAreExcluded() {
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer b = FakePlayer.at(5, 64, 0).offline();

        assertFalse(decide(a, b, NORMAL, NORMAL).send());
        assertFalse(decide(b, a, NORMAL, NORMAL).send());
    }

    @Test
    void allConditionsCombined() {
        // 群组 + 耳语 + 观战者：群组优先，观战者被排除
        FakePlayer a = FakePlayer.at(0, 64, 0);
        FakePlayer spectator = FakePlayer.at(5, 64, 0).asSpectator();
        PlayerVoiceState sa = new PlayerVoiceState(false, false, false, "g1");
        PlayerVoiceState sb = new PlayerVoiceState(false, false, false, "g1");

        assertFalse(decide(a, spectator, sa, sb, true, true, false).send(),
                "观战者被排除的优先级高于同群组");
    }
}
