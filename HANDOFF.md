# HANDOFF

Hand-over between Claude sessions. Read this first, keep it current (see CLAUDE.md, "Session handoff").

_Last update: 2026-12-03, version 0.41.1 (branch `claude/ecstatic-johnson-z7k985`, PR MaKaFlo/WebCraft#1 open). Tag pushes are refused by this session's git proxy: the owner makes tags/releases (v0.23.0 not yet tagged)._

## Current state

- Paper plugin, Fabric mod and browser page build and work (Paper 26.3 / Fabric 26.3).
- Built-in textures: **Faithful 32x** (blocks, items, chests, armor, mobs, GUI buttons, pixel font), PPCE for cow,
  mooshroom, pig, rabbit, magma cube (newer layout in Faithful). License: `LICENSE-Faithful.txt`, credit in README.
- Every mob has a textured model now (the block figures in `mobs.js` are only a fallback for packs without pictures).
- 0.41.1: invisible players are not drawn in the browser any more (entity JSON `iv`, `entities.js` hides the group,
  hitbox stays). Tested headless with a bot and the owner's Helden plugin (Tarnumhang).
- Side job 2026-12-03 (not in this repo): owner's own Paper plugin "Helden" (lives, secret chat, hero ability items).
  Sources only in /home/user/helden (container, may be gone) and in the zips delivered to the owner.
- 0.41.0 (owner's wish): account rename, `/webcraft name <neu>` and `/webcraft account rename` (`WcRenames`, keeps the
  UUID). Tested on Paper with bots (items/password/UUID kept, old name blocked, 7-day wait, admin rename back, taken
  and unknown names refused). Fabric compiled only. Admin web page has no rename button yet.
- Side job 2026-11-12/19 (not in this repo): Bau-Event added to the owner's FlorianSMP plugin (subclass main
  `FlorianSMPPlus` + `BauEvent`, jar 2.31.1 delivered as zip; sources in the scratchpad, may be gone).
  Fabric build here needs `-I <init script with mavenLocal()>` because maven.maxhenkel.de is blocked
  (voicechat-api 2.5.0 built from source into ~/.m2).
- 0.40.0 (owner: "VR-Brille mit Controllern wird nicht erkannt"): WebXR (`xr.js`), button "🥽 VR starten" in the game
  menu when `navigator.xr` supports immersive-vr (+ notice at login). Tested headless only with a fake `navigator.xr`,
  fake session and fake xr-standard gamepads against the Paper test server (walk, snap turn, controller aim → dig_start
  and use_on sent, grip hotbar, B → inventory ends the session, normal render loop still fine). NOT tested on a real
  headset: check comfort, wrist HUD placement/readability, controller button numbers on Quest, re-entering VR after
  the inventory. Hand/held item not drawn in VR.
- 0.39.2: first test of 0.39.1 on a real local Paper server (headless browser, real key events): sneaking into a 1.5
  gap works, no server teleports when sprint-jumping over single blocks or up/down steps; tripwire hook, vault, trial
  spawner drawn. Found + fixed: pressing Shift right in front of a 1.5 gap got one teleport back (the server crouches
  one tick later), so the client keeps the standing height for 100 ms after Shift (`player.js crouchReady`).
  Test script: `t2.cjs` (scratchpad, not kept). Fabric not built locally (Maven Central 429), CI builds it.
- 0.39.1 (friend's reports): **sneaking** is 1.5 high like Minecraft (fits under stairs/slabs/snow with 1.5 room,
  stays crouched there, crawls in 0.6 gaps: `player.js updatePose`); **stuck at block edges when jumping**: two causes
  found and fixed in `player.js`: the player could sink 1e-4 into blocks (server saw the overlap → teleport back), and the
  server moves each packet in one step while we sub-step (falling off/landing on edges ended elsewhere → "moved wrongly"):
  `positionForServer` sends the server's own end point then. Checked in a Node fuzz test with a simulated server (18 → 0
  teleports), not on a real server. **Tripwire hook** has a model (was a floating box; server now sends its state, old jar:
  facing only). **Vault / trial spawner** pictures were missing in texturen.zip (Faithful from raw.githubusercontent.com),
  state pictures (`_off`, `_inactive`) are found now. Hook, vault, spawner checked headless with a mocked WebSocket
  (Playwright `routeWebSocket`, no server needed). Jar changes compiled nowhere yet (this container has no Paper/JDK 25:
  CI builds it on main).
- After 0.39.0 (html only, same jar): chat font size and width as settings (`chatSize`, `chatWidth`, CSS vars `--chat-scale/--chat-width`), Esc no longer taken as push-to-talk key. Not tested headless (owner's credit ran out).
- 0.39.0 (owner's wishes): **voice chat** (V menu like Simple Voice Chat: on/off, mute, deafen, push to talk key or
  voice activation, input/output device, volumes, groups with password and type; first-join tutorial; 🔊 over talking
  heads; touch 🎙️ button) through the server's Simple Voice Chat (`WcVoiceSvc`) or built in without it; **locator
  bar** (`wp`, dots over the XP bar); **clickable chat** (run/suggest command, link, copy, hover text). Tested on Paper
  with SVC 2.6.24 and two headless browsers with a fake mic (proximity + group across 300 blocks, 1:1 frames; without
  SVC too), locator dot direction, chat click ran the command. Not tested: real microphones/ears, a Java client with
  the mod, Fabric (compiled only), Safari (needs WebCodecs audio). Fixed on the way: fake players had an immutable
  plugin channel set (SVC's join crashed, other plugins could too).
- 0.38.0 (friend's report: shields in the off hand not shown): entity JSON `off` (off hand item) and `uo` (the raised
  hand is the off hand); others hold items in both hands, shields as a 3D model (`skins.js shieldModel`, Faithful
  `entity/shield` added to texturen.zip + `ENTITY_FILES`) at the side, raised in front while blocking
  (`Entity.blockPose`); first person shows the off hand item on the left (`hand.js setOffItem`), the shield comes up
  while right click holds it (`main.js shieldHand`, main hand first). Tested headless with a bot (`shield.cjs`, face
  direction checked numerically). Shield inventory icon is still the emoji. Seen in tests: a player teleported onto
  blocks placed in the same moment can fall through them (stale chunk data), not fixed.
- 0.37.0 (owner's pick from the idea list: more sounds): own bucket fill/empty, flint and steel, hoe, shovel (path,
  campfire out), axe (strip, copper) sounds (`main.js itemSound`, from the block change after the click, once per click);
  under water everything is muffled (low pass on the master) with a made rumble and bubbles, dark caves build a mood
  and play a made eerie sound every 2-6 min (`sounds.js Ambience`, Web Audio only, no files). Tested headless
  (`/home/user/srv/sndtest.cjs`), not heard by a human yet. Not done: biome music (no free tracks).
- 0.36.1: kick "Flying is not enabled on this server" fixed: a browser that sends no moves (tab in the background,
  game menu, long frame) after a jump was kicked after 4 s on servers with allow-flight=false. While no move came for
  10 ticks the floating counters are reset (`WcFakePlayer.notFloating`); hovering with moves still kicks. Tests:
  `/home/user/srv/float.mjs`, `hover.mjs`, `spam.mjs`. Owner's server showed no WebCraft line in the log at all with
  0.36.0 (jar not picked up by Paper, likely downloaded as .zip); release jar tested fine locally. Deliver the page
  always as `webcraft.html`. Local jars had stale `WcWorlds` classes from an old target/classes (now cleaned).
- License check (2026-10-30): Faithful license point 4 forbids using it as a substitute for Minecraft's graphics where
  the originals aren't allowed (browser players may not own Minecraft). Owner keeps Faithful and asks Faithful for
  permission (English request text written). If they say no: built-in Pixel Perfection CE, Faithful as server pack.
  Also open: PPCE credit/license file missing inside texturen.zip, repo LICENSE should say assets have own licenses.
- 0.36.0 (friend's wish): creative item list puts the item on the mouse (server-side carried, `creative` slot -1 →
  `WcFakePlayer.creativeCarry`, only with infinite materials), then any slot / drag / right click like normal items;
  shift = full stack, clicking the list with another item throws it away. Tested on Paper; Fabric compiled only.
- 0.35.2 (friend's report): drag the carried stack over slots with a button held (right = one each, left = split
  evenly), like Minecraft (`inventory.js dragOver/endDrag` → `click` mode `drag` = `QUICK_CRAFT`). Tested on Paper with
  real mouse events (2x2 grid, chest-less); Fabric compiled only.
- 0.35.1: kick "Invalid move player packet received" when hitting/digging/placing while moving (0.35.0's flushMove sent
  a second position in one tick; now at most one). Checked: old jar kicked in the spam test, new one not. Open: "lag when
  jumping up blocks while standing at them" not reproduced, asked the owner what exactly happens.
- 0.35.0 (friend's reports): off hand works (blocks, torches, food, rockets), off hand slot no longer over hotbar slot 1,
  water gaps between chunks (edge chunks meshed again when the neighbour arrives), building up no longer loses blocks
  (position before actions), less lag (no re-mesh on confirmations), smooth sneaking. Tested headless/with a raw
  WebSocket bot (off hand, 4 blocks built up). Water gap fix not seen on a real GPU yet.
- 0.34.0 (owner's wish: only the jar, everything in game; the server keeps html 0.33.1): `/webcraft account
  create|password|reset|link|unlink|list`. Tested on Paper via console (all subcommands, login with a random password).
  Fabric compiled only.
- 0.33.2: admin code instead of the long token (owner could not copy it in game): 8 characters, "🔑 Admin" button on the
  login page, `/webcraft admin` in WebCraft opens the page directly. Tested headless.
- 0.33.1: elytra felt slow: movement now runs on real time (slow frames were slow motion; measured 31-35 b/s with
  rockets at 5-8 fps, like Minecraft's formula), spectators fly through blocks, water/section seams closed (faces reach
  0.002 over the section edge; checked with a red background).
- 0.33.0 (friend's report): inventory icons in 3D with the real shape (`icons3d.js`), cauldron model (hollow, water/lava/
  powder snow; was a full box with see-through sides), bed model from Faithful's per-side pictures, fence and fence gate
  models. Tested headless (world + inventory screenshots).
- 0.32.0: trident and spear have their own right click animations (first person and for others), enchanting table shows
  the German enchantment name, level and lapis cost (also as tooltip), item tooltips list the enchantments. Tested headless.
- 0.31.1: Q drop made complete: instant prediction in the hotbar, holding Q repeats, Shift+Q stack, inventory resent
  after drop and swap. Tested against the server inventory (Q, held, sword, Shift+Q, last item, F swap, Q in the
  inventory screen, throwing out of the screen): browser and server always the same.
- 0.31.0: elytra (flight physics like Minecraft, rockets, gliding pose and wings for others and in F5) and the Q-drop
  ghost item fix (inventory sent again after `drop`). Tested headless on Paper (glide 14-20 b/s, rocket ~32 b/s, server
  confirms, model screenshot). Not done: elytra wind sound, crash into walls damage, roll when turning. Fabric compiled only.
- 0.30.0 (owner's wish): admin page `/webcraft admin` (OPs only) → link with token, page makes accounts (name +
  password), changes passwords, kicks, links accounts with Minecraft players that were on the server; config
  `self-register`, `web-url`. Tested on Paper headless (create, link, login as the new account, password change, bad token).
  Fabric compiled only. Account names in the list are lower case (passwords.json keys).
- 0.29.0 (owner's wish): passwords for WebCraft accounts (`WcAccounts`): first login sets one (typed twice), then name +
  password; admin reset `/webcraft password <name>`. Tested on Paper headless (register, mismatch, wrong, right, reset).
  Fabric compiled only. `tools/test/bot.mjs` sends `pw` (env `WC_PW`, default `bot-test`).
- 0.28.1: login page without the "Spielart" choice (owner: buggy, single player out for now; the class `.choice` clashed
  with the stonecutter grid CSS). Server side of single player is still there (`hello` mode single), just no button.
  Texture pack button styled like the form.
- 0.28.0 (owner's wish): account linking `/webcraft link` (Java: code, WebCraft: `/webcraft link <code>`, both `link delete`),
  linked WebCraft login plays as the Java account (`WcLinks`). Tested on Paper headless with a hand-written `links.json`
  (login as the linked account, unlink + automatic relogin, wrong code message). Not tested: the Java side (no 26.3 client
  here: code message, click to copy, kick of the online Java player, tab completion), Fabric (compiled only).
- Answered: WebCraft needs only a TCP port (WebSocket), no UDP.
- 0.27.0 (friend's report "redstone ist ganz verbugt", signs, end rods, lanterns): state models in `blockmodels.js` (server
  sends state properties `p`): pistons in all 6 directions + extended base/head, repeater (delay, locked), comparator,
  lever (floor/wall/ceiling), redstone wire (connections, up the wall, color by power), torches as sticks, wall torches
  leaning, observer/dispenser/dropper facing up/down, hopper, lamp on, daylight detector inverted, rails (curves,
  slopes), end rod, lightning rod, lantern (hanging). Signs: board + post shape, text shown (`signs.js`, `WcSigns`) and
  writable (`sign_edit` → editor → `sign`). Tested headless on Paper (screenshots of every row, sign placed and written).
  Fabric compiled, not run. Not checked: comparator front torch look, piston side picture direction on every facing,
  moving pistons are invisible for the 2 ticks of the move (no block entity animation), hanging sign text placement.
- 0.26.0: motion blur, waypoints, item physics, own nametag (F5), boss bars (server sends `boss`). Tested headless.
- 0.25.0: client mods like PvP clients (`mods.js`, 29 switches). Server sends armor (`inv.arm`) and effects (`stats.eff`).
  Tested headless (HUD, menu).
- 0.24.1 (owner's wish): single player survival = normal world, others hidden for him; creative = own world with
  the server's seed. Tested headless. German names don't come any more since `mojang-assets` is off by default:
  asked the owner how to solve it (switch on, or free German names).
- 0.24.0: single player ("Einzelspieler" in the login form, own world on the Paper server, `WcSingle`). Tested headless:
  own world, creative, nether portal into the own nether, saved position, private chat, unload. Not tested: end portal,
  respawn, many single worlds at once (memory). Fabric: refused with a message.
- 0.23.2: drawn bow/crossbow shows the arrow (`bow_pulling_0-2`, `crossbow_pulling_0-2` added to texturen.zip and to
  `make_pack.py EXTRA_ITEMS`, `hand.js drawnPicture`); snowballs, eggs, pearls, splash potions ... are thrown with an arm
  swing (`THROWN`, also sent as `swing` for the others). Other players' drawn bows are not shown yet.
- 0.23.1: eating/drinking stops after one item, the next bite needs a new right click (`interaction.stopUse`, `useLocked`).
- 0.23.0 (tested headless): texture pack page also on the login screen ("🎨 Texturpakete"), upload of a zip
  or a folder (`pack.importFiles`), mod files (.jar with .class / fabric.mod.json) get a clear message. Owner's next
  wish: WebCraft's own client mods with switches before the game (freecam, zoom, fullbright, minimap ...); asked which
  ones and whether the server may forbid cheat-like ones (config). No upload of foreign code (security).
- 0.22.3: 3D glasses on phones: a tap anywhere opens the game menu (touch buttons are hidden there, you were stuck).
- 0.22.2: Modrinth button shows progress and "Geladen ✓" (remembered in localStorage `wc.modrinthLoaded`). Faithful 64x
  tested: 2131 textures in 26 s, shrunk to 32 px like everything (atlas tiles are 32 px).
- 0.22.1: game menu scrolls on phones (options were cut off in landscape). Tested with an emulated phone only.
- 0.22.0: texture packs from Modrinth in the game menu ("Texturpakete ...", `modrinth.js`). The owner asked for
  mods from CurseForge and Modrinth: Java mods can't run in the browser; CurseForge needs an API key (could go via
  the server with a key in the config, if wanted).
- 0.21.0: the owner wants everything legal: built-in **free sounds** (Mineclonia + Minetest Game, `tools/make_sounds.py`,
  `LICENSE-sounds.md`) instead of Mojang's; Mojang sounds and the German names only with `mojang-assets: true`
  (default off). Tested on the Paper test server headless (events, fallbacks, files decode). Not heard by a human yet:
  volumes of the free files may need tuning (`make_sounds.py`). Sources were cloned to `/home/user/free/`.
- 0.20.0: real Minecraft sounds and music (`WcAssets` loads Mojang's assets once, `WcSounds`, browser `sounds.js`,
  setting "Musik"). Tested on the Paper test server headless (mobs, attack, level up, pickup, door, chest, steps,
  fall, hurt arrive and decode). Fabric side compiled, not run. Not yet heard by a human: check volumes and feel.
- 0.19.0: German names of blocks, items and mobs (`WcLang`: server loads de_de.json from Mojang once; option
  "Namen: Deutsch / English", default German). The menu texts were German already. Fabric side compiled, not run.
- Done in session 2026-10-28, part 3 (0.17.1 → 0.18.0): options for hitboxes and chunk borders (also F3+B/G),
  F5 third person (behind/front, own skin; server sends the own skin in `welcome`, also used for the first-person arm),
  Tag/Nacht top left, zombie/husk had only one leg and one arm (fixed: mirrored left limbs).
- Done in session 2026-10-28, part 2 (0.16.0 → 0.17.0): phones and controllers
  - Touch controls (`touch.js`): joystick, buttons, drag to look, hotbar taps, close button, fullscreen + landscape.
  - Optional gyro look (setting "Gyro-Steuerung", off by default; needs https, the owner's server has it).
  - Game controllers (`gamepad.js`, console layout, also menu navigation), 3D glasses mode (`vr.js`, side by side,
    gyro head tracking with tilt, own HUD, eye distance setting; Back on the pad toggles it).
  - 0.17.1: lens correction for the 3D glasses (setting "Linsenkorrektur", default 60 %).
  - Tested headless only (emulated touch, fake gamepad, synthetic orientation events). Needs a real phone test.
- Done in session 2026-10-28 (0.15.1 → 0.16.0):
  - Sky light (`world.js heights()/floodSky()`, mobs and hand via `brightnessAt()`), caves/rooms are dark.
  - Fixed bright gaps at block edges (atlas UV inset was too small, alphaTest cut holes).
  - Textured models: bat, frog, axolotl, goat, camel (+ camel husk), armadillo, sniffer, warden, ravager, breeze
    (with wind), tropical fish (pattern + colors: plugin/mod send `var`, `col`, `col2`), ender dragon.
    `skins.js` parts can have a `parent` now.
  - Game menu in Minecraft's pixel font (`tools/make_font.py` → `mcfont.ttf`, umlauts/ß drawn by hand).
  - Empty hand: textured arm (pack's Steve) at Minecraft's exact first-person place.
  - Silverfish checked: the model is right, the shaggy look is Faithful's picture (sparse hair pixels in the fur layer).

## Untested / to check

- 0.17.0 on a real phone: touch layout size, gyro direction/feel, controller over Bluetooth, 3D glasses (check comfort,
  eye distance, lens correction strength, frame rate). Inventory with a controller: only B/Y close
  it, slots can't be picked with the pad yet (touch works).

- 0.15.1: Esc in a chest should only close it (mouse is caught again after the key-up). Needs a real browser (owner).
- 0.16.0 not yet tried on the real server. Sky light: check performance on weaker PCs (meshing ~10-20 % slower).
- Fabric: tropical fish colors compiled but not run on the Fabric test server.
- New mob models were checked in one screenshot grid only; animations (legs) of the new quadrupeds not looked at.

## Open wishes / next steps

- Owner (2026-11-01): always deliver the jars too, also for browser-only changes. The proxy blocks CI artifact
  downloads (Azure blob): give the owner the Actions run link.

- Sounds: maybe cave ambience (`ambient.cave` mood), under-water music, biome music (`music.overworld.*`), jukebox
  discs, item use sounds the server leaves to the client (bucket fill, flint and steel, hoe till ...).
- Ideas offered to the owner: own skin upload. Possible: inventory navigation with the controller.
- Warden glow layers, baby pictures of the new mobs (`goat_baby`, `axolotl_*_baby`, `camel_baby`, `snifflet` ...).
- Cow, pig, rabbit, magma cube could use new models for the Faithful pictures.
- The owner cares about cost: keep sessions lean (few screenshots, batch changes, one build per batch).

## Repository

- GitHub: `https://github.com/MaKaFlo/WebCraft` (old URL `https://github.com/MaKaFlo/webcraft` still redirects;
  the local `origin` was switched to the new URL on 2026-10-30).

## Local paths (session container, may be gone)

- Session 2026-11-01 container: network limited (no api.adoptium.net, papermc, faithfulpack.net, Mojang, fabricmc).
  Works: github.com git, raw.githubusercontent.com (Faithful: `Faithful-Resource-Pack/Faithful-Java-32x/java-latest`),
  Maven Central, npm, PyPI. So only the web part could be built and tested.

- Session 2026-11-02 (later): owner allowed papermc/mojang/adoptium/fabricmc hosts. JDK 25 in `/home/user/tools`,
  `maven.maxhenkel.de` still blocked: voicechat-api 2.5.0 built from github.com/henkelmax/simple-voice-chat `api/`
  with javac and `mvn install:install-file` into ~/.m2. Paper test server `/home/user/srv` (flat world, offline mode).
- Session 2026-11-02: the cloud proxy breaks plain `ws://` to the owner's server even when the host is allowed (it
  rewrites the 101's `Connection: Upgrade` to `close`, Chromium refuses, raw clients are cut off). Joining the real
  server from a session needs `wss://` (the server has no https WebCraft endpoint yet). Own test server needs these
  hosts allowed: api/fill.papermc.io, piston-meta/piston-data.mojang.com, libraries.minecraft.net, api.adoptium.net.

- Test servers: `/home/user/srv` (Paper, scripts `*.cjs`, e.g. `mobgrid.cjs`, `skylight.cjs`, `emptyhand.cjs`),
  `/home/user/fsrv` (Fabric). JDK 25: `/home/user/tools/jdk-25.0.5+8` (Maven needs `JAVA_HOME` set to it).
- Texture sources: Faithful unpacked in `/home/user/faithful/x`, PPCE in `/tmp/ppce`. If gone, download again
  (works from the session container):
  `curl -sSfL -o faithful.zip "https://database.faithfulpack.net/packs/32x-Java/September%202026/Faithful%2032x%20-%2026.3.zip"`
  (Faithful 32x for 26.3, ~13 MB, 5300 files); PPCE: github.com/Athemis/PixelPerfectionCE.
- `tools/make_font.py` needs `pip install fonttools`.
