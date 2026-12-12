package com.xiaozhi.voice.client;

import com.xiaozhi.voice.audio.api.OpusDecoder;
import com.xiaozhi.voice.audio.api.OpusEncoder;
import com.xiaozhi.voice.audio.mic.MicRecorder;
import com.xiaozhi.voice.audio.mic.Microphone;
import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.protocol.McPacket;
import com.xiaozhi.voice.protocol.Protocol;
import com.xiaozhi.voice.protocol.data.ConfigSnapshot;
import com.xiaozhi.voice.protocol.data.VoiceGroup;
import com.xiaozhi.voice.protocol.packet.AdminConfigPacket;
import com.xiaozhi.voice.protocol.packet.ConfigPacket;
import com.xiaozhi.voice.protocol.packet.ErrorPacket;
import com.xiaozhi.voice.protocol.packet.GroupAction;
import com.xiaozhi.voice.protocol.packet.GroupPacket;
import com.xiaozhi.voice.protocol.packet.HelloPacket;
import com.xiaozhi.voice.protocol.packet.PlayerStatePacket;
import com.xiaozhi.voice.protocol.packet.SecretPacket;
import com.xiaozhi.voice.protocol.packet.WelcomePacket;
import com.xiaozhi.voice.server.PlayerView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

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
    void adminConfigRequestsRequireTheServerCapability() {
        manager.onConfig(new ConfigPacket(snapshot(24454, 48.0)));
        manager.onWelcome(new WelcomePacket(Protocol.VERSION, 24454, "", false));
        assertEquals(0, manager.requestAdminConfig(AdminConfigPacket.Action.READ, "", ""));
        assertTrue(env.sent.isEmpty());
        manager.onWelcome(new WelcomePacket(Protocol.VERSION, 24454, "", false, true));
        int id = manager.requestAdminConfig(AdminConfigPacket.Action.READ, "", "");
        assertTrue(id > 0);
        assertEquals(new AdminConfigPacket.Request(id, AdminConfigPacket.Action.READ, "", ""), env.sent.get(0));
        var reply = new AdminConfigPacket.Response(id, Map.of("port", "24454"), "");
        assertTrue(manager.accept(reply));
        assertEquals(reply, manager.latestAdminConfig());
        manager.shutdown();
        assertFalse(manager.supportsAdminConfig());
        assertNull(manager.latestAdminConfig());
    }

    @Test
    void noConfigBeforeHandshake() {
        assertNull(manager.config());
    }

    // ── 握手 ────────────────────────────────────────────────

    @Test
    void helloUsesBuildVersionWithoutChangingProtocol() {
        manager.sendHello();
        var hello = (HelloPacket) env.sent.get(0);
        assertEquals(2, hello.protocolVersion());
        assertEquals(Protocol.modVersion(), hello.clientVersion());
    }

    @Test
    void rapidWhisperEdgesAreNotThrottledOrRepeated() {
        manager = new ClientManager(env, env.localId, () -> 100L);
        for (boolean pressed : new boolean[]{true, true, false, false, true}) {
            env.whisperKey = pressed;
            manager.updateWhisper();
        }
        manager.toggleMicrophoneMuted();
        manager.updateWhisper();
        assertFalse(manager.isWhispering());
        assertEquals(List.of(true, false, true, false), env.sent.stream()
                .map(p -> ((PlayerStatePacket) p).state().whispering()).toList());
        manager.onError(ErrorPacket.of(ErrorPacket.ErrorCode.AUTH_FAILED, "断线"));
        manager.updateWhisper(); // first report after disconnect must resync even if the key is unchanged
        assertEquals(5, env.sent.size());
        assertFalse(((PlayerStatePacket) env.sent.get(4)).state().whispering());
    }

    @Test
    void versionMismatchIsRejected() {
        manager.onWelcome(new WelcomePacket(999, 24454, "", false));

        assertEquals(ClientManager.State.FAILED, manager.state());
        assertTrue(env.errors.stream().anyMatch(e -> e.contains("版本")),
                "应提示版本不兼容，实际: " + env.errors);
    }

    @Test
    void recoveryUsesGameIpButKeepsAdvertisedUdpPort() {
        manager.onConfig(new ConfigPacket(serverEndpointPolicy(true)));
        manager.onWelcome(new WelcomePacket(Protocol.VERSION,39260,"63102",false));
        assertTrue(manager.usingVoiceFallback());
        assertEquals(manager.detectedGameIp(), manager.activeVoiceIp());
        assertEquals(39260,manager.activeVoicePort());
        assertEquals("63102",manager.config().voiceHost()); // fallback only changes runtime routing
        manager.onConfig(new ConfigPacket(serverEndpointPolicy(false)));
        manager.onWelcome(new WelcomePacket(Protocol.VERSION,39260,"63102",false));
        assertFalse(manager.usingVoiceFallback());
        assertEquals("",manager.activeVoiceIp());
    }

    @Test
    void blankDoesNotReplaceAnExplicitServerVoiceHost() {
        manager.onWelcome(new WelcomePacket(Protocol.VERSION,39260,"127.0.0.6",false));
        assertEquals("127.0.0.6",manager.activeVoiceIp());
        assertEquals(39260,manager.activeVoicePort());
        assertFalse(manager.usingVoiceFallback());
        manager.onWelcome(new WelcomePacket(Protocol.VERSION,63102,"",false));
        assertEquals(manager.detectedGameIp(),manager.activeVoiceIp());
    }

    @Test
    void ownCaptionTestRequiresConfiguredMicAndCredentials() {
        assertFalse(manager.startCaptionMicTest());
        assertFalse(manager.captionMicActive());
        assertTrue(manager.captionMicLines().isEmpty());
        assertFalse(manager.hasCaptionMicTest());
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

    @Test
    void missingMcWelcomeDoesNotSendHelloEveryTick() {
        long[] now = {100_000L};
        manager = new ClientManager(env, env.localId, () -> now[0]);
        manager.sendHello();
        for (int i = 0; i < 10; i++) {
            now[0] += 50;
            manager.tick();
        }
        assertEquals(1, env.sent.size());
        now[0] += 5_000;
        manager.tick();
        assertEquals(2, env.sent.size());
    }

    @Test
    void unansweredUdpAuthWaitsThenBacksOffBeforeRequestingNewSecret() throws Exception {
        long[] now = {100_000L};
        manager = new ClientManager(env, env.localId, () -> now[0]);
        try (var sink = new java.net.DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            manager.sendHello();
            manager.onWelcome(new WelcomePacket(Protocol.VERSION, sink.getLocalPort(), "127.0.0.1", false));
            manager.onSecret(new SecretPacket(new byte[16]));
            now[0] += 4_900;
            manager.tick();
            assertEquals(ClientManager.State.CONNECTING, manager.state());
            assertEquals(1, env.sent.size());
            now[0] += 100;
            manager.tick();
            assertEquals(ClientManager.State.FAILED, manager.state());
            assertEquals(1, env.sent.size());
            now[0] += 999;
            manager.tick();
            assertEquals(1, env.sent.size());
            now[0] += 1;
            manager.tick();
            assertEquals(2, env.sent.size());
        } finally {
            manager.shutdown();
        }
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

    @Test
    void groupsUseMinecraftHandshakeNotUdpAndKeepIndependentFeedback() {
        assertFalse(manager.sendGroupRequest(GroupPacket.list()));
        assertTrue(env.sent.isEmpty());
        manager.onConfig(new ConfigPacket(snapshot(24454, 48.0)));
        assertTrue(manager.sendGroupRequest(GroupPacket.list()));
        assertEquals(List.of(GroupPacket.list()), env.sent);

        var group = new VoiceGroup("ABC234", "小队", env.localId, true, List.of(env.localId), true);
        manager.accept(GroupPacket.update(group));
        manager.accept(GroupPacket.listResponse(List.of(group)));
        manager.accept(GroupPacket.error(GroupAction.KICK, "权限不足"));
        assertEquals(group, manager.currentGroup());
        assertEquals(List.of(group), manager.latestGroupList().groups());
        assertTrue(manager.latestGroupUpdate().isError());

        UUID remaining = UUID.randomUUID();
        manager.accept(GroupPacket.update(new VoiceGroup(group.id(), group.name(), remaining,
                true, List.of(remaining), true)));
        assertNull(manager.currentGroup());
        manager.shutdown();
        assertFalse(manager.groupMenuReady());
        assertNull(manager.latestGroupList());
        assertNull(manager.latestGroupUpdate());
    }

    // ── 本地静音 ────────────────────────────────────────────

    @Test
    void hudIncludesQuietGroupMembersOnlyWhenPinnedAndClearsThemOnLeave() {
        UUID teammate = UUID.randomUUID(), teammate2 = UUID.randomUUID();
        var group = new VoiceGroup("ABC234", "小队", env.localId, false,
                List.of(env.localId, teammate, teammate2), true);
        manager.accept(GroupPacket.update(group));
        assertEquals(1, manager.speakers().size());
        manager.hudPosition().togglePinGroupMembers();
        var displayed = manager.speakers();
        assertEquals(List.of(env.localId, teammate, teammate2), displayed.stream().map(ClientManager.SpeakerEntry::uuid).toList());
        assertFalse(displayed.get(1).speaking());
        manager.accept(GroupPacket.update(new VoiceGroup(group.id(), group.name(), env.localId, false,
                List.of(env.localId, teammate2), true)));
        assertEquals(List.of(env.localId, teammate2), manager.speakers().stream().map(ClientManager.SpeakerEntry::uuid).toList());
        manager.accept(GroupPacket.update(null));
        assertEquals(1, manager.speakers().size());
    }

    @Test
    void localMuteIsTracked() {
        UUID other = UUID.randomUUID();
        assertFalse(manager.isLocalMuted(other));

        manager.setLocalMuted(other, true);
        assertTrue(manager.isLocalMuted(other));

        manager.setLocalMuted(other, false);
        assertFalse(manager.isLocalMuted(other));
    }

    @Test
    void decoderHistoryAndHudArePerSpeakerAndExpireTogether() {
        List<TestDecoder> created = new ArrayList<>();
        var bank = decoderBank(created);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        byte[] packet = {1};
        assertEquals(1, bank.decode(a, packet, 10)[0]);
        assertEquals(1, bank.decode(b, packet, 20)[0]);
        assertEquals(2, bank.decode(a, packet, 30)[0]);
        assertEquals(2, created.size());
        assertEquals(List.of(a), bank.activeSpeakers(530, 10));
        bank.expire(20 + SpeakerDecoders.IDLE_MS);
        assertEquals(0, created.get(0).closes);
        assertEquals(1, created.get(1).closes);
        assertEquals(1, bank.decode(b, packet, 20 + SpeakerDecoders.IDLE_MS)[0]);
        bank.clear();
        bank.clear();
        assertTrue(created.stream().allMatch(d -> d.closes == 1));
    }

    @Test
    void fullDecoderBankEvictsLeastRecentlyUsedSpeaker() {
        List<TestDecoder> created = new ArrayList<>();
        var bank = decoderBank(created);
        byte[] packet = {1};
        int max = SpeakerDecoders.MAX_SPEAKERS;
        for (int i = 0; i < max; i++) bank.decode(new UUID(0, i), packet, 0);
        bank.decode(new UUID(0, 0), packet, 1);
        bank.decode(new UUID(0, max), packet, 2);
        assertEquals(max, bank.activeSpeakers(2, max + 1).size());
        assertEquals(0, created.get(0).closes);
        assertEquals(1, created.get(1).closes);
        bank.clear();
        assertTrue(created.stream().allMatch(d -> d.closes == 1));
    }

    @Test
    void silenceAndDisconnectReleasePlaybackStateWithoutAudioHardware() {
        List<TestDecoder> created = new ArrayList<>();
        var bank = decoderBank(created);
        manager = new ClientManager(env, env.localId, () -> 100L, bank);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        byte[] packet = {1};
        bank.decode(a, packet, 100);
        bank.decode(b, packet, 100);
        manager.setLocalMuted(a, true);
        assertEquals(1, created.get(0).closes);
        assertEquals(List.of(b), manager.activeSpeakers(10));
        manager.setPlayerVolume(b, 0);
        assertEquals(1, created.get(1).closes);
        manager.setPlayerVolume(b, 100);
        bank.decode(b, packet, 100);
        manager.toggleHearingDisabled();
        assertEquals(1, created.get(2).closes);
        manager.toggleHearingDisabled();
        bank.decode(b, packet, 100);
        manager.setMasterVolume(0);
        assertEquals(1, created.get(3).closes);
        manager.setMasterVolume(100);
        bank.decode(b, packet, 100);
        manager.onError(ErrorPacket.of(ErrorPacket.ErrorCode.AUTH_FAILED, "断线"));
        assertEquals(1, created.get(4).closes);
        bank.decode(b, packet, 100);
        manager.shutdown();
        assertTrue(manager.activeSpeakers(10).isEmpty());
        assertTrue(created.stream().allMatch(d -> d.closes == 1));
    }

    private static SpeakerDecoders decoderBank(List<TestDecoder> created) {
        return new SpeakerDecoders(() -> {
            var decoder = new TestDecoder();
            created.add(decoder);
            return decoder;
        });
    }

    private static final class TestDecoder implements OpusDecoder {
        int closes;
        byte frames;
        public byte[] decode(byte[] data) {
            assertEquals(0, closes);
            return new byte[]{++frames};
        }
        public void close() { closes++; }
    }

    @Test
    void encoderSettingsFollowFirstPushHotChangesAndInputReplacement() {
        try (var wire = new Wire(env)) {
            assertTrue(wire.selectInputDevice(""));
            FakeCapture first = wire.latest();
            wire.push("AUDIO", 500, true, 1000);
            assertEquals("AUDIO:500", first.settings);
            wire.push("AUDIO", 256, true, 1000);
            assertEquals("AUDIO:256", first.settings);
            assertTrue(wire.setMicrophoneTest(true));
            FakeCapture test = wire.latest();
            assertEquals("AUDIO:256", test.settings);
            wire.push("VOIP", 900, true, 1000);
            assertEquals("VOIP:900", test.settings);
            assertEquals("VOIP:900", first.settings);
            assertTrue(wire.selectInputDevice(""));
            assertTrue(test.closed && first.closed);
            assertFalse(wire.isMicrophoneTesting());
            assertEquals("VOIP:900", wire.latest().settings);
        }
    }

    @Test
    void inputEdgesDoNotNeedTicksOrAdvanceTimersAndRespectScreenAndDisconnect() {
        try (var wire = new Wire(env)) {
            wire.onVoiceInput();
            assertTrue(env.sent.isEmpty()); // 未连接，不触发握手
            assertTrue(wire.selectInputDevice(""));
            wire.connect();
            FakeCapture mic = wire.latest();
            int beats = wire.link.beats;
            wire.now.addAndGet(2_000);
            env.pushToTalk = env.whisperKey = true;
            for (int i = 0; i < 100; i++) wire.onVoiceInput();
            assertTrue(wire.isTalking() && wire.isWhispering() && mic.isRecording());
            assertEquals(beats, wire.link.beats);
            env.screenBlocksKeys = true;
            wire.onVoiceInput();
            assertFalse(wire.isTalking() || wire.isWhispering() || mic.isRecording());
            env.screenBlocksKeys = false;
            wire.onVoiceInput();
            env.pushToTalk = env.whisperKey = false;
            wire.onVoiceInput();
            assertFalse(mic.isRecording());
            assertEquals(List.of(false, true, false, true, false), env.sent.stream()
                    .map(p -> ((PlayerStatePacket) p).state().whispering()).toList());
            env.pushToTalk = env.whisperKey = true;
            wire.tick(); // 没有按键事件时仍能恢复
            assertTrue(mic.isRecording());
            PlayerView player = env.localPlayer;
            env.localPlayer = null;
            wire.onVoiceInput();
            assertFalse(wire.isTalking() || wire.isWhispering() || mic.isRecording());
            wire.tick();
            env.localPlayer = player;
            int sent = env.sent.size();
            wire.onVoiceInput();
            assertFalse(mic.isRecording());
            assertEquals(sent, env.sent.size());
            wire.connect();
            assertTrue(mic.isRecording() && wire.isWhispering());
            assertEquals(sent + 1, env.sent.size());
        }
    }

    @Test
    void inputKeepsVoiceActivationAndTestCaptureSeparate() {
        try (var wire = new Wire(env)) {
            wire.setNoiseSuppression(true, 100);
            assertEquals("Idle", wire.noiseBackend());
            assertTrue(wire.selectInputDevice(""));
            wire.connect();
            FakeCapture mic = wire.latest();
            wire.clientSettings().setActivation(ClientVoiceSettings.Activation.VOICE_ACTIVITY);
            wire.onVoiceInput();
            assertTrue(mic.isRecording());
            wire.setNoiseSuppression(false, 100);
            assertEquals("Off", wire.noiseBackend());
            assertTrue(wire.setMicrophoneTest(true));
            env.pushToTalk = env.whisperKey = true;
            wire.onVoiceInput();
            assertTrue(wire.latest().isRecording());
            assertFalse(mic.isRecording() || wire.isWhispering());
            wire.setMicrophoneTest(false);
            wire.onVoiceInput();
            assertTrue(mic.isRecording() && wire.isWhispering());
            wire.toggleMicrophoneMuted();
            wire.onVoiceInput();
            assertFalse(mic.isRecording() || wire.isWhispering());
        }
    }

    @Test
    void heldPushToTalkResumesAfterZeroVolumeButDoesNotRestartMutedTools() {
        env.pushToTalk = true;
        try (var wire = new Wire(env)) {
            wire.push("AUDIO", 500, true, 1000);
            assertTrue(wire.selectInputDevice(""));
            FakeCapture normal = wire.latest();
            wire.connect();
            assertTrue(normal.isRecording() && wire.isTalking());
            wire.setMicrophoneVolume(0);
            assertFalse(wire.isTalking());
            wire.tick();
            assertFalse(wire.hudInfo().talking());
            assertFalse(normal.isRecording());
            assertFalse(wire.setMicrophoneTest(true));
            assertFalse(wire.startCalibration());
            wire.setMicrophoneVolume(80);
            wire.tick();
            assertTrue(normal.isRecording() && wire.isTalking());
            assertTrue(wire.startCalibration());
            assertFalse(normal.isRecording());
            FakeCapture calibration = wire.latest();
            wire.toggleMicrophoneMuted();
            wire.tick();
            assertTrue(calibration.closed);
            assertEquals("FAILED", wire.calibrationStage());
            assertFalse(wire.isMicrophoneTesting());
            assertFalse(wire.isTalking());
            assertFalse(wire.setMicrophoneTest(true));
            wire.toggleMicrophoneMuted();
            wire.tick();
            assertTrue(wire.isTalking());
            assertTrue(wire.setMicrophoneTest(true));
            wire.tick();
            assertTrue(wire.isMicrophoneTesting());
            wire.setMicrophoneVolume(0);
            wire.tick();
            assertFalse(wire.isMicrophoneTesting());
            assertTrue(wire.latest().closed);
            assertFalse(wire.isTalking());
        }
    }

    @Test
    void delayedTestAndOldDevicePacketsNeverReachTheConversation() {
        env.pushToTalk = true;
        try (var wire = new Wire(env)) {
            wire.push("VOIP", 800, true, 1000);
            assertTrue(wire.selectInputDevice(""));
            wire.connect();
            FakeCapture original = wire.latest();
            original.emit();
            assertTrue(wire.setMicrophoneTest(true));
            FakeCapture test = wire.latest();
            test.emit();
            assertFalse(wire.setMicrophoneTest(false));
            wire.tick();
            test.emitLate();
            assertTrue(wire.setMicrophoneTest(true));
            FakeCapture secondTest = wire.latest();
            assertTrue(wire.selectInputDevice(""));
            wire.tick();
            original.emitLate();
            secondTest.emitLate();
            assertEquals(1, wire.link.groupOnly.size());
            wire.latest().emit();
            assertEquals(2, wire.link.groupOnly.size());
            assertTrue(wire.setMicrophoneTest(true));
            wire.onError(ErrorPacket.of(ErrorPacket.ErrorCode.AUTH_FAILED, "断线"));
            assertFalse(wire.isMicrophoneTesting());
            assertTrue(wire.latest().closed);
            assertFalse(wire.isTalking());
        }
    }

    @Test
    void disabledGroupsKeepPrivateRouteAndAllowExplicitLeave() {
        env.pushToTalk = true;
        try (var wire = new Wire(env)) {
            wire.push("VOIP", 800, true, 1000);
            assertTrue(wire.selectInputDevice(""));
            wire.connect();
            var group = new VoiceGroup("ABC234", "小队", env.localId, false, List.of(env.localId), true);
            wire.accept(GroupPacket.update(group));
            wire.push("VOIP", 800, false, 1000);
            wire.tick();
            wire.latest().emit();
            assertTrue(wire.groupMenuReady());
            assertTrue(wire.sendGroupRequest(GroupPacket.leave()));
            assertEquals(GroupPacket.leave(), env.sent.get(env.sent.size() - 1));
            assertEquals(group, wire.currentGroup());
            wire.latest().emit();
            wire.accept(GroupPacket.update(null));
            assertFalse(wire.latest().isRecording());
            wire.tick();
            wire.latest().emit();
            assertEquals(List.of(true, true, false), wire.link.groupOnly);
        }
    }

    @Test
    void shorterKeepAliveSendsBeforeTimeoutAndUsesNewCadence() {
        try (var wire = new Wire(env)) {
            wire.push("VOIP", 800, true, 10_000);
            wire.connect();
            int sent = wire.link.beats;
            wire.link.age = 11_000;
            wire.push("VOIP", 800, true, 200);
            wire.tick();
            assertEquals(ClientManager.State.CONNECTED, wire.state());
            assertEquals(sent + 1, wire.link.beats);
            wire.link.age = 0;
            wire.now.addAndGet(199);
            wire.tick();
            assertEquals(sent + 1, wire.link.beats);
            wire.now.incrementAndGet();
            wire.tick();
            assertEquals(sent + 2, wire.link.beats);
            wire.push("VOIP", 800, true, 10_000);
            wire.now.addAndGet(9_999);
            wire.tick();
            assertEquals(sent + 2, wire.link.beats);
            wire.now.incrementAndGet();
            wire.tick();
            assertEquals(sent + 3, wire.link.beats);
        }
    }

    @Test
    void keepAliveGraceEndsAtOldDeadlineAndIsClearedByReconnect() {
        for (boolean reconnect : List.of(false, true)) {
            try (var wire = new Wire(env)) {
                wire.push("VOIP", 800, true, 10_000);
                wire.connect();
                wire.link.age = 29_000;
                wire.push("VOIP", 800, true, 200);
                wire.tick();
                assertEquals(ClientManager.State.CONNECTED, wire.state());
                if (reconnect) {
                    wire.onError(ErrorPacket.of(ErrorPacket.ErrorCode.AUTH_FAILED, "断线"));
                    wire.connect();
                } else {
                    wire.now.addAndGet(999);
                    wire.tick();
                    assertEquals(ClientManager.State.CONNECTED, wire.state());
                    wire.now.addAndGet(2);
                }
                wire.link.age = 30_001;
                wire.tick();
                assertEquals(ClientManager.State.FAILED, wire.state());
            }
        }
    }

    /** 驱动真实配置分发、握手、tick 和回调；不打开线路、原生编码器或 UDP 套接字。 */
    private static final class Wire extends ClientManager implements AutoCloseable {
        final AtomicLong now;
        FakeLink link;
        FakeCapture capture;

        Wire(FakeEnv env) { this(env, new AtomicLong(100_000)); }
        private Wire(FakeEnv env, AtomicLong clock) {
            super(env, env.localId, clock::get);
            now = clock;
        }
        @Override VoiceClient createVoiceClient(UUID id) { return link = new FakeLink(id); }
        @Override MicRecorder createRecorder(Microphone input, Consumer<byte[]> sink) {
            return capture = new FakeCapture(input, sink);
        }
        FakeCapture latest() { return capture; }
        void push(String codec, int mtu, boolean groups, int interval) {
            accept(new ConfigPacket(new ConfigSnapshot(Protocol.VERSION, 24454, "", 48, 24, -1,
                    codec, mtu, groups, false, interval, false, false, true, "LINEAR", "PUSH_TO_TALK")));
        }
        void connect() {
            accept(new WelcomePacket(Protocol.VERSION, 24454, "", false));
            accept(new SecretPacket(new byte[16]));
            tick();
            assertEquals(ClientManager.State.CONNECTED, state());
        }
        @Override public void close() { shutdown(); }
    }

    private static final class FakeLink extends VoiceClient {
        int beats;
        long age;
        final List<Boolean> groupOnly = new ArrayList<>();
        FakeLink(UUID id) { super(id); }
        @Override public void connect(InetSocketAddress address, byte[] secret) { }
        @Override public State state() { return State.CONNECTED; }
        @Override public boolean isConnected() { return true; }
        @Override public long millisSinceLastReceive() { return age; }
        @Override public void sendKeepAlive() { beats++; }
        @Override public void sendMic(byte[] opus, boolean whisper, boolean group) { groupOnly.add(group); }
    }

    private static final class FakeCapture extends MicRecorder {
        final Consumer<byte[]> sink;
        boolean running, closed;
        int volume;
        String settings;
        FakeCapture(Microphone input, Consumer<byte[]> sink) {
            super(input, sink, new OpusEncoder() {
                public byte[] encode(byte[] pcm) { throw new AssertionError(); }
                public byte[] silence() { throw new AssertionError(); }
                public void close() { }
            });
            this.sink = sink;
        }
        @Override public void configureEncoder(String codec, int mtu) { settings = codec + ":" + mtu; }
        @Override public void setInputVolume(int value) { volume = value; if (value == 0) stop(); }
        @Override public void start() { running = !closed && volume > 0; }
        @Override public boolean isRecording() { return running; }
        @Override public void stop() { running = false; }
        @Override public void close() { closed = true; stop(); super.close(); }
        void emit() { assertTrue(running); sink.accept(new byte[]{1}); }
        // 模拟最后一次状态检查已通过、但回调被调度器延后的旧任务。
        void emitLate() { assertTrue(closed); running = true; emit(); running = false; }
    }

    // ── 辅助 ────────────────────────────────────────────────

    private static ConfigSnapshot serverEndpointPolicy(boolean auto) {
        return new ConfigSnapshot(Protocol.VERSION,39260,"63102",48,24,-1,"VOIP",1275,
                true,true,1000,false,false,true,"LINEAR","PUSH_TO_TALK",auto);
    }

    private static ConfigSnapshot snapshot(int port, double maxDist) {
        return new ConfigSnapshot(
                Protocol.VERSION, port, "", maxDist, 24.0, -1.0,
                "VOIP", 1275, true, true, 1000, false, false, true,
                "LINEAR", "PUSH_TO_TALK");
    }

    /** 测试环境。 */
    static class FakeEnv implements ClientEnvironment {
        final UUID localId = UUID.randomUUID();
        PlayerView localPlayer;
        final List<String> messages = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        final List<McPacket> sent = new ArrayList<>();
        final Map<UUID, PlayerView> others = new ConcurrentHashMap<>();
        boolean pushToTalk;
        boolean whisperKey;
        boolean screenBlocksKeys;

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
            return !screenBlocksKeys && pushToTalk;
        }

        public boolean isWhisperDown() {
            return !screenBlocksKeys && whisperKey;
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
