package com.arthur.packetsizetracker.client;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class PacketSizeUtil {
    private static final int GREEN_THRESHOLD_BYTES = 100 * 1024;
    private static final int YELLOW_THRESHOLD_BYTES = 500 * 1024;
    private static final int RED_THRESHOLD_BYTES = 1536 * 1024;
    private static final long MB_BYTES = 1024L * 1024L;

    private PacketSizeUtil() {
    }

    static int getNetworkPacketSizeBytes(ItemStack stack, Minecraft mc) {
        try {
            RegistryAccess registryAccess = mc.level != null ? mc.level.registryAccess() : RegistryAccess.EMPTY;

            RegistryFriendlyByteBuf buf = createRegistryFriendlyByteBuf(registryAccess);
            Object codec = resolveItemStackPacketCodec();

            // StreamCodec<RegistryFriendlyByteBuf, ItemStack>#encode(B, V) < -- W Mojang Please Deobfuscate your game
            Method encode = resolveStreamCodecEncode(codec);
            encode.invoke(codec, buf, stack);

            return buf.writerIndex();
        } catch (Throwable t) {
            return -1;
        }
    }

    static ChatFormatting colorForSize(int bytes) {
        if (bytes >= RED_THRESHOLD_BYTES) {
            return ChatFormatting.RED;
        }
        if (bytes >= YELLOW_THRESHOLD_BYTES) {
            return ChatFormatting.YELLOW;
        }
        return ChatFormatting.GREEN;
    }

    static String formatKb(int bytes) {
        return String.format("%.2f", bytes / 1024.0);
    }

    static String formatKb(long bytes) {
        return String.format("%.2f", bytes / 1024.0);
    }

    static String formatMb(long bytes) {
        return String.format("%.2f", bytes / (double) MB_BYTES);
    }

    static HumanSize formatHuman(long bytes) {
        if (bytes >= MB_BYTES) {
            return new HumanSize(formatMb(bytes), "MB");
        }
        return new HumanSize(formatKb(bytes), "KB");
    }

    static void renderTooltip(ItemStack stack, int sizeBytes, int packetLimitBytes, List<Component> lines) {
        ChatFormatting color = colorForSize(sizeBytes);
        HumanSize human = formatHuman(sizeBytes);

        lines.add(Component.translatable(
                "tooltip.packetsizetracker.packet_size",
                String.valueOf(sizeBytes),
                human.value(),
                human.unit()
        ).withStyle(color));

        if (sizeBytes > packetLimitBytes) {
            lines.add(Component.translatable("tooltip.packetsizetracker.packet_limit_exceeded")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        }

        int count = stack.getCount();
        if (count > 1) {
            long hypotheticalTotal = (long) sizeBytes * (long) count;
            ChatFormatting totalColor = colorForSize((int) Math.min(hypotheticalTotal, (long) Integer.MAX_VALUE));
            HumanSize totalHuman = formatHuman(hypotheticalTotal);
            lines.add(Component.translatable(
                    "tooltip.packetsizetracker.stack_total",
                    String.valueOf(count),
                    String.valueOf(hypotheticalTotal),
                    totalHuman.value(),
                    totalHuman.unit()
            ).withStyle(totalColor));
        }
    }

    static List<ComponentSizeEntry> getTopHeaviestComponents(ItemStack stack, Minecraft mc, int limit) {
        List<ComponentSizeEntry> result = new ArrayList<>();

        try {
            Object componentMap = getComponentMap(stack);
            if (componentMap == null) {
                return result;
            }

            RegistryAccess registryAccess = mc.level != null ? mc.level.registryAccess() : RegistryAccess.EMPTY;

            Iterable<?> iterable = (Iterable<?>) componentMap;
            for (Object typedComponent : iterable) {
                Object type = invokeNoArg(typedComponent, "type");
                Object value = invokeNoArg(typedComponent, "value");
                if (type == null) {
                    continue;
                }

                String id = resolveComponentTypeId(type);
                int bytes = getComponentPayloadSizeBytes(type, value, registryAccess);
                if (bytes >= 0) {
                    result.add(new ComponentSizeEntry(id, bytes));
                }
            }

            result.sort(Comparator.comparingInt(ComponentSizeEntry::sizeBytes).reversed());
            if (result.size() > limit) {
                return result.subList(0, limit);
            }
            return result;
        } catch (Throwable t) {
            return result;
        }
    }

    private static RegistryFriendlyByteBuf createRegistryFriendlyByteBuf(RegistryAccess registryAccess) throws Exception {
        ByteBuf backing = Unpooled.buffer();

        // Try the expected constructor signature: (ByteBuf, RegistryAccess)
        for (Constructor<?> c : RegistryFriendlyByteBuf.class.getConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 2 && ByteBuf.class.isAssignableFrom(p[0]) && RegistryAccess.class.isAssignableFrom(p[1])) {
                return (RegistryFriendlyByteBuf) c.newInstance(backing, registryAccess);
            }
            if (p.length == 2 && RegistryAccess.class.isAssignableFrom(p[0]) && ByteBuf.class.isAssignableFrom(p[1])) {
                return (RegistryFriendlyByteBuf) c.newInstance(registryAccess, backing);
            }
        }

        // Fallback: try any 1-arg (RegistryAccess) constructor and hope it allocates internally
        for (Constructor<?> c : RegistryFriendlyByteBuf.class.getConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 1 && RegistryAccess.class.isAssignableFrom(p[0])) {
                return (RegistryFriendlyByteBuf) c.newInstance(registryAccess);
            }
        }

        throw new NoSuchMethodException("No usable RegistryFriendlyByteBuf constructor found");
    }

    private static Object resolveItemStackPacketCodec() throws Exception {
        // ItemStack.PACKET_CODEC

        for (String name : List.of("PACKET_CODEC", "STREAM_CODEC", "OPTIONAL_STREAM_CODEC")) {
            try {
                Field f = ItemStack.class.getField(name);
                return f.get(null);
            } catch (NoSuchFieldException ignored) {
            }
        }
        for (Field f : ItemStack.class.getFields()) {
            if (!Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (f.getType().getName().endsWith("StreamCodec")) {
                return f.get(null);
            }
        }

        throw new NoSuchFieldException("Could not resolve ItemStack PACKET_CODEC/STREAM_CODEC field");
    }

    private static Object getComponentMap(ItemStack stack) {
        try {
            Method m = ItemStack.class.getMethod("getComponents");
            return m.invoke(stack);
        } catch (Throwable ignored) {
        }

        for (Method m : ItemStack.class.getMethods()) {
            if (m.getParameterCount() == 0 && Iterable.class.isAssignableFrom(m.getReturnType())) {
                try {
                    return m.invoke(stack);
                } catch (Throwable ignored) {
                }
            }
        }

        return null;
    }

    private static int getComponentPayloadSizeBytes(Object componentType, Object value, RegistryAccess registryAccess) {
        try {
            Object streamCodec = invokeNoArg(componentType, "streamCodec");
            if (streamCodec == null) {
                streamCodec = invokeNoArg(componentType, "codec");
            }
            if (streamCodec == null) {
                return -1;
            }

            RegistryFriendlyByteBuf buf = createRegistryFriendlyByteBuf(registryAccess);
            Method encode = resolveStreamCodecEncode(streamCodec);
            encode.invoke(streamCodec, buf, value);
            return buf.writerIndex();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static Method resolveStreamCodecEncode(Object streamCodec) throws NoSuchMethodException {
        // Under Mojang mappings, generics are erased and the signature is typically
        // encode(RegistryFriendlyByteBuf, <T>) rather than encode(Object, Object).
        for (Method m : streamCodec.getClass().getMethods()) {
            if (!m.getName().equals("encode")) {
                continue;
            }
            if (m.getParameterCount() != 2) {
                continue;
            }
            m.setAccessible(true);
            return m;
        }

        throw new NoSuchMethodException("No encode method found on StreamCodec: " + streamCodec.getClass().getName());
    }

    private static String resolveComponentTypeId(Object componentType) {
        try {
            Class<?> builtInRegistries = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            Field f = builtInRegistries.getField("DATA_COMPONENT_TYPE");
            Object registry = f.get(null);

            Method getKey = registry.getClass().getMethod("getKey", Object.class);
            Object key = getKey.invoke(registry, componentType);
            return String.valueOf(key);
        } catch (Throwable t) {
            return String.valueOf(componentType);
        }
    }

    private static Object invokeNoArg(Object instance, String methodName) {
        try {
            Method m = instance.getClass().getMethod(methodName);
            return m.invoke(instance);
        } catch (Throwable t) {
            return null;
        }
    }

    record ComponentSizeEntry(String id, int sizeBytes) {
    }

    record HumanSize(String value, String unit) {
    }
}
