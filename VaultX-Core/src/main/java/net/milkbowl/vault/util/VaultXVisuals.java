package net.milkbowl.vault.util;

import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

public class VaultXVisuals {

    private static final Sound SUCCESS_SOUND = getSound("ENTITY_EXPERIENCE_ORB_PICKUP", "ORB_PICKUP");
    private static final Sound FAILURE_SOUND = getSound("ENTITY_VILLAGER_NO", "VILLAGER_NO", "BLOCK_NOTE_BLOCK_BASS", "NOTE_BASS");

    private static volatile boolean configLoaded = false;
    private static volatile boolean soundsEnabled = true;
    private static volatile float soundVolume = 0.8f;
    private static volatile boolean actionbarEnabled = true;

    private static final ThreadLocal<DecimalFormat> AMOUNT_FMT_DEC = ThreadLocal.withInitial(() ->
            new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US)));
    private static final ThreadLocal<DecimalFormat> AMOUNT_FMT_INT = ThreadLocal.withInitial(() ->
            new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US)));

    // Cached Bungee Chat API handles (resolved once)
    private static final boolean BUNGEE_AVAILABLE;
    private static final Class<?> BUNGEE_CHAT_MSG_TYPE_CLASS;
    private static final Object BUNGEE_ACTION_BAR_TYPE;
    private static final Class<?> BUNGEE_BASE_COMPONENT_ARRAY_CLASS;
    private static final Constructor<?> BUNGEE_TEXT_COMPONENT_CTOR;
    private static volatile Method cachedSpigotSendMethod;

    // Cached legacy NMS fallback handles (resolved lazily once if Bungee path is unavailable)
    private static volatile boolean nmsResolved = false;
    private static volatile Constructor<?> nmsChatComponentCtor;
    private static volatile Constructor<?> nmsPacketPlayOutChatCtor;
    private static volatile Method nmsGetHandleMethod;
    private static volatile java.lang.reflect.Field nmsPlayerConnectionField;
    private static volatile Method nmsSendPacketMethod;

    static {
        Class<?> msgTypeCls = null;
        Object actionBar = null;
        Class<?> baseCompArrayCls = null;
        Constructor<?> textCompCtor = null;
        boolean available = false;
        try {
            msgTypeCls = Class.forName("net.md_5.bungee.api.ChatMessageType");
            actionBar = msgTypeCls.getField("ACTION_BAR").get(null);
            Class<?> baseCompCls = Class.forName("net.md_5.bungee.api.chat.BaseComponent");
            baseCompArrayCls = Array.newInstance(baseCompCls, 0).getClass();
            textCompCtor = Class.forName("net.md_5.bungee.api.chat.TextComponent").getConstructor(String.class);
            available = true;
        } catch (Throwable ignored) {
        }
        BUNGEE_AVAILABLE = available;
        BUNGEE_CHAT_MSG_TYPE_CLASS = msgTypeCls;
        BUNGEE_ACTION_BAR_TYPE = actionBar;
        BUNGEE_BASE_COMPONENT_ARRAY_CLASS = baseCompArrayCls;
        BUNGEE_TEXT_COMPONENT_CTOR = textCompCtor;
    }

    private static Sound getSound(String... names) {
        for (String name : names) {
            try {
                return Sound.valueOf(name);
            } catch (IllegalArgumentException ignored) {}
        }
        return null;
    }

    public static void refreshConfig(FileConfiguration config) {
        if (config == null) return;
        soundsEnabled = config.getBoolean("visuals.sounds.enabled", true);
        soundVolume = (float) config.getDouble("visuals.sounds.volume", 0.8);
        actionbarEnabled = config.getBoolean("visuals.actionbar.enabled", true);
        configLoaded = true;
    }

    private static void ensureConfigLoaded() {
        if (configLoaded) return;
        try {
            if (Bukkit.getServer() != null && Bukkit.getPluginManager() != null) {
                Plugin plugin = Bukkit.getPluginManager().getPlugin("Vault");
                if (plugin != null) {
                    refreshConfig(plugin.getConfig());
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        configLoaded = true;
    }

    public static boolean areNotificationsEnabled() {
        ensureConfigLoaded();
        return soundsEnabled || actionbarEnabled;
    }

    /**
     * Plays a transaction success sound.
     */
    public static void playSuccessSound(Player player) {
        ensureConfigLoaded();
        if (!soundsEnabled || player == null || SUCCESS_SOUND == null) {
            return;
        }
        player.playSound(player.getLocation(), SUCCESS_SOUND, soundVolume, 1.2f);
    }

    /**
     * Plays a transaction failure/withdrawn sound.
     */
    public static void playFailureSound(Player player) {
        ensureConfigLoaded();
        if (!soundsEnabled || player == null || FAILURE_SOUND == null) {
            return;
        }
        player.playSound(player.getLocation(), FAILURE_SOUND, soundVolume, 1.0f);
    }

    /**
     * Sends a color actionbar notification for gain/loss.
     * Example: + 1,500$ or - 50 Gems
     */
    public static void sendTransactionNotification(Player player, String currency, double amount, boolean isDeposit) {
        if (player == null) return;
        ensureConfigLoaded();

        if (soundsEnabled) {
            if (isDeposit) {
                if (SUCCESS_SOUND != null) {
                    player.playSound(player.getLocation(), SUCCESS_SOUND, soundVolume, 1.2f);
                }
            } else {
                if (FAILURE_SOUND != null) {
                    player.playSound(player.getLocation(), FAILURE_SOUND, soundVolume, 1.0f);
                }
            }
        }

        if (!actionbarEnabled) {
            return;
        }

        String formattedAmount = (amount == (long) amount)
                ? AMOUNT_FMT_INT.get().format((long) amount)
                : AMOUNT_FMT_DEC.get().format(amount);

        String curName = (currency == null || currency.equalsIgnoreCase("default")) ? "$" : " " + currency.toUpperCase();
        String message = (isDeposit ? "§a§l+ " : "§c§l- ") + formattedAmount + curName;

        if (BUNGEE_AVAILABLE) {
            try {
                Player.Spigot spigot = player.spigot();
                Method sendMethod = cachedSpigotSendMethod;
                if (sendMethod == null) {
                    sendMethod = spigot.getClass().getMethod("sendMessage", BUNGEE_CHAT_MSG_TYPE_CLASS, BUNGEE_BASE_COMPONENT_ARRAY_CLASS);
                    cachedSpigotSendMethod = sendMethod;
                }
                Object textComponent = BUNGEE_TEXT_COMPONENT_CTOR.newInstance(message);
                Object array = Array.newInstance(BUNGEE_BASE_COMPONENT_ARRAY_CLASS.getComponentType(), 1);
                Array.set(array, 0, textComponent);
                sendMethod.invoke(spigot, BUNGEE_ACTION_BAR_TYPE, array);
                return;
            } catch (Throwable ignored) {
            }
        }

        sendLegacyNmsActionBar(player, message);
    }

    private static void sendLegacyNmsActionBar(Player player, String message) {
        try {
            if (!nmsResolved) {
                synchronized (VaultXVisuals.class) {
                    if (!nmsResolved) {
                        String nmsVersion = Bukkit.getServer().getClass().getPackage().getName().split("\\.")[3];
                        Class<?> chatCompCls = Class.forName("net.minecraft.server." + nmsVersion + ".ChatComponentText");
                        Class<?> iChatBaseCls = Class.forName("net.minecraft.server." + nmsVersion + ".IChatBaseComponent");
                        Class<?> packetPlayOutChatCls = Class.forName("net.minecraft.server." + nmsVersion + ".PacketPlayOutChat");
                        Class<?> packetCls = Class.forName("net.minecraft.server." + nmsVersion + ".Packet");
                        nmsChatComponentCtor = chatCompCls.getConstructor(String.class);
                        nmsPacketPlayOutChatCtor = packetPlayOutChatCls.getConstructor(iChatBaseCls, byte.class);
                        nmsGetHandleMethod = player.getClass().getMethod("getHandle");
                        Class<?> entityPlayerCls = nmsGetHandleMethod.getReturnType();
                        nmsPlayerConnectionField = entityPlayerCls.getField("playerConnection");
                        nmsSendPacketMethod = nmsPlayerConnectionField.getType().getMethod("sendPacket", packetCls);
                        nmsResolved = true;
                    }
                }
            }
            if (nmsSendPacketMethod != null) {
                Object chatComponent = nmsChatComponentCtor.newInstance(message);
                Object packet = nmsPacketPlayOutChatCtor.newInstance(chatComponent, (byte) 2);
                Object nmsPlayer = nmsGetHandleMethod.invoke(player);
                Object playerConnection = nmsPlayerConnectionField.get(nmsPlayer);
                nmsSendPacketMethod.invoke(playerConnection, packet);
                return;
            }
        } catch (Throwable ignored) {
            nmsResolved = true;
        }
        player.sendMessage(message);
    }
}
