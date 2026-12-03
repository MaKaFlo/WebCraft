package de.p300.webcraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ItemSupplier;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * WebCraft for Fabric servers (and so for "vanilla" with Fabric installed). Same features and the same
 * browser protocol as the Paper plugin; settings in config/webcraft/webcraft.properties.
 */
public final class WcMod implements ModInitializer, WcHost {

    private static final Pattern NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{3,13}$");
    private static final int MAX_PENDING_BLOCKS = 20000;
    private static final int MAX_ENTITIES = 120;
    private static final org.slf4j.Logger SLF = org.slf4j.LoggerFactory.getLogger("WebCraft");

    // Settings
    private String host;
    private int port;
    private String worldName;
    private String namePrefix;
    private int maxPlayers;
    private int viewDistance;
    private int chunksPerTick;
    private double entityRange;
    private List<String> allowedOrigins;
    private boolean logBlocks;
    private boolean mojangAssets;

    private final Logger logger = julBridge();
    private final File dataFolder = FabricLoader.getInstance().getConfigDir().resolve("webcraft").toFile();
    private volatile MinecraftServer server;
    private BlockPalette palette;
    private WcSkins skins;
    private WcLinks links;
    private WcAccounts accounts;
    private boolean passwords, selfRegister, selfRename;
    private int renameWaitDays;
    private WcRenames renames;
    private String webUrl;
    private WcAdmin admin;
    private WcLang lang;
    private WcSounds sounds;
    private WcServer socket;
    private WcTextures textures;
    private WcBlockLog blockLog;
    private ExecutorService encoder;
    private final Map<Integer, WcSession> sessions = new ConcurrentHashMap<>(); // logged-in sessions
    private final Map<UUID, WcSession> byPlayer = new ConcurrentHashMap<>();
    private final Set<BlockAt> pendingBlocks = new HashSet<>();
    private final List<Later> later = new ArrayList<>();
    private long tickCounter;

    record BlockAt(ResourceKey<Level> dim, int x, int y, int z) {}

    private record Later(long tick, Runnable task) {}

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onInitialize() {
        WcVoice.instance = new WcVoice();   // Simple Voice Chat finds us through the "voicechat" entrypoint (WcVoiceSvc)
        ServerLifecycleEvents.SERVER_STARTED.register(this::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> stop());
        ServerTickEvents.END_SERVER_TICK.register(s -> tick());
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> registerCommands(dispatcher));
        // Minecraft players linked with WebCraft: keep their name current (names can change)
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register((handler, sender, srv) -> {
            if (links != null && !byPlayer.containsKey(handler.player.getUUID())) links.seen(handler.player.getUUID(), handler.player.getGameProfile().name());
        });
        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (player instanceof ServerPlayer sp) {
                logBlock(sp, "break", pos, state);
                queueBlockCheck(level.dimension(), pos.getX(), pos.getY() + 1, pos.getZ()); // flowers, torches on top
            }
        });
    }

    private void start(MinecraftServer server) {
        this.server = server;
        loadSettings();
        palette = new BlockPalette(logger);
        textures = new WcTextures(dataFolder, logger);
        textures.load();
        blockLog = new WcBlockLog(new File(dataFolder, "blocklog.csv"), logger);
        skins = new WcSkins(new File(dataFolder, "skins").toPath(), logger);
        links = new WcLinks(new File(dataFolder, "links.json").toPath(), logger);
        accounts = new WcAccounts(new File(dataFolder, "passwords.json").toPath(), logger);
        renames = new WcRenames(new File(dataFolder, "renames.json").toPath(), logger);
        admin = new WcAdmin(this, accounts, links, renames, new WcAdmin.Platform() {
            public String namePrefix() { return namePrefix; }
            public List<String> online() {
                List<String> out = new ArrayList<>();
                for (WcSession x : sessions.values()) if (x.account != null) out.add(x.account);
                return out;
            }
            public void whitelist(String account) {
                var players = server.getPlayerList();
                if (!players.isUsingWhitelist()) return;
                players.getWhiteList().add(new net.minecraft.server.players.UserWhiteListEntry(new NameAndId(renames.uuidOf(account), account)));
                try {
                    players.getWhiteList().save();
                } catch (IOException e) {
                    logger.log(java.util.logging.Level.WARNING, "Could not save the whitelist", e);
                }
            }
            public boolean kick(String account) {
                for (WcSession x : sessions.values()) {
                    if (account.equalsIgnoreCase(x.account) && x.fake != null) {
                        x.fake.kick("Von einem Admin rausgeworfen");
                        return true;
                    }
                }
                return false;
            }
            public boolean selfRegister() { return selfRegister; }
            public Map<String, UUID> minecraftPlayers() {
                // Everyone in the server's usercache.json plus who is online, without WebCraft's own players
                Map<String, UUID> out = new HashMap<>();
                try {
                    var file = server.getServerDirectory().resolve("usercache.json");
                    if (java.nio.file.Files.exists(file)) {
                        for (var e : com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonArray()) {
                            var o = e.getAsJsonObject();
                            out.put(o.get("name").getAsString(), UUID.fromString(o.get("uuid").getAsString()));
                        }
                    }
                } catch (Exception ex) {
                    logger.log(java.util.logging.Level.FINE, "Could not read usercache.json", ex);
                }
                for (ServerPlayer pl : server.getPlayerList().getPlayers()) out.put(pl.getGameProfile().name(), pl.getUUID());
                out.keySet().removeIf(n -> n.toLowerCase().startsWith(namePrefix.toLowerCase()));
                for (WcSession x : sessions.values()) if (x.name != null) out.remove(x.name);
                return out;
            }
            public boolean playedBefore(UUID uuid) { return usercache().containsValue(uuid); }
            public UUID knownUuid(String name) {
                for (var e : usercache().entrySet()) if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
                return null;
            }
            public boolean nameOnline(String name) { return server.getPlayerList().getPlayerByName(name) != null; }
            public void renamed(String oldAccount, String newAccount) {
                for (WcSession x : new ArrayList<>(sessions.values())) {
                    if (oldAccount.equalsIgnoreCase(x.account)) {
                        relogin(x, "Du heißt jetzt " + newAccount + ". Du wirst neu verbunden ...", newAccount.substring(namePrefix.length()));
                        return;
                    }
                }
            }
        });
        WcAssets assets = new WcAssets(new File(dataFolder, "assets").toPath(), logger);
        lang = new WcLang(assets, mojangAssets);
        sounds = new WcSounds(assets, mojangAssets, new File(dataFolder, "sounds.zip").toPath());
        encoder = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "WebCraft chunk encoder");
            t.setDaemon(true);
            return t;
        });
        startSocket();
    }

    private void stop() {
        stopSocket();
        for (WcSession s : new ArrayList<>(sessions.values())) {
            s.closed = true;
            if (s.fake != null) s.fake.remove();
        }
        sessions.clear();
        byPlayer.clear();
        if (encoder != null) encoder.shutdownNow();
        server = null;
    }

    private void loadSettings() {
        Path file = dataFolder.toPath().resolve("webcraft.properties");
        Properties p = new Properties();
        try {
            Files.createDirectories(dataFolder.toPath());
            if (!Files.exists(file)) {
                try (var in = WcMod.class.getResourceAsStream("/webcraft.properties")) {
                    if (in != null) Files.copy(in, file);
                }
            }
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(r);
            }
        } catch (IOException e) {
            logger.log(java.util.logging.Level.WARNING, "Could not read " + file + ", using the defaults", e);
        }
        host = p.getProperty("host", "0.0.0.0").trim();
        port = intProp(p, "port", 25007);
        worldName = p.getProperty("world", "").trim();
        namePrefix = p.getProperty("name-prefix", "wc_").trim();
        maxPlayers = intProp(p, "max-players", 10);
        viewDistance = Math.max(2, Math.min(16, intProp(p, "view-distance", 6)));
        chunksPerTick = Math.max(1, intProp(p, "chunks-per-tick", 3));
        entityRange = intProp(p, "entity-range", 64);
        allowedOrigins = Arrays.stream(p.getProperty("allowed-origins", "").split(","))
                .map(String::trim).filter(o -> !o.isEmpty()).toList();
        logBlocks = Boolean.parseBoolean(p.getProperty("log-blocks", "true").trim());
        mojangAssets = Boolean.parseBoolean(p.getProperty("mojang-assets", "false").trim());
        passwords = Boolean.parseBoolean(p.getProperty("passwords", "true").trim());
        selfRegister = Boolean.parseBoolean(p.getProperty("self-register", "true").trim());
        selfRename = Boolean.parseBoolean(p.getProperty("self-rename", "true").trim());
        try { renameWaitDays = Math.max(0, Integer.parseInt(p.getProperty("rename-wait-days", "7").trim())); } catch (NumberFormatException e) { renameWaitDays = 7; }
        webUrl = p.getProperty("web-url", "").trim();
    }

    private static int intProp(Properties p, String key, int fallback) {
        try {
            return Integer.parseInt(p.getProperty(key, String.valueOf(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void startSocket() {
        socket = new WcServer(this, new InetSocketAddress(host, port), allowedOrigins);
        socket.start();
    }

    private void stopSocket() {
        if (socket == null) return;
        try {
            socket.stop(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        socket = null;
    }

    MinecraftServer server() {
        return server;
    }

    @Override
    public void runSync(Runnable r) {
        MinecraftServer s = server;
        if (s == null) return;
        if (s.isSameThread()) r.run();
        else s.execute(r);
    }

    @Override
    public Logger logger() {
        return logger;
    }

    /** The shared code logs with java.util.logging; send that to the server log. */
    private static Logger julBridge() {
        Logger l = Logger.getLogger("WebCraft");
        l.setUseParentHandlers(false);
        l.addHandler(new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord rec) {
                String msg = rec.getMessage();
                if (rec.getLevel().intValue() >= java.util.logging.Level.SEVERE.intValue()) SLF.error(msg, rec.getThrown());
                else if (rec.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue()) SLF.warn(msg, rec.getThrown());
                else SLF.info(msg);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return l;
    }

    private ServerLevel joinLevel() {
        if (worldName != null && !worldName.isEmpty()) {
            Identifier id = Identifier.tryParse(worldName);
            ServerLevel l = id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
            if (l != null) return l;
        }
        return server.overworld();
    }

    // ------------------------------------------------------------------ messages from the browser

    @Override
    public void handleMessage(WcSession s, JsonObject json) {
        if (s.closed || server == null) return;
        String type = str(json, "t");
        if (type == null) return;
        // Admin page (no player): token from /webcraft admin
        if (s.name == null && !s.helloSeen && admin.handle(s, type, json)) return;
        if (s.admin) return;
        if (!s.loggedIn()) {
            if ("hello".equals(type) && s.name == null && !s.helloSeen) {
                s.helloSeen = true;
                if ("single".equals(str(json, "mode"))) {
                    // Own worlds at run time need a Paper server (vanilla has no API for new worlds)
                    JsonObject err = new JsonObject();
                    err.addProperty("t", "error");
                    err.addProperty("msg", "Einzelspieler gibt es nur auf Paper-Servern, nicht mit dem Fabric-Mod");
                    s.send(err);
                    s.conn.close(1000, "No single player");
                    return;
                }
                String name = str(json, "name"), skin = str(json, "skin"), pw = str(json, "pw");
                boolean register = json.has("register") && json.get("register").getAsBoolean();
                JsonObject[] refused = new JsonObject[1];
                // Password first (slow hash), then the skin of the chosen Minecraft account (asks Mojang): not on the server thread
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    if (name != null && renames.takenBy(namePrefix + name) != null) {
                        JsonObject e = new JsonObject();
                        e.addProperty("t", "error");
                        e.addProperty("msg", "Der Name " + name + " ist vergeben (ein Spieler hat sich umbenannt).");
                        refused[0] = e;
                        return;
                    }
                    if (passwords && name != null && NAME_PATTERN.matcher(name).matches()) {
                        WcAccounts.Result r = accounts.check(namePrefix + name, pw, register, selfRegister);
                        refused[0] = WcAccounts.refusal(r);
                        if (refused[0] != null) return;
                        if (r == WcAccounts.Result.REGISTERED) logger.info("WebCraft account " + namePrefix + name + " set its password");
                    }
                    // Linked with a Minecraft account: that account's skin
                    WcLinks.Account linked = name == null ? null : links.of(namePrefix + name);
                    String skinOf = skin != null && !skin.isBlank() ? skin.trim() : linked != null ? linked.name() : null;
                    if (skinOf != null) s.skin = skins.lookup(skinOf);
                }).whenComplete((ok, err) -> server.execute(() -> {
                    if (s.closed) return;
                    if (refused[0] != null) {
                        s.send(refused[0]);
                        s.conn.close(1000, "Login refused");
                        return;
                    }
                    login(s, name);
                }));
            }
            else if (s.name == null) s.conn.close(1008, "Login first");
            return;
        }
        if (s.fake.isRemoved()) return;
        WcFakePlayer f = s.fake;
        ServerPlayer p = f.handle();
        try {
            switch (type) {
                case "move" -> {
                    if (p.isDeadOrDying()) return;
                    double x = num(json, "x"), y = num(json, "y"), z = num(json, "z");
                    float yaw = (float) num(json, "yaw"), pitch = (float) num(json, "pitch");
                    if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                            || !Float.isFinite(yaw) || !Float.isFinite(pitch)) return;
                    f.move(x, y, z, yaw, Math.max(-90f, Math.min(90f, pitch)), bool(json, "g"));
                }
                case "input" -> f.input(bool(json, "f"), bool(json, "b"), bool(json, "l"), bool(json, "r"),
                        bool(json, "j"), bool(json, "s"), bool(json, "sp"));
                case "tp_ok" -> f.confirmTeleport(integer(json, "id"), num(json, "x"), num(json, "y"), num(json, "z"),
                        (float) num(json, "yaw"), (float) num(json, "pitch"));
                case "dig_start" -> {
                    int x = integer(json, "x"), y = integer(json, "y"), z = integer(json, "z");
                    int need = digTicks(p, x, y, z);       // before digging: an instant break makes it air
                    f.dig("start", x, y, z, integer(json, "face"));
                    sendDigInfo(s, x, y, z, need);
                }
                case "dig_stop" -> {
                    int x = integer(json, "x"), y = integer(json, "y"), z = integer(json, "z");
                    f.dig("stop", x, y, z, integer(json, "face"));
                    confirmBlocks(p.level().dimension(), x, y, z);
                }
                case "dig_abort" -> f.dig("abort", integer(json, "x"), integer(json, "y"), integer(json, "z"), integer(json, "face"));
                case "use_on" -> {
                    int x = integer(json, "x"), y = integer(json, "y"), z = integer(json, "z"), face = integer(json, "face");
                    ServerLevel level = p.level();
                    BlockPos target = new BlockPos(x, y, z);
                    BlockPos next = target.relative(net.minecraft.core.Direction.values()[Math.floorMod(face, 6)]);
                    BlockState beforeTarget = level.getBlockState(target), beforeNext = level.getBlockState(next);
                    f.useOn(x, y, z, face, num(json, "hx"), num(json, "hy"), num(json, "hz"));
                    // Placed a block (on the clicked side, or replacing grass/snow ...): write it to the block log
                    BlockState afterNext = level.getBlockState(next), afterTarget = level.getBlockState(target);
                    if (beforeNext != afterNext && !afterNext.isAir() && beforeNext.canBeReplaced()) logBlock(p, "place", next, afterNext);
                    else if (beforeTarget != afterTarget && beforeTarget.canBeReplaced() && !afterTarget.isAir()) logBlock(p, "place", target, afterTarget);
                    confirmBlocks(level.dimension(), x, y, z);
                }
                case "use" -> f.useItem();
                case "release" -> f.releaseUse();
                case "attack" -> f.attack(integer(json, "id"));
                case "punch" -> f.punch();
                case "interact" -> f.interact(integer(json, "id"), num(json, "hx"), num(json, "hy"), num(json, "hz"));
                case "button" -> { f.menuButton(integer(json, "id")); s.invDirty = true; }
                case "trade" -> { f.selectTrade(integer(json, "i")); s.invDirty = true; }
                case "skin" -> sendSkin(s, str(json, "h"));
                case "lang" -> sendLang(s, str(json, "l"));
                case "sound" -> sounds.ask(s, str(json, "e"));
                case "sfile" -> sounds.askFile(s, str(json, "h"));
                case "beacon" -> { f.beacon(str(json, "p"), str(json, "s")); s.invDirty = true; }
                case "glide" -> f.startGliding();
                case "sign" -> {
                    String[] lines = new String[4];
                    com.google.gson.JsonArray l = json.has("l") && json.get("l").isJsonArray() ? json.getAsJsonArray("l") : new com.google.gson.JsonArray();
                    for (int i = 0; i < 4; i++) {
                        String line = i < l.size() && l.get(i).isJsonPrimitive() ? l.get(i).getAsString() : "";
                        lines[i] = line.length() > 90 ? line.substring(0, 90) : line;
                    }
                    f.signUpdate(integer(json, "x"), integer(json, "y"), integer(json, "z"), bool(json, "front"), lines);
                }
                case "rename" -> { f.rename(str(json, "name")); s.invDirty = true; }
                case "swing" -> f.swing();   // only the animation (digging), no click
                case "slot" -> f.selectSlot(Math.max(0, Math.min(8, integer(json, "i"))));
                // The server assumes the client already took the item out (vanilla predicts drops): send the inventory again
                case "drop" -> { f.drop(bool(json, "all")); s.invDirty = true; }
                case "swap_hands" -> { f.swapHands(); s.invDirty = true; }
                case "inv_open" -> {
                    f.openOwnInventory();
                    s.screenOpen = true;
                    s.invDirty = true;
                }
                case "close" -> {
                    f.closeMenu();
                    s.screenOpen = false;
                    s.invDirty = true;
                }
                case "click" -> {
                    String mode = str(json, "mode");
                    f.click(integer(json, "slot"), integer(json, "btn"), mode == null ? "pickup" : mode);
                    s.invDirty = true;
                }
                case "creative" -> {
                    int slot = integer(json, "slot");
                    String key = str(json, "k");
                    if ((slot < 5 || slot > 45) && slot != -1) return; // -1 = mouse cursor
                    if (key == null || key.isEmpty()) {
                        if (slot == -1) f.creativeCarry(null); else f.creativeSet(slot, null);
                    } else {
                        Identifier id = Identifier.tryParse(key);
                        Optional<Holder.Reference<Item>> item = id == null ? Optional.empty() : BuiltInRegistries.ITEM.get(id);
                        if (item.isEmpty() || item.get().value() == net.minecraft.world.item.Items.AIR) return;
                        ItemStack stack = new ItemStack(item.get().value(), 1);
                        stack.setCount(Math.max(1, Math.min(stack.getMaxStackSize(), integer(json, "c"))));
                        if (slot == -1) f.creativeCarry(stack); else f.creativeSet(slot, stack);
                    }
                    s.invDirty = true;
                }
                case "items" -> sendItemList(s);
                case "resync" -> resync(s);
                case "pack_upload" -> uploadPack(s, p, str(json, "zip"));
                case "respawn" -> {
                    if (p.isDeadOrDying()) f.respawn();
                    s.statsDirty = true;
                }
                case "chat" -> {
                    String msg = str(json, "msg");
                    if (msg == null) return;
                    msg = msg.strip().replaceAll("\\p{Cntrl}", "");
                    if (msg.isEmpty()) return;
                    if (msg.length() > 256) msg = msg.substring(0, 256);
                    chat(p, msg);
                }
                default -> { }
            }
        } catch (Exception e) {
            logger.log(java.util.logging.Level.WARNING, "WebCraft: action '" + type + "' of " + s.name + " failed", e);
        }
    }

    /** Chat line or /command from the browser, like a Minecraft client would send it. */
    private void chat(ServerPlayer p, String msg) {
        if (msg.startsWith("/")) {
            server.getCommands().performPrefixedCommand(p.createCommandSourceStack(), msg.substring(1));
            return;
        }
        // Browsers have no chat signing keys: an unsigned message, like on servers without secure chat
        server.getPlayerList().broadcastChatMessage(PlayerChatMessage.unsigned(p.getUUID(), msg), p, ChatType.bind(ChatType.CHAT, p));
    }

    /** A skin picture for the browser (downloaded once, then from config/webcraft/skins/). */
    /** Names of blocks, items and mobs in the browser's language (loaded from Mojang once). */
    private void sendLang(WcSession s, String code) {
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            JsonObject m = lang.message(code);
            if (m != null) s.send(m);
        });
    }

    private void sendSkin(WcSession s, String hash) {
        if (hash == null || s.skinsAsked.size() > 200 || !s.skinsAsked.add(hash)) return;
        java.util.concurrent.CompletableFuture.runAsync(() -> s.send(skins.message(hash, skins.picture(hash))));
    }

    private void login(WcSession s, String rawName) {
        if (rawName == null || !NAME_PATTERN.matcher(rawName).matches()) {
            fail(s, "Name must be 3-13 characters: letters, digits or _");
            return;
        }
        String accountName = namePrefix + rawName;
        // Linked with a Minecraft account (/webcraft link): play as that account (same player, same items)
        WcLinks.Account linked = links.of(accountName);
        String fullName = linked != null ? linked.name() : accountName;
        // A renamed account keeps its UUID (renames.json), so its player data and mod data stay
        UUID uuid = linked != null ? linked.uuid() : renames.uuidOf(accountName);
        if (linked != null) {
            ServerPlayer java = server.getPlayerList().getPlayer(uuid);
            if (java != null && !byPlayer.containsKey(uuid)) {
                // Like Minecraft: the newest login wins; try again when the Java player is gone
                java.connection.disconnect(Component.literal("Du hast dich mit WebCraft eingeloggt."));
                if (s.loginTries++ < 20) {
                    later(5, () -> { if (!s.closed) login(s, rawName); });
                    return;
                }
            }
        }
        // Same WebCraft name logged in again (second tab, or the old connection died without closing):
        // like Minecraft, the new login wins and the old one is closed.
        WcSession old = findSession(fullName);
        if (old != null) {
            old.kicked("Du hast dich woanders mit diesem Namen eingeloggt.");
            handleDisconnect(old);
        }
        if (sessions.size() >= maxPlayers) {
            fail(s, "WebCraft is full right now, try again later");
            return;
        }
        PlayerList players = server.getPlayerList();
        if (players.getPlayerByName(fullName) != null || players.getPlayer(uuid) != null) {
            fail(s, "Name is already in use");
            return;
        }
        NameAndId id = new NameAndId(linked != null ? uuid : renames.uuidOf(accountName), linked != null ? fullName : accountName);
        if (players.getBans().isBanned(id)) {
            fail(s, "You are banned from this server");
            return;
        }
        if (players.isUsingWhitelist() && !players.isWhiteListed(id)) {
            fail(s, "Not on the whitelist. Ask an admin: /webcraft whitelist " + rawName);
            return;
        }

        s.name = fullName;
        s.account = accountName;
        try {
            s.fake = WcFakePlayer.join(this, s, fullName, uuid, joinLevel(), s.conn.getRemoteSocketAddress());
        } catch (Exception e) {
            logger.log(java.util.logging.Level.SEVERE, "WebCraft: could not create player " + fullName, e);
            fail(s, "Server error while joining, see server log");
            return;
        }
        ServerPlayer p = s.fake.handle();
        sessions.put(s.id, s);
        byPlayer.put(p.getUUID(), s);
        if (!validLocation(p)) {
            // Broken saved position: back to the world spawn on solid ground
            ServerLevel l = server.overworld();
            BlockPos spawn = server.getRespawnData().pos();
            l.getChunk(spawn.getX() >> 4, spawn.getZ() >> 4);
            int y = l.getHeight(Heightmap.Types.MOTION_BLOCKING, spawn.getX(), spawn.getZ());
            p.teleportTo(l, spawn.getX() + 0.5, y, spawn.getZ() + 0.5, Set.<Relative>of(), 0f, 0f, true);
        }
        freeFromBlocks(p);

        ServerLevel level = p.level();
        s.worldName = worldId(level);
        JsonObject welcome = new JsonObject();
        welcome.addProperty("t", "welcome");
        welcome.addProperty("name", fullName);
        welcome.addProperty("entityId", p.getId());
        skins.addTo(welcome, p.getGameProfile());   // own skin (F5, hand)
        addWorld(welcome, level);
        welcome.addProperty("viewDistance", viewDistance);
        addPos(welcome, p);
        s.send(welcome);
        JsonObject pack = textures.message();
        if (pack != null) s.send(pack);
        sendItemList(s);
        s.invDirty = true;
        s.statsDirty = true;
        updateChunks(s, true);
        logger.info(fullName + " joined via WebCraft from " + s.conn.getRemoteSocketAddress());
    }

    private void fail(WcSession s, String message) {
        JsonObject err = new JsonObject();
        err.addProperty("t", "error");
        err.addProperty("msg", message);
        s.send(err);
        s.conn.close(1000, message);
    }

    @Override
    public void handleDisconnect(WcSession s) {
        if (s.name == null || sessions.remove(s.id) == null) return;
        if (s.fake != null) {
            byPlayer.values().remove(s);
            if (!s.fake.isRemoved()) s.fake.remove();
        }
        logger.info(s.name + " left WebCraft");
    }

    /** Saved position inside blocks (e.g. after a lag correction): move up to the next free space. */
    private static void freeFromBlocks(ServerPlayer sp) {
        if (sp.level().noCollision(sp, sp.getBoundingBox().deflate(1.0E-3))) return;
        for (int dy = 1; dy <= 64; dy++) {
            double y = Math.floor(sp.getY()) + dy;
            if (y + 2 > sp.level().getMinY() + sp.level().getHeight()) break;
            AABB box = sp.getBoundingBox().move(0, y - sp.getY(), 0).deflate(1.0E-3);
            if (sp.level().noCollision(sp, box)) {
                sp.teleportTo(sp.level(), sp.getX(), y, sp.getZ(), Set.<Relative>of(), sp.getYRot(), sp.getXRot(), true);
                return;
            }
        }
    }

    private static boolean validLocation(ServerPlayer p) {
        return Double.isFinite(p.getX()) && Double.isFinite(p.getY()) && Double.isFinite(p.getZ())
                && Float.isFinite(p.getYRot()) && Float.isFinite(p.getXRot()) && Math.abs(p.getX()) < 3e7 && Math.abs(p.getZ()) < 3e7;
    }

    private static int digTicks(ServerPlayer p, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        BlockState b = p.level().getBlockState(pos);
        GameType mode = p.gameMode();
        float hardness = b.getDestroySpeed(p.level(), pos);
        if (b.isAir() || b.liquid()) return -1;
        if (mode == GameType.CREATIVE) return 0;
        if (hardness < 0 || mode == GameType.ADVENTURE || mode == GameType.SPECTATOR) return -1;
        float perTick = b.getDestroyProgress(p, p.level(), pos);
        return perTick >= 1f ? 0 : perTick <= 0f ? -1 : (int) Math.ceil(1f / perTick);
    }

    private void sendDigInfo(WcSession s, int x, int y, int z, int ticks) {
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "dig_info");
        msg.addProperty("x", x);
        msg.addProperty("y", y);
        msg.addProperty("z", z);
        msg.addProperty("ticks", ticks);
        s.send(msg);
    }

    // ------------------------------------------------------------------ per-tick work

    /** Voice chat: where all players are, and which browser plays which player. */
    private void voicePositions() {
        WcVoice voice = WcVoice.instance;
        if (voice == null) return;
        List<WcVoice.PlayerInfo> all = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            all.add(new WcVoice.PlayerInfo(p.getUUID(), p.getId(), p.level().dimension().identifier().toString(), p.getX(), p.getY(), p.getZ(),
                    p.getGameProfile().name()));
        }
        Map<WcSession, java.util.UUID> mine = new java.util.HashMap<>();
        for (WcSession s : sessions.values()) if (s.fake != null && !s.fake.isRemoved()) mine.put(s, s.fake.handle().getUUID());
        voice.update(all, mine);
    }

    private void tick() {
        if (server == null) return;
        tickCounter++;
        runLater();
        if (tickCounter % 4 == 0) voicePositions();
        if (sessions.isEmpty()) {
            pendingBlocks.clear();
            return;
        }
        for (WcSession s : sessions.values()) {
            if (s.closed || s.fake == null || s.fake.isRemoved()) continue;
            s.fake.tick();
            if (s.fake.isRemoved()) continue;
            ServerPlayer p = s.fake.handle();
            if (!worldId(p.level()).equals(s.worldName)) changeWorld(s, p);
            updateChunks(s, false);
            sendQueuedChunks(s);
            if (s.invDirty) {
                s.invDirty = false;
                sendInventory(s, p);
            }
            if (!s.blockChanges.isEmpty()) {
                JsonArray list = new JsonArray();
                Object[] c;
                int n = 0;
                while ((c = s.blockChanges.poll()) != null && n++ < 4096) {
                    BlockPos pos = (BlockPos) c[0];
                    JsonArray entry = new JsonArray();
                    entry.add(pos.getX());
                    entry.add(pos.getY());
                    entry.add(pos.getZ());
                    entry.add(palette.idOf((BlockState) c[1]));
                    list.add(entry);
                }
                JsonObject m = new JsonObject();
                m.addProperty("t", "blocks");
                m.add("list", list);
                s.sendWithPalette(palette, m);
            }
            JsonObject signs = WcSigns.take(s.signChanges, s.fake.handle().level());
            if (signs != null) s.send(signs);
            // Elytra: the browser flies itself, the server decides when gliding starts and stops (ground, water, no elytra)
            boolean gliding = s.fake.handle().isFallFlying();
            if (gliding != s.gliding) {
                s.gliding = gliding;
                JsonObject g = new JsonObject();
                g.addProperty("t", "glide");
                g.addProperty("on", gliding);
                s.send(g);
            }
            if (!s.anims.isEmpty()) {
                JsonArray list = new JsonArray();
                int[] a;
                Set<Long> seen = new HashSet<>();
                while ((a = s.anims.poll()) != null) {
                    if (!seen.add(((long) a[0] << 8) | a[1])) continue;   // one per entity and kind
                    JsonArray e = new JsonArray();
                    e.add(a[0]);
                    e.add(a[1]);
                    list.add(e);
                }
                JsonObject m = new JsonObject();
                m.addProperty("t", "anim");
                m.add("l", list);
                s.send(m);
            }
            JsonObject fx = WcParticles.take(s.fx, palette);
            if (fx != null) s.sendWithPalette(palette, fx);
            JsonObject snd = WcSounds.take(s.sounds);
            if (snd != null) s.send(snd);
            JsonObject board = s.scoreboard.takeUpdate();
            if (board != null) s.send(board);
            if (s.statsDirty || tickCounter % 10 == 0) {
                s.statsDirty = false;
                sendStats(s, p);
            }
            if (tickCounter % 20 == 0) {
                // World clock for the day/night sky; the browser runs it on between these messages
                JsonObject m = new JsonObject();
                m.addProperty("t", "time");
                m.addProperty("v", p.level().getDefaultClockTime());
                WcWeather.addTo(m, p);
                s.send(m);
            }
        }
        if (!pendingBlocks.isEmpty()) flushBlockChanges();
        if (tickCounter % 2 == 0) sendEntities();
        if (tickCounter % 20 == 0) sendTabLists();
    }

    private void later(long delayTicks, Runnable task) {
        later.add(new Later(tickCounter + delayTicks, task));
    }

    private void runLater() {
        if (later.isEmpty()) return;
        List<Later> due = new ArrayList<>();
        later.removeIf(l -> {
            if (l.tick() > tickCounter) return false;
            due.add(l);
            return true;
        });
        for (Later l : due) l.task().run();
    }

    private void changeWorld(WcSession s, ServerPlayer p) {
        ServerLevel level = p.level();
        s.worldName = worldId(level);
        s.sentChunks.clear();
        s.loading.clear();
        s.chunkQueue.clear();
        JsonObject m = new JsonObject();
        m.addProperty("t", "world");
        addWorld(m, level);
        addPos(m, p);
        s.send(m);
        updateChunks(s, true);
    }

    private static String worldId(Level level) {
        return level.dimension().identifier().toString();
    }

    private static void addWorld(JsonObject m, ServerLevel level) {
        m.addProperty("world", worldId(level));
        m.addProperty("minY", level.getMinY());
        m.addProperty("maxY", level.getMinY() + level.getHeight());
        String env = level.dimension() == Level.NETHER ? "NETHER" : level.dimension() == Level.END ? "THE_END" : "NORMAL";
        m.addProperty("env", env);
        addBorder(m, level);
    }

    private void sendStats(WcSession s, ServerPlayer p) {
        JsonObject m = new JsonObject();
        m.addProperty("t", "stats");
        m.addProperty("hp", round(p.getHealth()));
        m.addProperty("max", round(p.getMaxHealth()));
        m.addProperty("food", p.getFoodData().getFoodLevel());
        m.addProperty("armor", p.getArmorValue());
        m.addProperty("lvl", p.experienceLevel);
        m.addProperty("xp", round(p.experienceProgress));
        m.addProperty("air", p.getAirSupply());
        m.addProperty("maxAir", p.getMaxAirSupply());
        m.addProperty("fly", p.getAbilities().mayfly);
        m.addProperty("gm", p.gameMode().name());
        m.addProperty("as", round(p.getAttributeValue(Attributes.ATTACK_SPEED)));
        addBorder(m, p.level());   // the border can move
        m.addProperty("dead", p.isDeadOrDying());
        // Potion effects: [key, level (0 = I), seconds left] for the effects display
        JsonArray eff = new JsonArray();
        for (var e : p.getActiveEffects()) {
            JsonArray a = new JsonArray();
            a.add(e.getEffect().unwrapKey().map(k -> k.identifier().getPath()).orElse("unknown"));
            a.add(e.getAmplifier());
            a.add(e.isInfiniteDuration() ? -1 : e.getDuration() / 20);
            eff.add(a);
        }
        if (!eff.isEmpty()) m.add("eff", eff);
        String key = m.toString();
        if (key.equals(s.lastStats)) return;
        s.lastStats = key;
        s.send(m);
    }

    private void sendInventory(WcSession s, ServerPlayer p) {
        // Hotbar for the HUD
        var inv = p.getInventory();
        JsonObject hud = new JsonObject();
        hud.addProperty("t", "inv");
        JsonArray hot = new JsonArray();
        for (int i = 0; i < 9; i++) hot.add(WcItems.json(inv.getItem(i)));
        hud.add("hot", hot);
        hud.add("off", WcItems.json(p.getOffhandItem()));
        hud.addProperty("sel", inv.getSelectedSlot());
        // Armor (helmet, chest, legs, boots) for the armor display mod
        JsonArray arm = new JsonArray();
        for (var slot : new net.minecraft.world.entity.EquipmentSlot[] {net.minecraft.world.entity.EquipmentSlot.HEAD,
                net.minecraft.world.entity.EquipmentSlot.CHEST, net.minecraft.world.entity.EquipmentSlot.LEGS,
                net.minecraft.world.entity.EquipmentSlot.FEET}) arm.add(WcItems.json(p.getItemBySlot(slot)));
        hud.add("arm", arm);
        s.send(hud);

        // The open screen (own inventory, chest, workbench, mod GUI ...)
        boolean container = s.fake.containerOpen();
        if (container || s.screenOpen) {
            WcFakePlayer.MenuSnapshot snap = s.fake.snapshotMenu();
            JsonObject menu = new JsonObject();
            menu.addProperty("t", "menu");
            menu.addProperty("open", true);
            menu.addProperty("id", snap.id());
            menu.addProperty("type", snap.type());
            menu.addProperty("title", snap.title());
            JsonArray slots = new JsonArray();
            for (ItemStack it : snap.slots()) slots.add(WcItems.json(it));
            menu.add("slots", slots);
            menu.add("carried", WcItems.json(snap.carried()));
            // Progress bars, fuel, enchanting costs ... and the trades of a villager
            JsonArray data = new JsonArray();
            for (int v : s.fake.menuData()) data.add(v);
            menu.add("data", data);
            JsonObject trades = s.fake.tradesJson();
            if (trades != null) menu.add("trades", trades);
            s.send(menu);
            s.screenOpen = true;
            s.sentContainer = container;
        } else if (s.sentContainer) {
            // The server closed the container
            JsonObject menu = new JsonObject();
            menu.addProperty("t", "menu");
            menu.addProperty("open", false);
            s.send(menu);
            s.sentContainer = false;
        }
    }

    // ------------------------------------------------------------------ chunk streaming

    private void updateChunks(WcSession s, boolean force) {
        ServerPlayer p = s.fake.handle();
        int cx = p.getBlockX() >> 4;
        int cz = p.getBlockZ() >> 4;
        if (!force && cx == s.centerChunkX && cz == s.centerChunkZ) return;
        s.centerChunkX = cx;
        s.centerChunkZ = cz;

        int keep = viewDistance + 1;
        List<Long> toUnload = new ArrayList<>();
        for (long key : s.sentChunks) {
            int dx = WcSession.keyX(key) - cx, dz = WcSession.keyZ(key) - cz;
            if (dx * dx + dz * dz > keep * keep) toUnload.add(key);
        }
        if (!toUnload.isEmpty()) {
            JsonArray list = new JsonArray();
            for (long key : toUnload) {
                s.sentChunks.remove(key);
                JsonArray pair = new JsonArray();
                pair.add(WcSession.keyX(key));
                pair.add(WcSession.keyZ(key));
                list.add(pair);
            }
            JsonObject msg = new JsonObject();
            msg.addProperty("t", "unload");
            msg.add("list", list);
            s.send(msg);
        }

        List<long[]> wanted = new ArrayList<>();
        int r = viewDistance;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int d2 = dx * dx + dz * dz;
                if (d2 > r * r + r) continue;
                long key = WcSession.key(cx + dx, cz + dz);
                if (!s.sentChunks.contains(key)) wanted.add(new long[]{d2, key});
            }
        }
        wanted.sort(Comparator.comparingLong(a -> a[0]));
        s.chunkQueue.clear();
        for (long[] w : wanted) s.chunkQueue.add(w[1]);
    }

    private static final long CHUNK_TIMEOUT_MS = 15000;

    private void sendQueuedChunks(WcSession s) {
        ServerLevel level = s.fake.handle().level();
        String worldAtStart = worldId(level);
        long now = System.currentTimeMillis();
        // Slow chunks (generation on a busy server can take long) still arrive later, but after
        // CHUNK_TIMEOUT_MS they no longer block the next ones, so loading never stops completely.
        int fresh = 0;
        for (long started : s.loading.values()) if (now - started < CHUNK_TIMEOUT_MS) fresh++;
        int budget = chunksPerTick;
        int limit = chunksPerTick * 3;
        while (budget > 0 && fresh + s.inFlight.get() < limit && !s.chunkQueue.isEmpty()) {
            long key = s.chunkQueue.poll();
            if (!s.sentChunks.add(key)) continue;
            budget--;
            int cx = WcSession.keyX(key), cz = WcSession.keyZ(key);
            // Outside the world border: send an empty chunk. Without it the browser waits forever for the
            // neighbours of the last real chunks and never shows them ("world does not load" at the border).
            if (outsideBorder(level, cx, cz)) {
                sendEmptyChunk(s, cx, cz);
                continue;
            }
            s.loading.put(key, now);
            fresh++;
            var future = level.getChunkSource().getChunkFuture(cx, cz, ChunkStatus.FULL, true);
            future.whenComplete((result, err) -> runSync(() -> {
                s.loading.remove(key);
                if (s.closed) return;
                ChunkAccess chunk = err == null && result != null ? result.orElse(null) : null;
                if (chunk == null) {
                    // Could not be loaded (e.g. generation failed): show it as empty
                    sendEmptyChunk(s, cx, cz);
                    return;
                }
                if (!worldAtStart.equals(s.worldName)) return;
                if (!s.sentChunks.contains(key)) return;       // not wanted any more (walked away)
                List<ChunkEncoder.Section> sections;
                try {
                    sections = ChunkEncoder.copy(chunk);
                } catch (RuntimeException ex) {
                    logger.log(java.util.logging.Level.WARNING, "Could not read chunk " + cx + "," + cz, ex);
                    s.sentChunks.remove(key);
                    return;
                }
                JsonObject chunkSigns = chunk instanceof net.minecraft.world.level.chunk.LevelChunk lc ? WcSigns.ofChunk(lc) : null;
                s.inFlight.incrementAndGet();
                encoder.execute(() -> {
                    try {
                        if (!s.closed) s.sendWithPalette(palette, ChunkEncoder.encode(cx, cz, sections, palette));
                            if (!s.closed && chunkSigns != null) s.send(chunkSigns);
                    } catch (Exception e) {
                        logger.log(java.util.logging.Level.WARNING, "Could not encode chunk " + cx + "," + cz, e);
                    } finally {
                        s.inFlight.decrementAndGet();
                    }
                });
            }));
        }
    }

    /** The browser misses chunks around the player: send everything around it again. */
    private void resync(WcSession s) {
        s.sentChunks.clear();
        s.loading.clear();
        s.chunkQueue.clear();
        updateChunks(s, true);
    }

    private void sendEmptyChunk(WcSession s, int cx, int cz) {
        s.inFlight.incrementAndGet();
        encoder.execute(() -> {
            try {
                if (!s.closed) s.sendWithPalette(palette, ChunkEncoder.encode(cx, cz, List.of(), palette));
            } catch (Exception e) {
                logger.log(java.util.logging.Level.WARNING, "Could not encode empty chunk " + cx + "," + cz, e);
            } finally {
                s.inFlight.decrementAndGet();
            }
        });
    }

    /** True if the whole chunk lies outside the world border. */
    private static boolean outsideBorder(ServerLevel level, int cx, int cz) {
        WorldBorder border = level.getWorldBorder();
        double half = border.getSize() / 2;
        double x0 = cx * 16, z0 = cz * 16;
        return x0 + 16 <= border.getCenterX() - half || x0 >= border.getCenterX() + half
                || z0 + 16 <= border.getCenterZ() - half || z0 >= border.getCenterZ() + half;
    }

    /** World border for the browser (shown as a wall, you can't walk through it). */
    private static void addBorder(JsonObject o, ServerLevel level) {
        WorldBorder border = level.getWorldBorder();
        JsonObject b = new JsonObject();
        b.addProperty("x", border.getCenterX());
        b.addProperty("z", border.getCenterZ());
        b.addProperty("size", Math.min(border.getSize(), 6.0e7));
        o.add("border", b);
    }

    // ------------------------------------------------------------------ block updates

    private void queueBlockCheck(ResourceKey<Level> dim, int x, int y, int z) {
        if (sessions.isEmpty() || pendingBlocks.size() >= MAX_PENDING_BLOCKS) return;
        pendingBlocks.add(new BlockAt(dim, x, y, z));
    }

    /**
     * The browser shows placing and breaking right away. Send the real blocks around the spot a little
     * later, so a refused action (protection mod, not done yet ...) is corrected on the screen.
     */
    private void confirmBlocks(ResourceKey<Level> dim, int x, int y, int z) {
        for (long delay : new long[] {3L, 20L, 70L}) {
            later(delay, () -> {
                queueBlockCheck(dim, x, y, z);
                queueBlockCheck(dim, x + 1, y, z);
                queueBlockCheck(dim, x - 1, y, z);
                queueBlockCheck(dim, x, y + 1, z);
                queueBlockCheck(dim, x, y - 1, z);
                queueBlockCheck(dim, x, y, z + 1);
                queueBlockCheck(dim, x, y, z - 1);
            });
        }
    }

    private void logBlock(ServerPlayer p, String action, BlockPos pos, BlockState state) {
        if (!logBlocks || !byPlayer.containsKey(p.getUUID())) return;
        blockLog.log(p.getGameProfile().name(), action, worldId(p.level()), pos.getX(), pos.getY(), pos.getZ(),
                BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath());
    }

    private void flushBlockChanges() {
        Map<WcSession, JsonArray> perSession = new HashMap<>();
        for (BlockAt pos : pendingBlocks) {
            ServerLevel level = server.getLevel(pos.dim());
            if (level == null) continue;
            int cx = pos.x() >> 4, cz = pos.z() >> 4;
            if (!level.hasChunk(cx, cz)) continue;
            int id = palette.idOf(level.getBlockState(new BlockPos(pos.x(), pos.y(), pos.z())));
            long key = WcSession.key(cx, cz);
            String world = pos.dim().identifier().toString();
            for (WcSession s : sessions.values()) {
                if (!world.equals(s.worldName) || !s.sentChunks.contains(key)) continue;
                JsonArray entry = new JsonArray();
                entry.add(pos.x());
                entry.add(pos.y());
                entry.add(pos.z());
                entry.add(id);
                perSession.computeIfAbsent(s, k -> new JsonArray()).add(entry);
            }
        }
        pendingBlocks.clear();
        perSession.forEach((s, list) -> {
            JsonObject msg = new JsonObject();
            msg.addProperty("t", "blocks");
            msg.add("list", list);
            s.sendWithPalette(palette, msg);
        });
    }

    // ------------------------------------------------------------------ entities around each WebCraft player

    private void sendEntities() {
        for (WcSession s : sessions.values()) {
            if (s.closed || s.fake == null || s.fake.isRemoved()) continue;
            ServerPlayer self = s.fake.handle();
            Vec3 center = self.position();
            List<Entity> near = new ArrayList<>(self.level().getEntities(self, new AABB(center, center).inflate(entityRange),
                    WcMod::shown));
            // Players, holograms and falling blocks first, then everything else by distance
            near.sort(Comparator.comparingInt(WcMod::priority).thenComparingDouble(e -> e.distanceToSqr(center)));
            JsonArray list = new JsonArray();
            int n = 0;
            for (Entity e : near) {
                if (n >= MAX_ENTITIES) break;
                if (e instanceof ServerPlayer other && other.isSpectator()) continue;
                JsonObject json = entityJson(e);
                if (json == null) continue;
                list.add(json);
                n++;
            }
            // Holograms that only exist as packets
            double r2 = entityRange * entityRange;
            for (WcSession.Virtual v : s.virtualEntities.values()) {
                if (v.text == null || v.text.isBlank()) continue;
                double dx = v.x - center.x, dy = v.y - center.y, dz = v.z - center.z;
                if (dx * dx + dy * dy + dz * dz > r2) continue;
                JsonObject o = new JsonObject();
                o.addProperty("i", v.id);
                o.addProperty("type", "label");
                o.addProperty("x", round(v.x));
                o.addProperty("y", round(v.y + (v.type.equals("armor_stand") ? 1.9 : 0)));
                o.addProperty("z", round(v.z));
                o.addProperty("txt", v.text);
                list.add(o);
            }
            JsonObject msg = new JsonObject();
            msg.addProperty("t", "ents");
            msg.add("list", list);
            s.sendWithPalette(palette, msg);
        }
    }

    private static int priority(Entity e) {
        if (e instanceof Player || e instanceof Display || e instanceof FallingBlockEntity || e instanceof Projectile) return 0;
        if (e.getCustomName() != null && e.isCustomNameVisible()) return 0;
        if (e instanceof ItemEntity) return 2;
        return 1;
    }

    private static boolean shown(Entity e) {
        return e instanceof LivingEntity || e instanceof ItemEntity || e instanceof FallingBlockEntity
                || e instanceof Display || e instanceof VehicleEntity || e instanceof Projectile
                || e instanceof net.minecraft.world.entity.LightningBolt;
    }

    /** Names the browser knows from the Paper plugin (Bukkit enum names) where Minecraft's differ. */
    private static final Map<String, String> VARIANT_NAMES = Map.of(
            "red_blue", "red", "yellow_blue", "cyan",                                  // parrots
            "white_splotched", "black_and_white", "salt", "salt_and_pepper", "evil", "the_killer_bunny");  // rabbits

    /** The look of a mob type that has several (cat/wolf/frog/cow ... keys, horse colors, villager jobs). */
    private static String variantOf(Entity e) {
        try {
            if (e instanceof net.minecraft.world.entity.npc.villager.Villager v) return holderName(v.getVillagerData().profession());
            if (e instanceof net.minecraft.world.entity.monster.zombie.ZombieVillager v) return holderName(v.getVillagerData().profession());
            if (e instanceof net.minecraft.world.entity.animal.fish.TropicalFish t) return t.getPattern().name().toLowerCase();
            java.lang.reflect.Method m = findMethod(e.getClass(), "getVariant");
            if (m == null) return null;
            Object v = m.invoke(e);
            String name = null;
            if (v instanceof Holder<?> h) name = holderName(h);
            else if (v instanceof StringRepresentable sr) name = sr.getSerializedName();
            else if (v instanceof Enum<?> en) name = en.name().toLowerCase();
            return name == null ? null : VARIANT_NAMES.getOrDefault(name, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String holderName(Holder<?> h) {
        return h.unwrapKey().map(k -> k.identifier().getPath()).orElse(null);
    }

    private static java.lang.reflect.Method findMethod(Class<?> c, String name) {
        for (; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    /** Calls a private getter of the display entities (text, block, item, transformation). */
    private static Object call(Object target, Class<?> owner, String method) {
        try {
            java.lang.reflect.Method m = owner.getDeclaredMethod(method);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static String itemKey(ItemStack s) {
        return s == null || s.isEmpty() ? null : WcItems.key(s);
    }

    private JsonObject entityJson(Entity e) {
        JsonObject o = new JsonObject();
        o.addProperty("i", e.getId());
        o.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath());
        String name = e.getCustomName() != null && e.isCustomNameVisible() ? e.getCustomName().getString() : null;
        Vec3 l = e.position();
        // Invisible entities only show up as their name tag (classic armor-stand holograms)
        if (e instanceof LivingEntity le && le.isInvisible() && !(e instanceof Player)) {
            if (name == null || name.isBlank()) return null;
            o.addProperty("type", "label");
            o.addProperty("txt", name);
            o.addProperty("x", round(l.x));
            o.addProperty("y", round(l.y + e.getBbHeight()));
            o.addProperty("z", round(l.z));
            return o;
        }
        o.addProperty("x", round(l.x));
        o.addProperty("y", round(l.y));
        o.addProperty("z", round(l.z));
        AABB bb = e.getBoundingBox();
        o.addProperty("w", round(bb.getXsize()));
        o.addProperty("h", round(bb.getYsize()));
        // Invisible player: the browser draws nothing (no body, armor or items), the hitbox stays
        if (e instanceof Player ip && ip.isInvisible()) o.addProperty("iv", true);
        if (e instanceof ItemEntity item) {
            o.addProperty("k", WcItems.key(item.getItem()));
            return o;
        }
        if (e instanceof Projectile) {
            // Thrown things (wind charge, snowball, pearl, potion ...) look like their item; arrows have a direction
            String k = e instanceof ItemSupplier is ? itemKey(is.getItem()) : null;
            if (k == null) {
                String type = o.get("type").getAsString();
                k = switch (type) {
                    case "trident" -> "trident";
                    case "wind_charge", "breeze_wind_charge" -> "wind_charge";
                    case "fireball", "small_fireball", "dragon_fireball" -> "fire_charge";
                    default -> null;
                };
            }
            if (k != null) o.addProperty("k", k);
            Vec3 v = e.getDeltaMovement();
            o.addProperty("vx", round(v.x));
            o.addProperty("vy", round(v.y));
            o.addProperty("vz", round(v.z));
            o.addProperty("proj", true);
            return o;
        }
        if (e instanceof FallingBlockEntity fb) {
            o.addProperty("b", palette.idOf(fb.getBlockState()));
            return o;
        }
        if (e instanceof Display d) {
            Object tr = transformation(d);
            if (tr instanceof com.mojang.math.Transformation t) {
                o.addProperty("sx", round(t.scale().x()));
                o.addProperty("sy", round(t.scale().y()));
                o.addProperty("sz", round(t.scale().z()));
                o.addProperty("tx", round(t.translation().x()));
                o.addProperty("ty", round(t.translation().y()));
                o.addProperty("tz", round(t.translation().z()));
            }
            if (d instanceof Display.TextDisplay td) {
                Object text = call(td, Display.TextDisplay.class, "getText");
                String plain = text instanceof Component c ? c.getString() : null;
                if (plain == null || plain.isBlank()) return null;
                o.addProperty("txt", plain);
            } else if (d instanceof Display.BlockDisplay bd) {
                Object state = call(bd, Display.BlockDisplay.class, "getBlockState");
                if (!(state instanceof BlockState bs)) return null;
                o.addProperty("b", palette.idOf(bs));
            } else if (d instanceof Display.ItemDisplay id) {
                Object stack = call(id, Display.ItemDisplay.class, "getItemStack");
                String k = stack instanceof ItemStack is ? itemKey(is) : null;
                if (k == null) return null;
                o.addProperty("k", k);
            } else {
                return null;
            }
            o.addProperty("yaw", round(e.getYRot()));
            return o;
        }
        o.addProperty("yaw", round(e.getYRot()));
        o.addProperty("pitch", round(e.getXRot()));
        if (e instanceof LivingEntity le) {
            o.addProperty("body", round(le.yBodyRot));
            if (le.hurtTime > 0) o.addProperty("hurt", true);
            if (le.isDeadOrDying()) o.addProperty("dead", true);
            if (le.isUsingItem()) {
                o.addProperty("use", true);   // eating, drinking, drawing a bow, a shield up ...
                if (le.getUsedItemHand() == net.minecraft.world.InteractionHand.OFF_HAND) o.addProperty("uo", true);
            }
            String variant = variantOf(e);
            if (variant != null) o.addProperty("var", variant);
            if (e instanceof Sheep sheep) {
                o.addProperty("col", sheep.getColor().getTextureDiffuseColor() & 0xFFFFFF);
                if (sheep.isSheared()) o.addProperty("sheared", true);
            }
            if (e instanceof net.minecraft.world.entity.animal.fish.TropicalFish fish) {
                o.addProperty("col", fish.getBaseColor().getTextureDiffuseColor() & 0xFFFFFF);
                o.addProperty("col2", fish.getPatternColor().getTextureDiffuseColor() & 0xFFFFFF);
            }
            if (le.isBaby()) o.addProperty("baby", true);
            String hand = itemKey(le.getItemBySlot(EquipmentSlot.MAINHAND));
            if (hand != null) o.addProperty("hand", hand);
            String off = itemKey(le.getItemBySlot(EquipmentSlot.OFFHAND));
            if (off != null) o.addProperty("off", off);
            // Armor, so you can see who is wearing what
            EquipmentSlot[] armor = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
            JsonArray arm = new JsonArray();
            boolean any = false;
            for (EquipmentSlot slot : armor) {
                String k = itemKey(le.getItemBySlot(slot));
                if (k == null) arm.add(com.google.gson.JsonNull.INSTANCE);
                else {
                    arm.add(k);
                    any = true;
                }
            }
            if (any) o.add("arm", arm);
        }
        if (e instanceof Player p) {
            o.addProperty("n", p.getGameProfile().name());
            skins.addTo(o, p.getGameProfile());
            if (byPlayer.containsKey(p.getUUID())) o.addProperty("wc", true);
            if (p.isShiftKeyDown()) o.addProperty("sn", true);
            if (p.isSwimming()) o.addProperty("sw", true);
            if (p.isFallFlying()) o.addProperty("gl", true);
        } else if (name != null) {
            o.addProperty("n", name);
        }
        return o;
    }

    private static Object transformation(Display d) {
        try {
            java.lang.reflect.Method m = Display.class.getDeclaredMethod("createTransformation", net.minecraft.network.syncher.SynchedEntityData.class);
            m.setAccessible(true);
            return m.invoke(null, d.getEntityData());
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ texture pack

    /** An admin uploads a pack from the texture studio: save it and give it to every WebCraft player. */
    private void uploadPack(WcSession s, ServerPlayer p, String base64) {
        if (!p.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            s.notice("Nur Admins (OP) dürfen Texturen für alle hochladen");
            return;
        }
        try {
            int count = textures.save(Base64.getDecoder().decode(base64 == null ? "" : base64));
            JsonObject pack = textures.message();
            JsonObject empty = new JsonObject();
            empty.addProperty("t", "pack");
            empty.add("files", new JsonObject());
            for (WcSession other : sessions.values()) {
                if (other.name != null) other.send(pack != null ? pack : empty);
            }
            s.notice(count + " Texturen für alle gespeichert");
            logger.info(s.name + " uploaded a texture pack with " + count + " textures");
        } catch (IOException | IllegalArgumentException e) {
            s.notice("Texturen konnten nicht gespeichert werden: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ creative item list

    private JsonObject itemList;

    private void sendItemList(WcSession s) {
        if (itemList == null) {
            JsonArray keys = new JsonArray();
            JsonArray blocks = new JsonArray();     // block keys (with or without an item form)
            for (Item item : BuiltInRegistries.ITEM) {
                if (item == net.minecraft.world.item.Items.AIR) continue;
                keys.add(BuiltInRegistries.ITEM.getKey(item).getPath());
            }
            for (Block block : BuiltInRegistries.BLOCK) {
                BlockState state = block.defaultBlockState();
                if (state.isAir()) continue;
                blocks.add(BuiltInRegistries.BLOCK.getKey(block).getPath());
                // Make sure the browser knows how the block looks (for item icons)
                palette.idOf(state);
            }
            itemList = new JsonObject();
            itemList.addProperty("t", "items");
            itemList.add("list", keys);
            itemList.add("blocks", blocks);
        }
        s.sendWithPalette(palette, itemList);
    }

    // ------------------------------------------------------------------ tab list (all players on the server)

    private void sendTabLists() {
        List<ServerPlayer> online = new ArrayList<>(server.getPlayerList().getPlayers());
        online.sort(Comparator.comparing(p -> p.getGameProfile().name().toLowerCase()));
        for (WcSession s : sessions.values()) {
            if (s.closed || s.fake == null || s.fake.isRemoved()) continue;
            JsonArray list = new JsonArray();
            for (ServerPlayer p : online) {
                JsonObject o = new JsonObject();
                String name = p.getGameProfile().name();
                o.addProperty("n", name);
                Component shown = p.getTabListDisplayName();
                if (shown != null && !shown.getString().equals(name)) o.addProperty("d", shown.getString());
                if (byPlayer.containsKey(p.getUUID())) o.addProperty("wc", true);
                else o.addProperty("ping", p.connection.latency());
                if (p.isSpectator()) o.addProperty("spec", true);
                list.add(o);
            }
            JsonObject msg = new JsonObject();
            msg.addProperty("t", "tab");
            msg.add("players", list);
            msg.addProperty("header", s.tabHeader);
            msg.addProperty("footer", s.tabFooter);
            msg.addProperty("max", server.getPlayerList().getMaxPlayers());
            String key = msg.toString();
            if (key.equals(s.lastTab)) continue;
            s.lastTab = key;
            s.send(msg);
        }
    }

    // ------------------------------------------------------------------ /webcraft command (also /wc)

    private void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        for (String root : new String[] {"webcraft", "wc"}) {
            java.util.function.Predicate<CommandSourceStack> admin = Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)::test;
            dispatcher.register(Commands.literal(root)
                    .executes(ctx -> admin.test(ctx.getSource()) ? status(ctx) : link(ctx, null))
                    // Everybody: link the Minecraft account with WebCraft
                    .then(Commands.literal("link").executes(ctx -> link(ctx, null))
                            .then(Commands.literal("delete").executes(ctx -> link(ctx, "delete")))
                            .then(Commands.argument("code", StringArgumentType.word()).executes(ctx -> link(ctx, StringArgumentType.getString(ctx, "code")))))
                    // WebCraft players: rename the own account
                    .then(Commands.literal("name")
                            .then(Commands.argument("name", StringArgumentType.word()).executes(this::renameSelf)))
                    .then(Commands.literal("status").requires(admin).executes(this::status))
                    .then(Commands.literal("reload").requires(admin).executes(this::reload))
                    .then(Commands.literal("kick").requires(admin)
                            .then(Commands.argument("name", StringArgumentType.word()).executes(this::kick)))
                    .then(Commands.literal("admin").requires(admin).executes(this::adminPage))
                    .then(Commands.literal("account").requires(admin).executes(ctx -> account(ctx, ""))
                            .then(Commands.argument("args", StringArgumentType.greedyString())
                                    .suggests((ctx, b) -> {
                                        String rest = b.getRemaining();
                                        String[] parts = ("account " + rest + (rest.endsWith(" ") || rest.isEmpty() ? "x" : "")).split(" ", -1);
                                        if (rest.endsWith(" ") || rest.isEmpty()) parts[parts.length - 1] = "";
                                        var sb = b.createOffset(b.getStart() + rest.lastIndexOf(' ') + 1);
                                        for (String o : this.admin.complete(parts)) sb.suggest(o);
                                        return sb.buildFuture();
                                    })
                                    .executes(ctx -> account(ctx, StringArgumentType.getString(ctx, "args")))))
                    .then(Commands.literal("password").requires(admin)
                            .then(Commands.argument("name", StringArgumentType.word()).executes(this::resetPassword)))
                    .then(Commands.literal("whitelist").requires(admin)
                            .then(Commands.argument("name", StringArgumentType.word()).executes(this::whitelist))));
        }
    }

    /** /webcraft link [delete|code]: from Minecraft it gives a code, from WebCraft it takes one. */
    private int link(CommandContext<CommandSourceStack> ctx, String arg) {
        ServerPlayer p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendFailure(Component.literal("Nur für Spieler."));
            return 0;
        }
        WcSession s = byPlayer.get(p.getUUID());
        if (arg != null && arg.equalsIgnoreCase("delete")) {
            if (s != null) {
                if (s.account == null || links.unlink(s.account) == null) {
                    p.sendSystemMessage(Component.literal("Dein WebCraft-Account ist mit keinem Minecraft-Account verknüpft.").withStyle(ChatFormatting.RED));
                    return 0;
                }
                relogin(s, "Verknüpfung aufgehoben. Du spielst wieder als " + s.account + ".");
            } else {
                List<String> gone = links.unlink(p.getUUID());
                if (gone.isEmpty()) p.sendSystemMessage(Component.literal("Dein Account ist mit keinem WebCraft-Account verknüpft.").withStyle(ChatFormatting.RED));
                else p.sendSystemMessage(Component.literal("Verknüpfung mit " + String.join(", ", gone) + " aufgehoben.").withStyle(ChatFormatting.GREEN));
            }
            return 1;
        }
        if (s == null) {
            // Minecraft (Java) player: show a code for WebCraft
            if (arg != null) {
                p.sendSystemMessage(Component.literal("Den Code tippst du in WebCraft ein, nicht hier.").withStyle(ChatFormatting.RED));
                return 0;
            }
            List<String> already = links.linkedTo(p.getUUID());
            if (!already.isEmpty()) {
                p.sendSystemMessage(Component.literal("Schon verknüpft mit " + String.join(", ", already)
                        + ". Aufheben: /webcraft link delete").withStyle(ChatFormatting.YELLOW));
                return 0;
            }
            String code = links.newCode(p.getUUID(), p.getGameProfile().name());
            String cmd = "/webcraft link " + code;
            p.sendSystemMessage(Component.literal("Dein WebCraft-Code: ").withStyle(ChatFormatting.GOLD)
                    .append(Component.literal(code).withStyle(st -> st.withColor(ChatFormatting.AQUA).withBold(true)
                            .withClickEvent(new net.minecraft.network.chat.ClickEvent.CopyToClipboard(cmd))
                            .withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(Component.literal("Klicken zum Kopieren"))))));
            p.sendSystemMessage(Component.literal("Tippe in WebCraft in den Chat: " + cmd + " (10 Minuten gültig). Danach sind beide "
                    + "ein Account: gleiche Items, gleicher Ort. Aufheben: /webcraft link delete").withStyle(ChatFormatting.GRAY));
            return 1;
        }
        WcLinks.Account now = links.of(s.account);
        if (now != null) {
            p.sendSystemMessage(Component.literal("Schon verknüpft mit " + now.name() + ". Aufheben: /webcraft link delete").withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        if (arg == null) {
            p.sendSystemMessage(Component.literal("Tippe in Minecraft /webcraft link, dann hier /webcraft link <Code>.").withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        WcLinks.Account a = links.redeem(arg, s.account);
        if (a == null) {
            p.sendSystemMessage(Component.literal("Der Code stimmt nicht oder ist abgelaufen.").withStyle(ChatFormatting.RED));
            return 0;
        }
        logger.info(s.account + " is now linked with " + a.name() + " (" + a.uuid() + ")");
        ServerPlayer java = server.getPlayerList().getPlayer(a.uuid());
        if (java != null && !byPlayer.containsKey(a.uuid())) {
            java.sendSystemMessage(Component.literal("Dein Account ist jetzt mit WebCraft (" + s.account + ") verknüpft.").withStyle(ChatFormatting.GREEN));
        }
        relogin(s, "Verknüpft mit " + a.name() + "! Du wirst neu verbunden ...");
        return 1;
    }

    /** /webcraft name <new name>: a WebCraft player renames the own account (keeps the UUID and everything). */
    private int renameSelf(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer p = ctx.getSource().getPlayer();
        WcSession s = p == null ? null : byPlayer.get(p.getUUID());
        if (s == null || s.account == null) {
            ctx.getSource().sendFailure(Component.literal("Nur für WebCraft-Spieler."));
            return 0;
        }
        boolean isAdmin = Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(ctx.getSource());
        if (!selfRename && !isAdmin) {
            ctx.getSource().sendFailure(Component.literal("Namen ändern ist auf diesem Server aus. Frag einen Admin."));
            return 0;
        }
        String err = admin.renameSelf(s.account, p.getUUID(), StringArgumentType.getString(ctx, "name"), isAdmin ? 0 : renameWaitDays);
        if (err != null) {
            ctx.getSource().sendFailure(Component.literal(err));
            return 0;
        }
        return 1;
    }

    /** Name -> UUID of everybody in the server's usercache.json. */
    private Map<String, UUID> usercache() {
        Map<String, UUID> out = new HashMap<>();
        try {
            var file = server.getServerDirectory().resolve("usercache.json");
            if (java.nio.file.Files.exists(file)) {
                for (var e : com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonArray()) {
                    var o = e.getAsJsonObject();
                    out.put(o.get("name").getAsString(), UUID.fromString(o.get("uuid").getAsString()));
                }
            }
        } catch (Exception ex) {
            logger.log(java.util.logging.Level.FINE, "Could not read usercache.json", ex);
        }
        return out;
    }

    /** Closes a session with a message; the browser logs in again by itself. */
    private void relogin(WcSession s, String message) {
        relogin(s, message, null);
    }

    /** Like {@link #relogin(WcSession, String)}; {@code newName}: the browser logs in with this name (after a rename). */
    private void relogin(WcSession s, String message, String newName) {
        JsonObject err = new JsonObject();
        err.addProperty("t", "error");
        err.addProperty("msg", message);
        err.addProperty("relogin", true);
        if (newName != null) err.addProperty("name", newName);
        s.send(err);
        server.execute(() -> {
            s.conn.close(1000, "relogin");
            handleDisconnect(s);
        });
    }

    /** /webcraft account ...: WebCraft accounts in game (create, password, reset, link, unlink, list). */
    private int account(CommandContext<CommandSourceStack> ctx, String rest) {
        String[] args = ("account " + rest.trim()).trim().split("\\s+");
        var src = ctx.getSource();
        admin.command(args, (text, kind) -> src.sendSystemMessage(Component.literal(text).withStyle(switch (kind) {
            case "ok" -> ChatFormatting.GREEN;
            case "err" -> ChatFormatting.RED;
            case "secret" -> ChatFormatting.AQUA;
            default -> ChatFormatting.GRAY;
        })));
        return 1;
    }

    /** Link to the admin page (accounts with name and password). */
    private int adminPage(CommandContext<CommandSourceStack> ctx) {
        String token = admin.newToken();
        var src = ctx.getSource();
        // Typed in WebCraft: the page opens right there
        ServerPlayer pl = src.getPlayer();
        WcSession own = pl == null ? null : byPlayer.get(pl.getUUID());
        if (own != null) {
            admin.openFor(own, token);
            src.sendSystemMessage(Component.literal("Die Admin-Seite öffnet sich.").withStyle(ChatFormatting.GOLD));
            return 1;
        }
        src.sendSystemMessage(Component.literal("WebCraft-Admin-Code: ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal(token).withStyle(st -> st.withColor(ChatFormatting.AQUA).withBold(true)))
                .append(Component.literal(" (30 Minuten gültig, nicht weitergeben)").withStyle(ChatFormatting.GRAY)));
        src.sendSystemMessage(Component.literal("Auf der WebCraft-Anmeldeseite unten auf \"🔑 Admin\" klicken und den Code eintippen.").withStyle(ChatFormatting.GRAY));
        String link = WcAdmin.link(webUrl, token);
        if (link != null) {
            src.sendSystemMessage(Component.literal("Oder direkt: ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal("Admin-Seite öffnen").withStyle(st -> st.withColor(ChatFormatting.AQUA).withUnderlined(true)
                            .withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenUrl(java.net.URI.create(link))))));
        }
        return 1;
    }

    /** Removes a WebCraft account's password (forgotten): the next login sets a new one. */
    private int resetPassword(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        String acc = name.toLowerCase().startsWith(namePrefix.toLowerCase()) ? name : namePrefix + name;
        if (accounts.reset(acc)) {
            ctx.getSource().sendSystemMessage(Component.literal("Password of " + acc + " removed: the next login sets a new one").withStyle(ChatFormatting.GREEN));
            return 1;
        }
        ctx.getSource().sendFailure(Component.literal(acc + " has no password"));
        return 0;
    }

    private int status(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        src.sendSystemMessage(Component.literal("WebCraft bridge on port " + port + ", "
                + sessions.size() + "/" + maxPlayers + " WebCraft players").withStyle(ChatFormatting.GOLD));
        for (WcSession s : sessions.values()) {
            if (s.fake == null || s.fake.isRemoved()) continue;
            ServerPlayer p = s.fake.handle();
            String info = (p.isDeadOrDying() ? " (dead)" : "") + " (WebCraft chunks " + s.sentChunks.size() + ", loading " + s.loading.size()
                    + ", queue " + s.chunkQueue.size() + "; " + s.fake.chunkLoaderInfo() + ", " + s.fake.trackingInfo() + ")";
            src.sendSystemMessage(Component.literal(" - " + s.name + " at " + p.getBlockX() + " " + p.getBlockY() + " "
                    + p.getBlockZ() + info).withStyle(ChatFormatting.GRAY));
        }
        return 1;
    }

    private int kick(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        WcSession s = findSession(name);
        if (s == null) s = findSession(namePrefix + name);
        if (s == null || s.fake == null) {
            ctx.getSource().sendFailure(Component.literal("No WebCraft player with that name"));
            return 0;
        }
        s.fake.kick("Kicked by an admin");
        ctx.getSource().sendSystemMessage(Component.literal("Kicked " + s.name).withStyle(ChatFormatting.GREEN));
        return 1;
    }

    /**
     * Vanilla's /whitelist add asks Mojang for the name, and WebCraft names don't exist there (online-mode
     * servers). This adds the WebCraft player directly, with the same id it gets when joining.
     */
    private int whitelist(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        String fullName = name.startsWith(namePrefix) ? name : namePrefix + name;
        NameAndId id = new NameAndId(renames.uuidOf(fullName), fullName);
        var list = server.getPlayerList().getWhiteList();
        list.add(new net.minecraft.server.players.UserWhiteListEntry(id));
        try {
            list.save();
        } catch (IOException e) {
            logger.log(java.util.logging.Level.WARNING, "Could not save the whitelist", e);
        }
        ctx.getSource().sendSystemMessage(Component.literal(fullName + " is on the whitelist now").withStyle(ChatFormatting.GREEN));
        return 1;
    }

    private int reload(CommandContext<CommandSourceStack> ctx) {
        for (WcSession s : new ArrayList<>(sessions.values())) fail(s, "WebCraft is restarting");
        stopSocket();
        loadSettings();
        textures.load();
        startSocket();
        ctx.getSource().sendSystemMessage(Component.literal("WebCraft bridge reloaded (port " + port + ")").withStyle(ChatFormatting.GREEN));
        return 1;
    }

    // ------------------------------------------------------------------ small helpers

    private WcSession findSession(String name) {
        for (WcSession s : sessions.values()) if (s.name != null && s.name.equalsIgnoreCase(name)) return s;
        return null;
    }

    private static void addPos(JsonObject o, ServerPlayer p) {
        o.addProperty("x", round(p.getX()));
        o.addProperty("y", round(p.getY()));
        o.addProperty("z", round(p.getZ()));
        o.addProperty("yaw", round(p.getYRot()));
        o.addProperty("pitch", round(p.getXRot()));
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static double num(JsonObject o, String key) {
        JsonElement e = o.get(key);
        try {
            return e != null && e.isJsonPrimitive() ? e.getAsDouble() : Double.NaN;
        } catch (NumberFormatException ex) {
            return Double.NaN;
        }
    }

    private static int integer(JsonObject o, String key) {
        double d = num(o, key);
        return Double.isFinite(d) ? (int) Math.floor(d) : 0;
    }

    private static boolean bool(JsonObject o, String key) {
        JsonElement e = o.get(key);
        try {
            return e != null && e.isJsonPrimitive() && e.getAsBoolean();
        } catch (Exception ex) {
            return false;
        }
    }
}
