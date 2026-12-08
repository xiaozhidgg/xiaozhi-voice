package com.xiaozhi.voice.server;

import com.xiaozhi.voice.audio.spatial.Vec3;
import com.xiaozhi.voice.protocol.data.PlayerVoiceState;

/**
 * 转发决策：判断说话者的音频是否应发给某个听者。
 *
 * <p>做成**纯函数**是刻意的——这是整个语音服务最核心也最容易出错的逻辑
 * （距离、维度、群组、耳语、观战、静音六种条件交织），
 * 纯函数意味着可以穷举测试所有组合，不需要启动服务器。
 */
public final class DistanceFilter {

    private DistanceFilter() {
    }

    /**
     * 决策结果。
     *
     * @param send     是否转发
     * @param distance 两者距离；不转发时无意义，转发时为实际距离（群组为 0）
     */
    public record Decision(boolean send, float distance) {

        static Decision no() {
            return new Decision(false, 0F);
        }

        static Decision yes(double distance) {
            return new Decision(true, (float) distance);
        }
    }

    /**
     * 判断是否转发。
     *
     * @param speaker          说话者
     * @param listener         潜在听者
     * @param speakerState     说话者语音状态
     * @param listenerState    听者语音状态
     * @param whisper          本包是否为耳语
     * @param groupOnly        本包是否发往群组（无视距离）
     * @param maxDistance      最大语音距离
     * @param whisperDistance  耳语距离
     * @param spectatorInteraction 观战者能否参与通话
     */
    public static Decision decide(
            PlayerView speaker,
            PlayerView listener,
            PlayerVoiceState speakerState,
            PlayerVoiceState listenerState,
            boolean whisper,
            boolean groupOnly,
            double maxDistance,
            double whisperDistance,
            boolean spectatorInteraction) {
        return decide(speaker, listener, speakerState, listenerState, whisper, groupOnly, maxDistance,
                whisperDistance, spectatorInteraction, 0);
    }

    public static Decision decide(PlayerView speaker, PlayerView listener, PlayerVoiceState speakerState,
                                  PlayerVoiceState listenerState, boolean whisper, boolean groupOnly,
                                  double maxDistance, double whisperDistance, boolean spectatorInteraction, int groupRange) {
        // 自己听自己没意义
        if (speaker.uuid().equals(listener.uuid())) {
            return Decision.no();
        }

        // 任一方离线
        if (!speaker.isOnline() || !listener.isOnline()) {
            return Decision.no();
        }

        // 说话者被静音或禁用，谁都不该听到
        if (!speakerState.canSpeak()) {
            return Decision.no();
        }

        // 听者禁用了语音，不接收任何音频
        if (listenerState.disabled()) {
            return Decision.no();
        }

        // 观战者：配置不允许时，观战者既不说话也听不到
        if (!spectatorInteraction
                && (speaker.isSpectator() || listener.isSpectator())) {
            return Decision.no();
        }

        if (groupOnly) {
            String group = speakerState.groupId();
            if (group == null || !group.equals(listenerState.groupId())) return Decision.no();
            if (groupRange == 0) return Decision.yes(0);
            Vec3 source = speaker.position(), target = listener.position();
            if (source == null || target == null || !speaker.dimension().equals(listener.dimension())) return Decision.no();
            double separation = source.distanceTo(target);
            return separation <= groupRange ? Decision.yes(separation) : Decision.no();
        }

        // 距离计算：跨维度不算距离
        Vec3 sp = speaker.position();
        Vec3 lp = listener.position();
        if (sp == null || lp == null) {
            return Decision.no();
        }
        if (!speaker.dimension().equals(listener.dimension())) {
            return Decision.no();
        }

        double distance = sp.distanceTo(lp);

        // 耳语：范围更小
        double range = whisper ? Math.min(whisperDistance, maxDistance) : maxDistance;
        if (distance > range) {
            return Decision.no();
        }

        return Decision.yes(distance);
    }
}
