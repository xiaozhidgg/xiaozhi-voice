package com.xiaozhi.voice.audio.spatial;

import com.xiaozhi.voice.audio.AudioFormat;
import org.junit.jupiter.api.Test;
import org.lwjgl.openal.AL10;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SpatialSourceTest {
    @Test void nearbyAveragesSignedStereoBeforeBoostAndGroupPreservesChannels() {
        short[] samples = {32767, 32767, -32768, -32768, 30000, -10000, 400, -400};
        ByteBuffer stereo = ByteBuffer.allocate(samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (short sample : samples) stereo.putShort(sample);
        byte[] original = stereo.array().clone();
        ByteBuffer out = ByteBuffer.allocate(stereo.capacity());
        SpatialSource.writePcm(out, stereo.array(), false, 2F);
        assertEquals(stereo.capacity() / 2, out.position());
        out.flip();
        assertEquals(32767, out.getShort());
        assertEquals(-32768, out.getShort());
        assertEquals(20000, out.getShort());
        assertEquals(0, out.getShort());
        out.clear();
        SpatialSource.writePcm(out, stereo.array(), true, 0.5F);
        assertEquals(stereo.capacity(), out.position());
        out.flip();
        for (short sample : samples) assertEquals(sample, out.getShort()); // AL_GAIN 负责衰减
        assertArrayEquals(original, stereo.array());
    }

    @Test void switchingChannelsDiscardsBothPrimedAndPlayingQueues() throws ReflectiveOperationException {
        UUID speaker = UUID.randomUUID();
        Vec3 position = new Vec3(8, 0, 0);
        byte[] pcm = new byte[AudioFormat.FRAME_BYTES];
        try (var engine = SpatialAudioEngine.create(Attenuation.LINEAR);
             var ignored = engine.bindForInspection()) {
            for (int i = 0; i < 16; i++) {
                boolean group = (i & 1) != 0;
                assertTrue(group ? engine.playGroup(speaker, position, pcm) : engine.play(speaker, position, pcm, 48));
                assertEquals(1, engine.activeSourceCount());
                var source = (SpatialSource) ((Map<?, ?>) field(engine, "sources")).get(speaker);
                int id = (int) field(source, "sourceId");
                assertNotEquals(AL10.AL_INITIAL, AL10.alGetSourcei(id, AL10.AL_SOURCE_STATE),
                        "First frame must start playback without waiting for the second");
                assertEquals(1, AL10.alGetSourcei(id, AL10.AL_BUFFERS_QUEUED));
                assertEquals(group ? AL10.AL_TRUE : AL10.AL_FALSE, AL10.alGetSourcei(id, AL10.AL_SOURCE_RELATIVE));
                int channels = 0;
                var free = (java.util.Deque<?>) field(source, "freeBuffers");
                int[] buffers = (int[]) field(source, "buffers");
                assertEquals(buffers.length - 1, free.size());
                for (int buffer : buffers) {
                    if (!free.contains(buffer)) {
                        channels = AL10.alGetBufferi(buffer, AL10.AL_CHANNELS);
                    }
                }
                assertEquals(group ? 2 : 1, channels);
                if ((i & 2) != 0) {
                    assertTrue(group ? engine.playGroup(speaker, position, pcm) : engine.play(speaker, position, pcm, 48));
                }
                assertEquals(AL10.AL_NO_ERROR, AL10.alGetError());
            }
            engine.remove(speaker);
            assertEquals(AL10.AL_NO_ERROR, AL10.alGetError());
        }
    }

    private static Object field(Object object, String name) throws ReflectiveOperationException {
        var field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }
}
