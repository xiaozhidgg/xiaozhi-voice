package com.xiaozhi.voice.client;

import com.xiaozhi.voice.audio.util.AudioUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ClientVoiceSettingsTest {
    @TempDir Path dir;

    @Test void defaultsFollowServerAndAreUnityGain() {
        var settings = new ClientVoiceSettings();
        UUID player = UUID.randomUUID();
        assertEquals(100, settings.masterVolume());
        assertEquals(100, settings.playerVolume(player));
        assertEquals(1.0f, settings.playbackMultiplier(player));
        assertFalse(settings.debug());
        assertEquals(100, settings.microphoneVolume());
        assertEquals(0, settings.activationThresholdDb());
        assertEquals("PUSH_TO_TALK", settings.effectiveMode(null));
        assertEquals("VOICE_ACTIVITY", settings.effectiveMode("VOICE_ACTIVITY"));
        settings.setActivation(ClientVoiceSettings.Activation.PUSH_TO_TALK);
        assertEquals("PUSH_TO_TALK", settings.effectiveMode("VOICE_ACTIVITY"));
    }

    @Test void persistsSlidersAndModeWithoutOverwritingHudOrUnknownKeys() throws Exception {
        Files.writeString(dir.resolve("xiaozhi-voice-client.properties"), "hud.x=25\nhud.showNames=false\nother.key=keep\n");
        var settings = new ClientVoiceSettings();
        settings.load(dir);
        var hud = new HudPosition();
        hud.load(dir);
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        settings.setMasterVolume(200);
        settings.setMicrophoneVolume(130);
        settings.setActivationThresholdDb(-34);
        settings.setPlayerVolume(first, 150);
        settings.setPlayerVolume(second, -15);
        assertEquals(2.25f, settings.playbackMultiplier(first));
        assertEquals(0.0f, settings.playbackMultiplier(second));
        settings.setActivation(ClientVoiceSettings.Activation.VOICE_ACTIVITY);
        settings.setDebug(true);
        assertTrue(settings.save(dir));
        hud.set(75, 20);
        hud.saveIfDirty(dir);
        var reloaded = new ClientVoiceSettings();
        reloaded.load(dir);
        assertEquals(150, reloaded.masterVolume());
        assertEquals(130, reloaded.microphoneVolume());
        assertEquals(-34, reloaded.activationThresholdDb());
        assertEquals(150, reloaded.playerVolume(first));
        assertEquals(0, reloaded.playerVolume(second));
        assertEquals(ClientVoiceSettings.Activation.VOICE_ACTIVITY, reloaded.activation());
        assertTrue(reloaded.debug());
        assertEquals("75", ClientVoiceSettings.read(dir).getProperty("hud.x"));
        assertEquals("keep", ClientVoiceSettings.read(dir).getProperty("other.key"));
        reloaded.setPlayerVolume(first, 100);
        assertTrue(reloaded.save(dir));
        assertFalse(ClientVoiceSettings.read(dir).containsKey("voice.playerVolume." + first));
    }

    @Test void sequenceEstimateHandlesReorderingAndIgnoresOldWireFormat() {
        var observation = new UdpSequenceObservation();
        observation.received(44);
        observation.received(Long.MIN_VALUE | 1);
        observation.received(Long.MIN_VALUE | 4);
        assertEquals(2, observation.unresolvedGaps());
        observation.received(Long.MIN_VALUE | 3);
        observation.received(Long.MIN_VALUE | 3);
        assertEquals(1, observation.unresolvedGaps());
        observation.received(Long.MIN_VALUE | 2);
        assertEquals(0, observation.unresolvedGaps());
    }

    @Test void deviceAndMutePreferencesPersistWithoutOverwritingIndividualVolume() throws Exception {
        var settings = new ClientVoiceSettings();
        UUID other = UUID.randomUUID();
        settings.setInputDevice("USB Microphone");
        settings.setOutputDevice("Headphones");
        settings.setPlayerVolume(other, 135);
        settings.setMuted(other, true);
        assertTrue(settings.save(dir));
        var reloaded = new ClientVoiceSettings();
        reloaded.load(dir);
        assertEquals("USB Microphone",reloaded.inputDevice());
        assertEquals("Headphones",reloaded.outputDevice());
        assertTrue(reloaded.isMuted(other));
        reloaded.setMuted(other,false);
        assertEquals(135,reloaded.playerVolume(other));
        assertFalse(reloaded.isMuted(other));
    }

    @Test void legacyClientOnlyEndpointDoesNotOverrideServerSettings() throws Exception {
        Files.writeString(dir.resolve("xiaozhi-voice-client.properties"),"voice.hostOverride=127.0.0.9\nvoice.autoDetectOnFailure=true\n");
        var settings=new ClientVoiceSettings();settings.load(dir);
        settings.setMasterVolume(75);
        assertTrue(settings.save(dir));
        var stored=ClientVoiceSettings.read(dir);
        assertFalse(stored.containsKey("voice.hostOverride"));
        assertFalse(stored.containsKey("voice.autoDetectOnFailure"));
    }

    @Test void panelOpacityPersistsAndPreservesOriginalTextureAlpha() throws Exception {
        var settings = new ClientVoiceSettings();
        settings.load(dir);
        assertEquals(100, settings.panelOpacity());
        settings.setPanelOpacity(45);
        assertTrue(settings.save(dir));
        var restored = new ClientVoiceSettings();
        restored.load(dir);
        assertEquals(45, restored.panelOpacity());
        restored.setPanelOpacity(-10);
        assertEquals(0,restored.panelOpacity());
        restored.setPanelOpacity(110);
        assertEquals(100,restored.panelOpacity());
        assertEquals(0xF01A2232,ClientVoiceSettings.panelColor(0xF01A2232,100));
        assertEquals(0x781A2232,ClientVoiceSettings.panelColor(0xF01A2232,50));
        assertEquals(0x001A2232,ClientVoiceSettings.panelColor(0xF01A2232,0));
    }

    @Test void aiIsOptInForNewAndExistingProfilesAndPersistsSeparately() throws Exception {
        var settings = new ClientVoiceSettings();
        assertFalse(settings.aiNoiseSuppression());
        settings.setAiNoiseSuppression(true);
        Files.writeString(dir.resolve("xiaozhi-voice-client.properties"), "voice.noiseStrength=62\n");
        settings.load(dir);
        assertFalse(settings.aiNoiseSuppression());
        settings.setAiNoiseSuppression(true);
        assertTrue(settings.save(dir));
        settings.setNoiseSuppression(false, 62);
        assertTrue(settings.save(dir));
        var saved = new ClientVoiceSettings();
        saved.load(dir);
        assertTrue(saved.aiNoiseSuppression());
        assertEquals(0, saved.effectiveNoiseStrength());
        saved.setNoiseSuppression(true, saved.noiseStrength());
        saved.setAiNoiseSuppression(false);
        assertTrue(saved.save(dir));
        settings.load(dir);
        assertFalse(settings.aiNoiseSuppression());
        assertEquals(62, settings.effectiveNoiseStrength());
    }

    @Test void noiseSettingsKeepStrengthWhenDisabled() throws Exception {
        var settings=new ClientVoiceSettings();
        assertTrue(settings.noiseSuppression());assertEquals(100,settings.effectiveNoiseStrength());
        settings.setNoiseSuppression(false,61);assertTrue(settings.save(dir));
        var saved=new ClientVoiceSettings();saved.load(dir);
        assertFalse(saved.noiseSuppression());assertEquals(0,saved.effectiveNoiseStrength());
        assertEquals(61,saved.noiseStrength());
        saved.setNoiseSuppression(true,saved.noiseStrength());assertEquals(61,saved.effectiveNoiseStrength());
    }

    @Test void levelReflectsGainAndSaturatesWithoutWraparound() {
        byte[] halfScale = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) 16384).putShort((short) -16384).array();
        assertEquals(new AudioUtil.PcmLevel(50, 50), AudioUtil.measurePcm(halfScale, 1F));
        assertEquals(new AudioUtil.PcmLevel(75, 75), AudioUtil.measurePcm(halfScale, 1.5F));
        assertEquals(new AudioUtil.PcmLevel(100, 100), AudioUtil.measurePcm(halfScale, 2.25F));
        assertEquals(AudioUtil.PcmLevel.SILENT, AudioUtil.measurePcm(halfScale, 0F));
        assertEquals(Short.MIN_VALUE, AudioUtil.scaleSample((short)-30000, 1.5F));
        assertEquals(Short.MAX_VALUE, AudioUtil.scaleSample((short)30000, 1.5F));
    }
}
