package com.xiaozhi.voice.mc.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.xiaozhi.voice.client.ClientManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.Map;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/** Minecraft releases gameplay mappings when a screen opens; hold-to-talk needs physical state in containers. */
public final class VoiceHoldKeys {
    private static final Map<Integer, Integer> SCANCODES = new HashMap<>();

    private VoiceHoldKeys() { }

    /** Hook the vanilla mapping, not GLFW itself: rebinding and other mods keep their callbacks. */
    public static KeyMapping create(String name, int key, Supplier<ClientManager> current) {
        return new KeyMapping(name, InputConstants.Type.KEYSYM, key, "category.xiaozhi_voice") {
            @Override public void setDown(boolean down) {
                boolean changed = isDown() != down;
                super.setDown(down);
                if (changed && Minecraft.getInstance().isSameThread()) refresh(current.get());
            }
        };
    }

    /** Containers release vanilla bindings, so also sample physical state on the render thread. */
    public static void refresh(ClientManager manager) {
        if (manager != null && Minecraft.getInstance().player != null) manager.onVoiceInput();
    }

    public static boolean isDown(KeyMapping mapping) {
        var client = Minecraft.getInstance();
        long window = client.getWindow().getWindow();
        return isDown(client, mapping, key -> InputConstants.isKeyDown(window, key),
                button -> GLFW.glfwGetMouseButton(window, button) == GLFW.GLFW_PRESS);
    }

    static boolean isDown(Minecraft client, KeyMapping mapping, IntPredicate keyboard, IntPredicate mouse) {
        if (mapping == null || mapping.isUnbound() || client.player == null || !client.isWindowActive()) return false;
        if (client.screen == null) return mapping.isDown();
        if (!(client.screen instanceof AbstractContainerScreen<?>) || isTyping(client.screen)) return false;

        var key = InputConstants.getKey(mapping.saveString());
        int value = key.getValue();
        return switch (key.getType()) {
            case KEYSYM -> value >= GLFW.GLFW_KEY_SPACE && value <= GLFW.GLFW_KEY_LAST && keyboard.test(value);
            case MOUSE -> value >= 0 && value <= GLFW.GLFW_MOUSE_BUTTON_LAST && mouse.test(value);
            case SCANCODE -> {
                int keysym = SCANCODES.computeIfAbsent(value, VoiceHoldKeys::findKeysym);
                yield keysym != GLFW.GLFW_KEY_UNKNOWN && keyboard.test(keysym);
            }
        };
    }

    private static boolean isTyping(ContainerEventHandler container) {
        var focused = container.getFocused();
        while (focused instanceof ContainerEventHandler nested) focused = nested.getFocused();
        if (focused instanceof EditBox box && box.isFocused()) return true;
        // Some vanilla containers focus their text field directly instead of setting Screen#getFocused.
        return container.children().stream().anyMatch(child -> child instanceof EditBox box && box.isFocused());
    }

    private static int findKeysym(int scan) {
        if (scan < 0) return GLFW.GLFW_KEY_UNKNOWN;
        for (int key = GLFW.GLFW_KEY_SPACE; key <= GLFW.GLFW_KEY_LAST; key++) {
            if (GLFW.glfwGetKeyScancode(key) == scan) return key;
        }
        return GLFW.GLFW_KEY_UNKNOWN;
    }
}
