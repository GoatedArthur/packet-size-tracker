package com.arthur.packetsizetracker.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.Slot;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

public final class PacketSizeTrackerClient implements ClientModInitializer {
    private static final int PACKET_LIMIT_BYTES = 2 * 1024 * 1024;
    private static final int PLAYER_INVENTORY_SLOTS = 36;

    @Override
    public void onInitializeClient() {
        ItemTooltipCallback.EVENT.register(PacketSizeTrackerClient::appendTooltip);
        ScreenEvents.BEFORE_INIT.register(PacketSizeTrackerClient::onScreenBeforeInit);
    }

    private static void onScreenBeforeInit(Minecraft client, Screen screen, int scaledWidth, int scaledHeight) {
        if (!(screen instanceof AbstractContainerScreen<?> containerScreen)) {
            return;
        }

        if (!(containerScreen.getMenu() instanceof ChestMenu)) {
            return;
        }

        ScreenEvents.afterRender(screen).register((screen1, graphics, mouseX, mouseY, tickDelta) ->
                renderChestTotalOverlay(client, containerScreen, graphics));
    }

    private static void appendTooltip(ItemStack stack, Item.TooltipContext context, TooltipFlag tooltipType, List<Component> lines) {
        if (stack == null || stack.isEmpty()) {
            return;
        }

        var mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }

        int sizeBytes = PacketSizeUtil.getNetworkPacketSizeBytes(stack, mc);
        if (sizeBytes < 0) {
            return;
        }

        PacketSizeUtil.renderTooltip(stack, sizeBytes, PACKET_LIMIT_BYTES, lines);

        if (isShiftDown(mc)) {
            var top = PacketSizeUtil.getTopHeaviestComponents(stack, mc, 3);
            if (!top.isEmpty()) {
                lines.add(Component.translatable("tooltip.packetsizetracker.component_header"));
                for (var entry : top) {
                    lines.add(Component.translatable(
                            "tooltip.packetsizetracker.component_line",
                            entry.id(),
                            String.valueOf(entry.sizeBytes())
                    ));
                }
            }
        }
    }

    private static boolean isShiftDown(Minecraft mc) {
        if (mc == null || mc.getWindow() == null) {
            return false;
        }
        long window = resolveGlfwWindowHandle(mc.getWindow());
        if (window == 0L) {
            return false;
        }
        return GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS
                || GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS;
    }

    private static long resolveGlfwWindowHandle(Object window) {
        //mappings
        try {
            for (String name : new String[]{"getWindow", "getWindowHandle", "getHandle", "window"}) {
                try {
                    Method m = window.getClass().getMethod(name);
                    if (m.getReturnType() == long.class && m.getParameterCount() == 0) {
                        return (long) m.invoke(window);
                    }
                } catch (NoSuchMethodException ignored) {
                }
            }

            for (Method m : window.getClass().getMethods()) {
                if (m.getReturnType() == long.class && m.getParameterCount() == 0) {
                    return (long) m.invoke(window);
                }
            }

            for (Field f : window.getClass().getDeclaredFields()) {
                if (f.getType() == long.class) {
                    f.setAccessible(true);
                    return f.getLong(window);
                }
            }
        } catch (Throwable ignored) {
        }

        return 0L;
    }

    private static void renderChestTotalOverlay(Minecraft mc, AbstractContainerScreen<?> screen, GuiGraphics graphics) {
        if (mc == null) {
            return;
        }

        AbstractContainerMenu menu = screen.getMenu();
        List<Slot> slots = getMenuSlots(menu);
        int containerSlots = Math.max(0, slots.size() - PLAYER_INVENTORY_SLOTS);

        long total = 0L;
        for (int i = 0; i < containerSlots; i++) {
            Slot slot = slots.get(i);
            ItemStack stack = slot.getItem();
            if (stack == null || stack.isEmpty()) {
                continue;
            }

            int bytes = PacketSizeUtil.getNetworkPacketSizeBytes(stack, mc);
            if (bytes > 0) {
                total += bytes;
            }
        }

        var human = PacketSizeUtil.formatHuman(total);
        Component line = Component.translatable(
                "tooltip.packetsizetracker.container_total",
                String.valueOf(total),
                human.value(),
                human.unit()
        );

        int color = toRgb(PacketSizeUtil.colorForSize((int) Math.min(total, (long) Integer.MAX_VALUE)));
        Font font = screen.getFont();
        graphics.drawString(font, line, 8, 8, color, true);
    }

    @SuppressWarnings("unchecked")
    private static List<Slot> getMenuSlots(AbstractContainerMenu menu) {
        // More Mapping ik its shitty but yea
        try {
            Field f = AbstractContainerMenu.class.getDeclaredField("slots");
            f.setAccessible(true);
            Object v = f.get(menu);
            if (v instanceof List<?> list) {
                return (List<Slot>) list;
            }
        } catch (Throwable ignored) {
        }

        try {
            Method m = menu.getClass().getMethod("slots");
            Object v = m.invoke(menu);
            if (v instanceof List<?> list) {
                return (List<Slot>) list;
            }
        } catch (Throwable ignored) {
        }

        return Collections.emptyList();
    }

    private static int toRgb(net.minecraft.ChatFormatting formatting) {
        Integer c = formatting.getColor();
        return c != null ? (0xFF000000 | c) : 0xFFFFFFFF;
    }
}
