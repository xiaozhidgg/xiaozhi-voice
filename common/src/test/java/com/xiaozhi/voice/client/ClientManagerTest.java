package com.xiaozhi.voice.client;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.server.PlayerView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 客户端管理器状态机测试。
 *
 * <p>音频设备在 CI 上可能不可用，{@link ClientManager#initialize()} 会走失败分支
 * 并留下 audioEngine = null，此时状态机逻辑仍可完整验证——
 * 这正是把音频与状态机解耦的价值。
 */
class ClientManagerTest {

    private FakeEnv env;
    private ClientManager manager;

    @BeforeEach
    void setUp() {
        env = new FakeEnv();
        manager = new ClientManager(env, env.localId);
    }

    // ── 初始状态 ────────────────────────────────────────────

    @Test
    void startsDisconnected() {
        assertEquals(ClientManager.State.DISCONNECTED, manager.state());
        assertFalse(manager.isTalking());
        assertFalse(manager.isWhispering());
    }

    @Test
    void noConfigBeforeHandshake() {
        assertNull(manager.config());
    }

    // ── 握手 ────────────────────────────────────────────────

    @Test
    void versionMismatchIsRejected() {
        manager.onWelcome(new WelcomePacket(999, 24454, "", false));

        assertEquals(ClientManager.State.FAILED, manager.state());
        assertTrue(env.errors.stream().anyMatch(e -> e.contains("版本")),
                "应提示版本不兼容，实际: " + env.errors);
    }

    @Test
    void welcomeWithEmptyHostUsesMcAddress() {
        manager.onWelcome(new WelcomePacket(Protocol.VERSION, 25565, "", false));

        // 缺密钥，还不能连，但不应报错
        assertTrue(env.errors.isEmpty(), "缺密钥时应静默等待，实际: " + env.errors);
    }

    @Test
    void welcomeWithExplicitHostIsAccepted() {
        manager.onWelcome(new WelcomePacket(Protocol.VERSION, 25565, "voice.example.com", false));

        assertTrue(env.errors.isEmpty());
    }

    @Test
    void secretAloneDoesNotConnect() {
        // 只有密钥没有地址，不应该连
        manager.onSecret(new SecretPacket(new byte[16]));
        assertEquals(ClientManager.State.DISCONNECTED, manager.state());
    }

    // ── 配置 ────────────────────────────────────────────────

    @Test
    void configIsStored() {
        ConfigSnapshot snap = snapshot(24454, 48.0);
        manager.onConfig(new ConfigPacket(snap));

        assertNotNull(manager.config());
        assertEquals(snap, manager.config());
    }

    @Test
    void configUpdateReplacesOld() {
        manager.onConfig(new ConfigPacket(snapshot(24454, 48.0)));
        ConfigSnapshot updated = snapshot(24454, 96.0);
        manager.onConfig(new ConfigPacket(updated));

        assertEquals(96.0, manager.config().maxVoiceDistance());
    }

    @Test
    void portChangeTriggersNotice() {
        manager.onConfig(new ConfigPacket(snapshot(24454, 48.0)));
        manager.onConfig(new ConfigPacket(snapshot(25565, 48.0)));

        assertTrue(env.messages.stream().anyMatch(m -> m.contains("重连")),
                "端口变更应提示重连，实际: " + env.messages);
    }

    @Test
    void distanceChangeDoesNotTriggerReconnect() {
        manager.onConfig(new ConfigPacket(snapshot(24454, 48.0)));
        manager.onConfig(new ConfigPacket(snapshot(24454, 96.0)));

        assertTrue(env.messages.stream().noneMatch(m -> m.contains("重连")),
                "只改距离不该触发重连，实际: " + env.messages);
    }

    // ── 错误 ────────────────────────────────────────────────

    @Test
    void versionErrorPacketSetsFailed() {
        manager.onError(ErrorPacket.of(ErrorPacket.ErrorCode.VERSION_MISMATCH, "版本不符"));

        assertEquals(ClientManager.State.FAILED, manager.state());
        assertTrue(env.errors.stream().anyMatch(e -> e.contains("版本不符")));
    }

    @Test
    void authErrorPacketSetsFailed() {
        manager.onError(ErrorPacket.of(ErrorPacket.ErrorCode.AUTH_FAILED, "认证失败"));
        assertEquals(ClientManager.State.FAILED, manager.state());
    }

    @Test
    void nonFatalErrorKeepsState() {
        manager.onError(ErrorPacket.of(ErrorPacket.ErrorCode.OTHER, "提示信息"));

        // 非致命错误只提示，不改变状态
        assertEquals(ClientManager.State.DISCONNECTED, manager.state());
        assertTrue(env.errors.stream().anyMatch(e -> e.contains("提示信息")));
    }

    // ── 生命周期 ────────────────────────────────────────────

    @Test
    void tickWithoutPlayerDoesNothing() {
        env.localPlayer = null;
        manager.tick();  // 不应抛异常
        assertEquals(ClientManager.State.DISCONNECTED, manager.state());
    }

    @Test
    void shutdownResetsState() {
        manager.onConfig(new ConfigPacket(snapshot(24454, 48.0)));
        manager.shutdown();

        assertEquals(ClientManager.State.DISCONNECTED, manager.state());
    }

    // ── 本地静音 ────────────────────────────────────────────

    @Test
    void localMuteIsTracked() {
        UUID other = UUID.randomUUID();
        assertFalse(manager.isLocalMuted(other));

        manager.setLocalMuted(other, true);
        assertTrue(manager.isLocalMuted(other));

        manager.setLocalMuted(other, false);
        assertFalse(manager.isLocalMuted(other));
    }

    // ── 辅助 ────────────────────────────────────────────────

    private static ConfigSnapshot snapshot(int port, double maxDist) {
        return new ConfigSnapshot(
                Protocol.VERSION, port, "", maxDist, 24.0, -1.0,
                "VOIP", 1275, true, true, 1000, false, false, true,
                "LINEAR", "PUSH_TO_TALK");
    }

    /** 测试环境。 */
    private static final class FakeEnv implements ClientEnvironment {
        final UUID localId = UUID.randomUUID();
        PlayerView localPlayer;
        final List<String> messages = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        final List<McPacket> sent = new ArrayList<>();
        final Map<UUID, PlayerView> others = new ConcurrentHashMap<>();
        boolean pushToTalk;
        boolean whisperKey;

        FakeEnv() {
            localPlayer = new PlayerView() {
                public UUID uuid() {
                    return localId;
                }

                public Vec3 position() {
                    return new Vec3(0, 64, 0);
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
        }

        public PlayerView localPlayer() {
            return localPlayer;
        }

        public PlayerView playerById(UUID uuid) {
            return others.get(uuid);
        }

        public void sendToServer(McPacket packet) {
            sent.add(packet);
        }

        public InetSocketAddress mcServerAddress() {
            return new InetSocketAddress("localhost", 25565);
        }

        public boolean isPushToTalkDown() {
            return pushToTalk;
        }

        public boolean isWhisperDown() {
            return whisperKey;
        }

        public java.nio.file.Path configDir() {
            // 测试用临时目录，不写真实 config
            return java.nio.file.Path.of(
                    System.getProperty("java.io.tmpdir"), "xiaozhi-test");
        }

        public Vec3 cameraPosition() {
            return new Vec3(0, 65.6, 0);
        }

        public Vec3 cameraForward() {
            return new Vec3(0, 0, 1);
        }

        public Vec3 cameraUp() {
            return new Vec3(0, 1, 0);
        }

        public void notifyPlayer(String message) {
            messages.add(message);
        }

        public void notifyError(String message) {
            errors.add(message);
        }
    }
}
