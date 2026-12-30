package com.skydroid.agent

/**
 * Compact mobile control & strategy profile for a specific Android game.
 * Coordinates use SkyDroid's normalized 0..1000 grid (0,0 top-left, 1000,1000 bottom-right).
 */
data class GameProfile(
    val id: String,
    val name: String,
    val genre: String,
    val packages: List<String>,
    val keywords: List<String>,
    val stickX: Float = 200f,
    val stickY: Float = 760f,
    val jumpX: Float = 860f,
    val jumpY: Float = 760f,
    val fireX: Float = 780f,
    val fireY: Float = 620f,
    val controlsHint: String
)

/**
 * Built-in knowledge base of 27 popular Android games (including Roblox with menu/Play-button
 * handling + sub-game tactics, Poppy Playtime Ch. 5, Minecraft, shooters, runners, horror,
 * puzzles, and reaction games). Enriched with phase rules (MENU -> LOADING -> IN-GAME) so the AI
 * never gets stuck hovering on a Play button.
 */
object GameKnowledge {
    const val AUTO_ID = "auto"

    private const val LAUNCH_RULE =
        "MENU FIRST: If you see a PLAY/START/JOIN button or game card, tap its exact center FIRMLY once (or box ID) and wait 1.5s for loading — do NOT hover over Play."

    val ALL: List<GameProfile> = listOf(
        GameProfile(
            id = "poppy5",
            name = "Poppy Playtime Ch. 5",
            genre = "Horror Puzzle",
            packages = listOf("com.MobEntertainment", "com.mobgames.poppy", "poppyplaytime"),
            keywords = listOf("poppy", "playtime", "chapter 5", "ch 5", "ch5", "grabpack", "huggy", "catnap", "doey", "prototype", "playcare"),
            stickX = 180f, stickY = 740f, jumpX = 870f, jumpY = 760f, fireX = 760f, fireY = 620f,
            controlsHint = "$LAUNCH_RULE Poppy Playtime (Ch.1-5 mobile): Landscape FPS horror-puzzle. Left stick~(180,740) move; drag right half~(650,450)->(800,450) look; Blue/Red/Green GrabPack hands~(760,620)/(870,620) pull levers, batteries & open doors; Jump~(870,760), Crouch~(870,880), Flare/Flashlight top-right. Look for glowing wires/outlets/keycards; run & hide during chases. Use browse if stuck on a puzzle."
        ),
        GameProfile(
            id = "roblox",
            name = "Roblox",
            genre = "Sandbox / Obby",
            packages = listOf("com.roblox.client"),
            keywords = listOf("roblox", "obby", "brookhaven", "blox fruits", "doors", "mm2", "bedwars", "adopt me", "tower of hell", "dandy", "rivals"),
            stickX = 170f, stickY = 760f, jumpX = 870f, jumpY = 770f, fireX = 760f, fireY = 640f,
            controlsHint = "$LAUNCH_RULE Roblox mobile has 2 screens: (1) HOME/EXPERIENCE MENU (portrait): tap a game tile, then tap the BIG GREEN PLAY button squarely ONCE and wait 2s to load (NEVER hover!). If Play doesn't start, tap slightly lower/center or firmer hold. (2) IN-GAME (landscape): Left dynamic thumbstick~(170,760) move; drag right half~(650,400) rotate camera; Jump bottom-right~(870,770); tap Interact/E prompts; hotbar slots bottom-center~(350..650,910). Use browse for specific Roblox experience tips."
        ),
        GameProfile(
            id = "minecraft",
            name = "Minecraft (Bedrock/PE)",
            genre = "Sandbox Survival",
            packages = listOf("com.mojang.minecraftpe"),
            keywords = listOf("minecraft", "mcpe", "bedrock", "creeper", "ender", "crafting", "mine", "steve", "nether"),
            stickX = 160f, stickY = 750f, jumpX = 880f, jumpY = 720f, fireX = 740f, fireY = 580f,
            controlsHint = "$LAUNCH_RULE Minecraft mobile: Title -> Play -> Select World. In-game (landscape): Left stick/D-pad~(160,750) move; drag right side~(620,420) look; Jump~(880,720), Sneak~(880,860), Attack/Use buttons right side OR tap screen to hit/place; HOLD block (700-1500ms) to mine/break. Hotbar bottom-center~(260..740,930); '...' opens inventory/crafting."
        ),
        GameProfile(
            id = "freefire",
            name = "Free Fire / MAX",
            genre = "Battle Royale",
            packages = listOf("com.dts.freefireth", "com.dts.freefiremax"),
            keywords = listOf("free fire", "freefire", "ff max", "booyah", "gloo"),
            stickX = 170f, stickY = 750f, jumpX = 910f, jumpY = 620f, fireX = 830f, fireY = 740f,
            controlsHint = "$LAUNCH_RULE Free Fire mobile: Left stick~(170,750) move; Fire~(830,740) or left fire~(130,450); Scope~(910,490); Jump~(910,620); Crouch~(900,770); Prone~(820,880); Reload weapon slot top-right~(850,150); Gloo Wall~(270,830). Drag fire slightly UP for headshots."
        ),
        GameProfile(
            id = "pubg",
            name = "BGMI / PUBG Mobile",
            genre = "Battle Royale",
            packages = listOf("com.pubg.imobile", "com.tencent.ig", "com.pubg.krmobile"),
            keywords = listOf("bgmi", "pubg", "chicken dinner", "erangel", "livik"),
            stickX = 180f, stickY = 730f, jumpX = 920f, jumpY = 640f, fireX = 820f, fireY = 730f,
            controlsHint = "$LAUNCH_RULE BGMI/PUBG: Left stick~(180,730) move; Fire~(820,730); ADS/Scope~(920,500); Jump~(920,640); Crouch~(890,820); Prone~(820,890); Weapon slots bottom-center~(420/580,910); Loot popup right-center."
        ),
        GameProfile(
            id = "codm",
            name = "Call of Duty: Mobile",
            genre = "FPS Shooter",
            packages = listOf("com.activision.callofduty.shooter", "com.garena.game.codm"),
            keywords = listOf("codm", "cod mobile", "call of duty", "warzone"),
            stickX = 175f, stickY = 740f, jumpX = 920f, jumpY = 600f, fireX = 830f, fireY = 720f,
            controlsHint = "$LAUNCH_RULE COD Mobile: Left stick~(175,740) move; right drag aim; Fire/ADS-Fire~(830,720); Jump~(920,600); Crouch/Slide~(890,800); Reload~(770,850); Scorestreaks bottom-left/right."
        ),
        GameProfile(
            id = "brawlstars",
            name = "Brawl Stars",
            genre = "MOBA Arena",
            packages = listOf("com.supercell.brawlstars"),
            keywords = listOf("brawl stars", "brawler", "supercell", "showdown"),
            stickX = 160f, stickY = 750f, jumpX = 760f, jumpY = 780f, fireX = 860f, fireY = 670f,
            controlsHint = "$LAUNCH_RULE Brawl Stars: Landscape. Left stick~(160,750) move/dodge; tap/drag Red Attack~(860,670) shoot (tap auto-aims); Yellow Super~(760,780) when glowing; Green Gadget~(790,880); Hypercharge~(670,860)."
        ),
        GameProfile(
            id = "subwaysurfers",
            name = "Subway Surfers",
            genre = "Endless Runner",
            packages = listOf("com.kiloo.subwaysurf"),
            keywords = listOf("subway", "surfers", "surfer", "hoverboard"),
            stickX = 500f, stickY = 650f, jumpX = 500f, jumpY = 400f, fireX = 500f, fireY = 650f,
            controlsHint = "$LAUNCH_RULE Subway Surfers: Portrait. Fast swipes! Left/Right swipe~(500,600)->(200/800,600) switch lanes; Swipe UP jump barriers; Swipe DOWN roll under signs/cancel jump; double-tap~(500,600) hoverboard."
        ),
        GameProfile(
            id = "templerun",
            name = "Temple Run 2",
            genre = "Endless Runner",
            packages = listOf("com.imangi.templerun2", "com.imangi.templerun"),
            keywords = listOf("temple run"),
            stickX = 500f, stickY = 650f, jumpX = 500f, jumpY = 400f, fireX = 500f, fireY = 650f,
            controlsHint = "$LAUNCH_RULE Temple Run: Portrait. Swipe LEFT/RIGHT only at turns; Swipe UP jump gaps/roots/fire; Swipe DOWN slide under arches/logs; double-tap for power-up when full."
        ),
        GameProfile(
            id = "geometrydash",
            name = "Geometry Dash",
            genre = "Rhythm Platformer",
            packages = listOf("com.robtopx.geometryjump", "com.robtopx.geometrydashlite"),
            keywords = listOf("geometry dash", "gd", "stereo madness"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "$LAUNCH_RULE Geometry Dash: Landscape one-button precision. Tap center~(500,500) to jump spikes/hit orbs; HOLD~(500,500) to fly ship/wave up and release to drop."
        ),
        GameProfile(
            id = "stumbleguys",
            name = "Stumble Guys",
            genre = "Party Royale",
            packages = listOf("com.kitkagames.fallbuddies"),
            keywords = listOf("stumble guys", "fall guys", "stumble"),
            stickX = 180f, stickY = 740f, jumpX = 860f, jumpY = 750f, fireX = 860f, fireY = 750f,
            controlsHint = "$LAUNCH_RULE Stumble Guys: Landscape. Left stick~(180,740) run forward; right drag camera; Jump/Dive~(860,750) — double-tap Jump to air-dive past gaps & rolling bars."
        ),
        GameProfile(
            id = "amongus",
            name = "Among Us",
            genre = "Social Deduction",
            packages = listOf("com.innersloth.spacemafia"),
            keywords = listOf("among us", "impostor", "crewmate", "skeld"),
            stickX = 150f, stickY = 760f, jumpX = 890f, jumpY = 820f, fireX = 890f, fireY = 660f,
            controlsHint = "$LAUNCH_RULE Among Us: Landscape. Left stick~(150,760) walk; Use/Task~(890,820); Report~(890,660); Map/Sabotage top-right. In task popups, tap/drag switches, wires, sliders & keypad directly."
        ),
        GameProfile(
            id = "genshin",
            name = "Genshin Impact",
            genre = "Action RPG",
            packages = listOf("com.miHoYo.GenshinImpact"),
            keywords = listOf("genshin", "teyvat", "archon", "paimon"),
            stickX = 160f, stickY = 740f, jumpX = 910f, jumpY = 660f, fireX = 830f, fireY = 760f,
            controlsHint = "$LAUNCH_RULE Genshin Impact: Left stick~(160,740) move; right drag camera; Attack~(830,760); Skill E~(740,840); Burst Q~(660,840); Dash~(910,830); Jump~(910,660); Party switch right edge."
        ),
        GameProfile(
            id = "hsr",
            name = "Honkai: Star Rail",
            genre = "Turn-Based RPG",
            packages = listOf("com.HoYoverse.hkrpgoversea"),
            keywords = listOf("star rail", "honkai", "hsr"),
            stickX = 160f, stickY = 740f, jumpX = 860f, jumpY = 770f, fireX = 760f, fireY = 770f,
            controlsHint = "$LAUNCH_RULE Honkai Star Rail: Turn-based! Tap Basic~(860,770) or Skill~(760,770), tap again to confirm target. Tap glowing Ult portraits bottom-left. Auto-Battle top-right."
        ),
        GameProfile(
            id = "wuthering",
            name = "Wuthering Waves",
            genre = "Action RPG",
            packages = listOf("com.kurogame.wutheringwaves.global"),
            keywords = listOf("wuthering", "wuwa"),
            stickX = 160f, stickY = 740f, jumpX = 910f, jumpY = 650f, fireX = 830f, fireY = 760f,
            controlsHint = "$LAUNCH_RULE Wuthering Waves: Left stick~(160,740) move; Attack~(830,760); Skill~(740,840); Echo~(730,680); Liberation~(660,840); Dodge~(910,820); Jump~(910,650)."
        ),
        GameProfile(
            id = "clashroyale",
            name = "Clash Royale",
            genre = "Strategy Card",
            packages = listOf("com.supercell.clashroyale"),
            keywords = listOf("clash royale", "cr ", "elixir", "tower"),
            stickX = 500f, stickY = 600f, jumpX = 500f, jumpY = 600f, fireX = 500f, fireY = 600f,
            controlsHint = "$LAUNCH_RULE Clash Royale: Portrait. Tap card in bottom deck~(260/420/580/740, y=870) then tap arena tile~(250..750, 480..720). Defend first, never leak 10 elixir."
        ),
        GameProfile(
            id = "coc",
            name = "Clash of Clans",
            genre = "Base Strategy",
            packages = listOf("com.supercell.clashofclans"),
            keywords = listOf("clash of clans", "coc", "town hall", "raid"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "$LAUNCH_RULE Clash of Clans: Landscape. Tap unit/spell card along bottom tray~(y=890), then tap/rapid-tap outside red border around enemy base. Re-tap Hero for ability."
        ),
        GameProfile(
            id = "candycrush",
            name = "Candy Crush / Match-3",
            genre = "Puzzle",
            packages = listOf("com.king.candycrushsaga", "com.king.candycrushsodasaga", "com.playrix.gardenscapes"),
            keywords = listOf("candy crush", "match 3", "match-3", "royal match", "gardenscapes"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "$LAUNCH_RULE Match-3 Puzzle: Portrait. Swipe adjacent tiles (ms=160) to form 3+, 4-line, or L/T 5-matches. Prefer bottom moves to trigger cascades."
        ),
        GameProfile(
            id = "chess",
            name = "Chess.com / Lichess",
            genre = "Board Strategy",
            packages = listOf("com.chess", "org.lichess.mobileapp", "org.lichess.mobileV2"),
            keywords = listOf("chess", "lichess", "checkmate"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "$LAUNCH_RULE Chess: Portrait. Two clean taps (source square then target square). Control center, develop minors first, castle early, check hanging pieces."
        ),
        GameProfile(
            id = "2048",
            name = "2048",
            genre = "Number Puzzle",
            packages = listOf("com.gabrielecirulli.app2048", "com.androbaby.game2048"),
            keywords = listOf("2048", "merge tiles"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "$LAUNCH_RULE 2048: Keep largest tile in bottom-left corner! Prefer DOWN and LEFT swipes, rarely RIGHT, almost never UP."
        ),
        GameProfile(
            id = "flappy",
            name = "Flappy / One-Tap Arcade",
            genre = "Arcade Timing",
            packages = listOf("flappy", "com.dotgears.flappybird"),
            keywords = listOf("flappy", "tap jump", "doodle jump", "crossy"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "$LAUNCH_RULE One-tap timing game: Tap center~(500,500) gently when character drops just below the next gap."
        ),
        GameProfile(
            id = "hillclimb",
            name = "Hill Climb Racing",
            genre = "Physics Driving",
            packages = listOf("com.fingersoft.hillclimb", "com.fingersoft.hcr2"),
            keywords = listOf("hill climb", "hcr", "gas brake"),
            stickX = 850f, stickY = 820f, jumpX = 150f, jumpY = 820f, fireX = 850f, fireY = 820f,
            controlsHint = "$LAUNCH_RULE Hill Climb Racing: HOLD Gas bottom-right~(850,820); tap Brake bottom-left~(150,820) when nose rises too steep to prevent flipping."
        ),
        GameProfile(
            id = "asphalt",
            name = "Asphalt / Car Racing",
            genre = "Racing",
            packages = listOf("com.gameloft.android.ANMP.GloftA9HM", "com.ea.game.nfs14_row"),
            keywords = listOf("asphalt", "need for speed", "nfs", "car racing", "drift"),
            stickX = 180f, stickY = 720f, jumpX = 860f, jumpY = 740f, fireX = 860f, fireY = 740f,
            controlsHint = "$LAUNCH_RULE Racing: Nitro bottom-right~(860,740); Drift/Brake bottom-left~(140,740); TouchDrive/lane arrows center-left/right."
        ),
        GameProfile(
            id = "fcmobile",
            name = "FC Mobile / eFootball",
            genre = "Sports",
            packages = listOf("com.ea.gp.fifamobile", "jp.konami.pesam"),
            keywords = listOf("fc mobile", "fifa", "efootball", "pes", "soccer", "football"),
            stickX = 170f, stickY = 750f, jumpX = 880f, jumpY = 660f, fireX = 800f, fireY = 800f,
            controlsHint = "$LAUNCH_RULE Football/Soccer: Left stick~(170,750) dribble; Pass~(800,800); Through~(860,740); Shoot~(880,660); Sprint/Skill~(920,820)."
        ),
        GameProfile(
            id = "granny",
            name = "Granny / Horror Escape",
            genre = "Stealth Horror",
            packages = listOf("com.dvloper.granny", "com.dvloper.grannychaptertwo"),
            keywords = listOf("granny", "horror", "escape room", "slendrina"),
            stickX = 180f, stickY = 760f, jumpX = 850f, jumpY = 780f, fireX = 760f, fireY = 580f,
            controlsHint = "$LAUNCH_RULE Granny/Stealth Horror: Left stick~(180,760) quiet move; drag right side look; Hand/Interact~(760,580) doors/keys; Crouch~(120,560); Hide near beds/closets."
        ),
        GameProfile(
            id = "terraria",
            name = "Terraria",
            genre = "2D Sandbox",
            packages = listOf("com.and.games505.TerrariaPaid"),
            keywords = listOf("terraria", "boss", "wall of flesh"),
            stickX = 160f, stickY = 760f, jumpX = 900f, jumpY = 680f, fireX = 820f, fireY = 760f,
            controlsHint = "$LAUNCH_RULE Terraria mobile: Left stick~(160,760) move; right stick~(820,760) aim/swing/mine; Jump~(900,680); Heal~(920,500); Hotbar top-left~(100..550,80)."
        ),
        GameProfile(
            id = "aimtrainer",
            name = "Aim / Tap / Reaction Game",
            genre = "Reflex / Arcade",
            packages = listOf("aim", "reaction", "piano.tiles", "pianotiles"),
            keywords = listOf("aim", "reaction", "target", "red circle", "piano tiles", "clicker", "tap fast", "whack"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "$LAUNCH_RULE Fast Target / Reaction Game: Tap exact center of target/tile immediately! Use numbered box IDs or burst {\"actions\":[...]} / rapid_tap."
        )
    )

    /** Extra deep tactics for popular Roblox experiences & Poppy Playtime puzzles. */
    private val SUB_GUIDES: Map<String, String> = mapOf(
        "doors" to "Roblox Doors: Watch flickering lights -> hide in nearest closet (E/Interact). Hold still for Seek chase; follow blue Guiding Light cracks.",
        "blox fruits" to "Roblox Blox Fruits: Accept NPC quest matching your level, group mobs, spam fruit/melee attacks + jump dodge; put stats into Melee/Defense/Fruit.",
        "bedwars" to "Roblox BedWars: Collect iron/gold from generator, cover bed with wool immediately, buy blocks+sword, bridge mid for emeralds.",
        "brookhaven" to "Roblox Brookhaven: Tap right-side Icons (house/car/avatar), pick item/spawn, use left stick to move and E/tap doors.",
        "obby" to "Roblox Obby / Tower of Hell: Line camera straight ahead, short W hold + Jump right at edge; avoid over-dragging camera mid-jump.",
        "adopt me" to "Roblox Adopt Me: Follow task bubbles above pet (feed/sleep/shower/school/playground) by tapping teleport arrows.",
        "rivals" to "Roblox Rivals: Strafe left-right with stick while firing, slide-jump corners, switch weapons via hotbar.",
        "chapter 5" to "Poppy Playtime Ch.5: Grab glowing circuit batteries/levers with GrabPack hands, reroute power around pylons, keep flare/flashlight handy in dark vents."
    )

    fun findById(id: String): GameProfile? =
        if (id == AUTO_ID || id.isBlank()) null else ALL.firstOrNull { it.id == id }

    /** Resolves manual override first, then active Android package name, then goal keywords, plus sub-guide hint. */
    fun resolve(selectedId: String, activePkg: String, goal: String): GameProfile? {
        val base = findById(selectedId)
            ?: ALL.firstOrNull { p -> activePkg.isNotBlank() && p.packages.any { activePkg.lowercase().contains(it.lowercase()) } }
            ?: ALL.firstOrNull { p -> goal.isNotBlank() && p.keywords.any { goal.lowercase().contains(it.lowercase()) } }
            ?: return null
        val goalLow = goal.lowercase()
        val extra = SUB_GUIDES.entries.firstOrNull { goalLow.contains(it.key) }?.value
        return if (extra != null && !base.controlsHint.contains(extra.take(18))) {
            base.copy(controlsHint = "${base.controlsHint} $extra")
        } else {
            base
        }
    }
}
