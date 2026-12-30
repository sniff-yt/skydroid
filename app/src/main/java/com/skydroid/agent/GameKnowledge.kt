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
 * Built-in knowledge base of 26 popular Android games (including Poppy Playtime Ch. 5,
 * Roblox, Minecraft, shooters, runners, fighters, horror, puzzles, and reaction games).
 * Automatically injected into the AI's compact system prompt by package name or goal text.
 */
object GameKnowledge {
    const val AUTO_ID = "auto"

    val ALL: List<GameProfile> = listOf(
        GameProfile(
            id = "poppy5",
            name = "Poppy Playtime Ch. 5",
            genre = "Horror Puzzle",
            packages = listOf("com.MobEntertainment", "com.mobgames.poppy", "poppyplaytime"),
            keywords = listOf("poppy", "playtime", "chapter 5", "ch 5", "ch5", "grabpack", "huggy", "catnap", "doey", "prototype"),
            stickX = 180f, stickY = 740f, jumpX = 870f, jumpY = 760f, fireX = 760f, fireY = 620f,
            controlsHint = "Poppy Playtime (Ch.1-5 mobile): Landscape FPS horror-puzzle. Left stick~(180,740) move; drag right half~(650,450)->(800,450) look; Left/Right GrabPack hand icons bottom-right~(760,620)/(870,620) to grab levers/batteries/doors; Jump~(870,760), Crouch~(870,880), Flashlight/Flare near top-right. Solve power/circuit puzzles before running; sprint away when chased."
        ),
        GameProfile(
            id = "roblox",
            name = "Roblox",
            genre = "Sandbox / Obby",
            packages = listOf("com.roblox.client"),
            keywords = listOf("roblox", "obby", "brookhaven", "blox fruits", "doors", "mm2", "bedwars", "adopt me", "tower of hell"),
            stickX = 170f, stickY = 760f, jumpX = 870f, jumpY = 770f, fireX = 760f, fireY = 640f,
            controlsHint = "Roblox mobile: Landscape. Left dynamic thumbstick~(170,760) move; drag right half~(650,400) rotate camera; Jump button bottom-right~(870,770); tap Interact/E prompts directly; hotbar tool slots bottom-center~(350..650,910). Obbies: short W hold + Jump. Combat (Blox Fruits/BedWars): aim + rapid tap attack/ability buttons right side."
        ),
        GameProfile(
            id = "minecraft",
            name = "Minecraft (Bedrock/PE)",
            genre = "Sandbox Survival",
            packages = listOf("com.mojang.minecraftpe"),
            keywords = listOf("minecraft", "mcpe", "bedrock", "creeper", "ender", "crafting", "mine", "steve"),
            stickX = 160f, stickY = 750f, jumpX = 880f, jumpY = 720f, fireX = 740f, fireY = 580f,
            controlsHint = "Minecraft mobile: Landscape. Left stick/D-pad~(160,750) move; drag right side~(620,420) look; Jump~(880,720), Sneak/Crouch~(880,860), Attack/Use/Interact buttons right side OR tap screen directly to hit/place; HOLD on block to mine/break. Hotbar slots 1-9 along bottom-center~(260..740,930); '...' opens inventory/crafting."
        ),
        GameProfile(
            id = "freefire",
            name = "Free Fire / MAX",
            genre = "Battle Royale",
            packages = listOf("com.dts.freefireth", "com.dts.freefiremax"),
            keywords = listOf("free fire", "freefire", "ff max", "booyah", "gloo"),
            stickX = 170f, stickY = 750f, jumpX = 910f, jumpY = 620f, fireX = 830f, fireY = 740f,
            controlsHint = "Free Fire mobile: Left stick~(170,750) move; Fire~(830,740) or left fire~(130,450); Scope/ADS~(910,490); Jump~(910,620); Crouch~(900,770); Prone~(820,880); Reload top-right weapon slot~(850,150); Gloo Wall~(270,830). Drag aim slightly UP for headshots."
        ),
        GameProfile(
            id = "pubg",
            name = "BGMI / PUBG Mobile",
            genre = "Battle Royale",
            packages = listOf("com.pubg.imobile", "com.tencent.ig", "com.pubg.krmobile"),
            keywords = listOf("bgmi", "pubg", "chicken dinner", "erangel", "livik"),
            stickX = 180f, stickY = 730f, jumpX = 920f, jumpY = 640f, fireX = 820f, fireY = 730f,
            controlsHint = "BGMI/PUBG: Left stick~(180,730) move; Fire~(820,730); ADS/Scope~(920,500); Jump~(920,640); Crouch~(890,820); Prone~(820,890); Weapon slots bottom-center~(420/580,910); Loot popup right-center."
        ),
        GameProfile(
            id = "codm",
            name = "Call of Duty: Mobile",
            genre = "FPS Shooter",
            packages = listOf("com.activision.callofduty.shooter", "com.garena.game.codm"),
            keywords = listOf("codm", "cod mobile", "call of duty", "warzone"),
            stickX = 175f, stickY = 740f, jumpX = 920f, jumpY = 600f, fireX = 830f, fireY = 720f,
            controlsHint = "COD Mobile: Left stick~(175,740) move; right drag aim; Fire/ADS-Fire~(830,720); Jump~(920,600); Crouch/Slide~(890,800); Reload~(770,850); Scorestreaks bottom-left/right."
        ),
        GameProfile(
            id = "brawlstars",
            name = "Brawl Stars",
            genre = "MOBA Arena",
            packages = listOf("com.supercell.brawlstars"),
            keywords = listOf("brawl stars", "brawler", "supercell", "showdown"),
            stickX = 160f, stickY = 750f, jumpX = 760f, jumpY = 780f, fireX = 860f, fireY = 670f,
            controlsHint = "Brawl Stars: Landscape. Left stick~(160,750) move/dodge; tap/drag Red Attack stick~(860,670) shoot (tap auto-aims); Yellow Super~(760,780) when glowing; Green Gadget~(790,880); Purple Hypercharge~(670,860)."
        ),
        GameProfile(
            id = "subwaysurfers",
            name = "Subway Surfers",
            genre = "Endless Runner",
            packages = listOf("com.kiloo.subwaysurf"),
            keywords = listOf("subway", "surfers", "surfer", "hoverboard"),
            stickX = 500f, stickY = 650f, jumpX = 500f, jumpY = 400f, fireX = 500f, fireY = 650f,
            controlsHint = "Subway Surfers: Portrait. Fast swipes! Left/Right swipe~(500,600)->(200/800,600) switch lanes; Swipe UP jump barriers; Swipe DOWN roll under signs/cancel jump; double-tap~(500,600) activates hoverboard on danger."
        ),
        GameProfile(
            id = "templerun",
            name = "Temple Run 2",
            genre = "Endless Runner",
            packages = listOf("com.imangi.templerun2", "com.imangi.templerun"),
            keywords = listOf("temple run"),
            stickX = 500f, stickY = 650f, jumpX = 500f, jumpY = 400f, fireX = 500f, fireY = 650f,
            controlsHint = "Temple Run: Portrait. Swipe LEFT/RIGHT only at turns; Swipe UP jump gaps/roots/fire; Swipe DOWN slide under arches/logs; double-tap for power-up when full."
        ),
        GameProfile(
            id = "geometrydash",
            name = "Geometry Dash",
            genre = "Rhythm Platformer",
            packages = listOf("com.robtopx.geometryjump", "com.robtopx.geometrydashlite"),
            keywords = listOf("geometry dash", "gd", "stereo madness"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "Geometry Dash: Landscape one-button precision. Tap anywhere~(500,500) to jump spikes/hit orbs; HOLD~(500,500) to keep flying ship/wave up and release to drop. Jump slightly BEFORE spikes."
        ),
        GameProfile(
            id = "stumbleguys",
            name = "Stumble Guys",
            genre = "Party Royale",
            packages = listOf("com.kitkagames.fallbuddies"),
            keywords = listOf("stumble guys", "fall guys", "stumble"),
            stickX = 180f, stickY = 740f, jumpX = 860f, jumpY = 750f, fireX = 860f, fireY = 750f,
            controlsHint = "Stumble Guys: Landscape. Left stick~(180,740) run forward; right-side drag turns camera; Jump/Dive~(860,750) — double-tap Jump to air-dive forward past gaps and rolling obstacles."
        ),
        GameProfile(
            id = "amongus",
            name = "Among Us",
            genre = "Social Deduction",
            packages = listOf("com.innersloth.spacemafia"),
            keywords = listOf("among us", "impostor", "crewmate", "skeld"),
            stickX = 150f, stickY = 760f, jumpX = 890f, jumpY = 820f, fireX = 890f, fireY = 660f,
            controlsHint = "Among Us: Landscape. Left stick~(150,760) walk; Use/Task button bottom-right~(890,820); Report~(890,660); Sabotage/Map top-right. Inside task popups, tap/drag switches, wires, sliders, and keypad directly."
        ),
        GameProfile(
            id = "genshin",
            name = "Genshin Impact",
            genre = "Action RPG",
            packages = listOf("com.miHoYo.GenshinImpact"),
            keywords = listOf("genshin", "teyvat", "archon", "paimon"),
            stickX = 160f, stickY = 740f, jumpX = 910f, jumpY = 660f, fireX = 830f, fireY = 760f,
            controlsHint = "Genshin Impact: Landscape. Left stick~(160,740) move; right drag camera; Attack~(830,760) tap/combo; Skill E~(740,840); Burst Q~(660,840); Dash/Sprint~(910,830); Jump~(910,660); Party switch right edge~(920,250..500)."
        ),
        GameProfile(
            id = "hsr",
            name = "Honkai: Star Rail",
            genre = "Turn-Based RPG",
            packages = listOf("com.HoYoverse.hkrpgoversea"),
            keywords = listOf("star rail", "honkai", "hsr"),
            stickX = 160f, stickY = 740f, jumpX = 860f, jumpY = 770f, fireX = 760f, fireY = 770f,
            controlsHint = "Honkai Star Rail: Turn-based! Tap Basic Attack~(860,770) or Skill~(760,770) bottom-right, then tap again to confirm target. Tap glowing circular Ult portraits bottom-left when ready. Toggle Auto-Battle top-right."
        ),
        GameProfile(
            id = "wuthering",
            name = "Wuthering Waves",
            genre = "Action RPG",
            packages = listOf("com.kurogame.wutheringwaves.global"),
            keywords = listOf("wuthering", "wuwa"),
            stickX = 160f, stickY = 740f, jumpX = 910f, jumpY = 650f, fireX = 830f, fireY = 760f,
            controlsHint = "Wuthering Waves: Left stick~(160,740) move; Attack~(830,760); Skill~(740,840); Echo~(730,680); Liberation~(660,840); Dodge~(910,820); Jump~(910,650). Dodge right as enemy flashes."
        ),
        GameProfile(
            id = "clashroyale",
            name = "Clash Royale",
            genre = "Strategy Card",
            packages = listOf("com.supercell.clashroyale"),
            keywords = listOf("clash royale", "cr ", "elixir", "tower"),
            stickX = 500f, stickY = 600f, jumpX = 500f, jumpY = 600f, fireX = 500f, fireY = 600f,
            controlsHint = "Clash Royale: Portrait. Tap one of 4 cards in bottom deck~(260,420,580,740, y=870) then tap arena tile~(250..750, 480..720) to deploy. Never leak 10 elixir; defend threats on your half first, then counter-push."
        ),
        GameProfile(
            id = "coc",
            name = "Clash of Clans",
            genre = "Base Strategy",
            packages = listOf("com.supercell.clashofclans"),
            keywords = listOf("clash of clans", "coc", "town hall", "raid"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "Clash of Clans: Landscape. Tap unit/spell card along bottom tray~(y=890), then tap/rapid-tap outside red border around enemy base to deploy. Tap Hero icon again to trigger ability."
        ),
        GameProfile(
            id = "candycrush",
            name = "Candy Crush / Match-3",
            genre = "Puzzle",
            packages = listOf("com.king.candycrushsaga", "com.king.candycrushsodasaga", "com.playrix.gardenscapes"),
            keywords = listOf("candy crush", "match 3", "match-3", "royal match", "gardenscapes"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "Match-3 Puzzle: Portrait. Swipe two adjacent tiles (short ~100px swipe, ms=160) to form 3+, 4-line, or L/T 5-matches. Prefer bottom moves to trigger cascades and combine striped+wrapped candies."
        ),
        GameProfile(
            id = "chess",
            name = "Chess.com / Lichess",
            genre = "Board Strategy",
            packages = listOf("com.chess", "org.lichess.mobileapp", "org.lichess.mobileV2"),
            keywords = listOf("chess", "lichess", "checkmate"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "Chess: Portrait. Tap source piece square, then tap destination square (two clean taps). Control center (e4/d4/e5/d5), develop knights/bishops before queen, castle early, watch checks & hanging pieces."
        ),
        GameProfile(
            id = "2048",
            name = "2048",
            genre = "Number Puzzle",
            packages = listOf("com.gabrielecirulli.app2048", "com.androbaby.game2048"),
            keywords = listOf("2048", "merge tiles"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "2048: Portrait. Keep largest tile locked in bottom-left corner! Prefer DOWN and LEFT swipes, occasionally RIGHT, almost never UP unless board is stuck."
        ),
        GameProfile(
            id = "flappy",
            name = "Flappy / One-Tap Arcade",
            genre = "Arcade Timing",
            packages = listOf("flappy", "com.dotgears.flappybird"),
            keywords = listOf("flappy", "tap jump", "doodle jump", "crossy"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "One-tap timing game: Tap center~(500,500) gently right when character drops slightly below the next gap opening. Use short single taps or tiny 2-tap bursts, never rapid spam above the pipe."
        ),
        GameProfile(
            id = "hillclimb",
            name = "Hill Climb Racing",
            genre = "Physics Driving",
            packages = listOf("com.fingersoft.hillclimb", "com.fingersoft.hcr2"),
            keywords = listOf("hill climb", "hcr", "gas brake"),
            stickX = 850f, stickY = 820f, jumpX = 150f, jumpY = 820f, fireX = 850f, fireY = 820f,
            controlsHint = "Hill Climb Racing: Landscape. HOLD Gas pedal bottom-right~(850,820) to accelerate; tap/hold Brake bottom-left~(150,820) whenever front flips too high or landing steep downhill to avoid head-flip."
        ),
        GameProfile(
            id = "asphalt",
            name = "Asphalt / Car Racing",
            genre = "Racing",
            packages = listOf("com.gameloft.android.ANMP.GloftA9HM", "com.ea.game.nfs14_row"),
            keywords = listOf("asphalt", "need for speed", "nfs", "car racing", "drift"),
            stickX = 180f, stickY = 720f, jumpX = 860f, jumpY = 740f, fireX = 860f, fireY = 740f,
            controlsHint = "Racing: Landscape. Nitro/Boost button bottom-right~(860,740); Drift/Brake bottom-left~(140,740); TouchDrive/lane arrows center-left/right when visible."
        ),
        GameProfile(
            id = "fcmobile",
            name = "FC Mobile / eFootball",
            genre = "Sports",
            packages = listOf("com.ea.gp.fifamobile", "jp.konami.pesam"),
            keywords = listOf("fc mobile", "fifa", "efootball", "pes", "soccer", "football"),
            stickX = 170f, stickY = 750f, jumpX = 880f, jumpY = 660f, fireX = 800f, fireY = 800f,
            controlsHint = "Football/Soccer: Landscape. Left stick~(170,750) dribble/aim; Pass~(800,800); Through~(860,740); Shoot/Clear~(880,660); Sprint/Skill~(920,820)."
        ),
        GameProfile(
            id = "granny",
            name = "Granny / Horror Escape",
            genre = "Stealth Horror",
            packages = listOf("com.dvloper.granny", "com.dvloper.grannychaptertwo"),
            keywords = listOf("granny", "horror", "escape room", "slendrina"),
            stickX = 180f, stickY = 760f, jumpX = 850f, jumpY = 780f, fireX = 760f, fireY = 580f,
            controlsHint = "Granny/Stealth Horror: Landscape. Left stick~(180,760) move quietly; drag right side look around; Hand/Interact icon appears right-center~(760,580) to pick up keys/open doors; Crouch~(120,560) or Hide icon near beds/closets. Drop items quietly."
        ),
        GameProfile(
            id = "terraria",
            name = "Terraria",
            genre = "2D Sandbox",
            packages = listOf("com.and.games505.TerrariaPaid"),
            keywords = listOf("terraria", "boss", "wall of flesh"),
            stickX = 160f, stickY = 760f, jumpX = 900f, jumpY = 680f, fireX = 820f, fireY = 760f,
            controlsHint = "Terraria mobile: Landscape. Left stick~(160,760) walk/fly; right stick~(820,760) aim & swing/shoot/mine; Jump~(900,680); Heal~(920,500); Hotbar top-left~(100..550,80)."
        ),
        GameProfile(
            id = "aimtrainer",
            name = "Aim / Tap / Reaction Game",
            genre = "Reflex / Arcade",
            packages = listOf("aim", "reaction", "piano.tiles", "pianotiles"),
            keywords = listOf("aim", "reaction", "target", "red circle", "piano tiles", "clicker", "tap fast", "whack"),
            stickX = 500f, stickY = 500f, jumpX = 500f, jumpY = 500f, fireX = 500f, fireY = 500f,
            controlsHint = "Fast Target / Reaction / Tap Game: Tap the exact center of the target/tile immediately! Zero hesitation. If multiple targets or a high-HP button appear, emit a JSON burst {\"actions\":[...]} or rapid_tap."
        )
    )

    fun findById(id: String): GameProfile? =
        if (id == AUTO_ID || id.isBlank()) null else ALL.firstOrNull { it.id == id }

    /** Resolves manual override first, then active Android package name, then goal keywords. */
    fun resolve(selectedId: String, activePkg: String, goal: String): GameProfile? {
        findById(selectedId)?.let { return it }
        val pkgLow = activePkg.lowercase()
        if (pkgLow.isNotEmpty()) {
            ALL.firstOrNull { p -> p.packages.any { pkgLow.contains(it.lowercase()) } }?.let { return it }
        }
        val goalLow = goal.lowercase()
        if (goalLow.isNotEmpty()) {
            ALL.firstOrNull { p -> p.keywords.any { goalLow.contains(it.lowercase()) } }?.let { return it }
        }
        return null
    }
}
