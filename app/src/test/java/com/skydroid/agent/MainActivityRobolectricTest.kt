package com.skydroid.agent

import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * REAL Android runtime test workaround (Robolectric on SDK 34) since /dev/kvm is absent in CI.
 * Actually boots MainActivity, inflates activity_main.xml, clicks every tab/button/toggle,
 * verifies ChatStore Buddy->Chat live sync, and validates provider switching end-to-end!
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityRobolectricTest {

    @Before
    fun resetChat() {
        ChatStore.clear()
    }

    @Test
    fun mainActivity_bootsAllTabsSwitchAndButtonsRespond() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        val panelChat = activity.findViewById<View>(R.id.panelChat)
        val panelModels = activity.findViewById<View>(R.id.panelModels)
        val panelSetup = activity.findViewById<View>(R.id.panelSetup)

        val btnTabChat = activity.findViewById<TextView>(R.id.btnTabChat)
        val btnTabModels = activity.findViewById<TextView>(R.id.btnTabModels)
        val btnTabSetup = activity.findViewById<TextView>(R.id.btnTabSetup)

        // Default lands on Chat tab with interactive Buddy preview
        assertEquals(View.VISIBLE, panelChat.visibility)
        assertEquals(View.GONE, panelModels.visibility)
        assertEquals(View.GONE, panelSetup.visibility)
        val preview = activity.findViewById<SkyDroidBuddyView>(R.id.emptyBuddyPreview)
        assertEquals(BuddyMood.IDLE, preview.mood)
        assertTrue(preview.performClick())
        assertEquals(BuddyMood.HAPPY, preview.mood)

        // Switch to Models tab (Provider page)
        assertTrue(btnTabModels.performClick())
        assertEquals(View.GONE, panelChat.visibility)
        assertEquals(View.VISIBLE, panelModels.visibility)
        assertEquals(View.GONE, panelSetup.visibility)

        // Click "Use Kilo API" and verify Prefs + Active badge update!
        assertTrue(activity.findViewById<View>(R.id.btnUseKilo).performClick())
        assertEquals(ProviderType.KILO, Prefs.getProvider(activity))
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.badgeKilo).visibility)

        // Click "Use Keyless Cloud" and verify default live vision model activates!
        assertTrue(activity.findViewById<View>(R.id.btnUseKeyless).performClick())
        assertEquals(ProviderType.KEYLESS, Prefs.getProvider(activity))
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.badgeKeyless).visibility)
        assertEquals("particle-ai/particle-1:free", Prefs.getKeylessModel(activity))

        // Switch to Setup tab and toggle App <-> Game mode + Cursor switch + Game selector!
        assertTrue(btnTabSetup.performClick())
        assertEquals(View.VISIBLE, panelSetup.visibility)
        assertTrue(activity.findViewById<View>(R.id.btnModeGame).performClick())
        assertTrue(Prefs.isGameMode(activity))
        assertTrue(activity.findViewById<View>(R.id.btnModeApp).performClick())
        assertTrue(!Prefs.isGameMode(activity))

        // Verify new v3.2.0 Setup controls exist and respond cleanly
        val swCursor = activity.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swShowCursor)
        assertTrue(swCursor.isChecked)
        swCursor.isChecked = false
        assertTrue(!Prefs.showAiCursor(activity))
        swCursor.isChecked = true
        assertTrue(Prefs.showAiCursor(activity))

        val swBuddyTouch = activity.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swBuddyTouch)
        assertTrue(!swBuddyTouch.isChecked)
        swBuddyTouch.isChecked = true
        assertTrue(Prefs.buddyInteractiveTouch(activity))
        swBuddyTouch.isChecked = false
        assertTrue(!Prefs.buddyInteractiveTouch(activity))

        val spGames = activity.findViewById<android.widget.Spinner>(R.id.spGameProfile)
        assertEquals(GameKnowledge.ALL.size + 1, spGames.adapter.count)
        assertEquals("Buddy", activity.findViewById<TextView>(R.id.btnToggleBuddy).text.toString())
        assertEquals("lfm2.5-vl-450m-int4", Prefs.getPhoneModel(activity))
        assertEquals("particle-ai/particle-1:free", Prefs.getKiloModel(activity))
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.chipTerminal).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.chipGuide).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btnRecordDemo).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.btnMacros).visibility)

        // Verify Dynamic Island NotificationReplyReceiver was removed cleanly from manifest
        val pm = activity.packageManager
        val pkgInfo = pm.getPackageInfo(activity.packageName, android.content.pm.PackageManager.GET_RECEIVERS or android.content.pm.PackageManager.GET_PERMISSIONS)
        val receiverNames = pkgInfo.receivers?.map { it.name }.orEmpty()
        assertTrue(receiverNames.none { it.contains("NotificationReplyReceiver") })
        val perms = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertTrue(perms.none { it == "android.permission.POST_PROMOTED_NOTIFICATIONS" })

        // Verify Smart Auto-Router, Reflex Mode, and Fine Grid switches respond cleanly
        val swRouter = activity.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swSmartRouter)
        assertTrue(swRouter.isChecked)
        swRouter.isChecked = false
        assertTrue(!Prefs.isSmartRouterEnabled(activity))
        swRouter.isChecked = true
        assertTrue(Prefs.isSmartRouterEnabled(activity))

        val swReflex = activity.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swReflexMode)
        swReflex.isChecked = true
        assertTrue(Prefs.isReflexModeEnabled(activity))
        swReflex.isChecked = false

        val swFine = activity.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swFineGrid)
        swFine.isChecked = true
        assertTrue(Prefs.isFineGridEnabled(activity))
        swFine.isChecked = false

        // Verify Roblox sub-guide + MENU->PLAY launch rule
        val doors = GameKnowledge.resolve("auto", "com.roblox.client", "play Doors")!!
        assertTrue(doors.controlsHint.contains("PLAY", ignoreCase = true))
        assertTrue(doors.controlsHint.contains("closet", ignoreCase = true))

        // Verify DeviceTerminal built-in probe returns real phone fingerprint & blocks rm
        val termProfile = DeviceTerminal.profileSummary(activity, 1080, 2400, activity.packageName)
        assertTrue(termProfile.contains("1080x2400"))
        assertTrue(DeviceTerminal.exec(activity, "rm -rf /").startsWith("Blocked"))

        // Draw every single cute M3 Expressive BuddyMood + CursorView + Numbered Box Annotator!
        val buddy = SkyDroidBuddyView(activity)
        val bmp = android.graphics.Bitmap.createBitmap(360, 640, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        buddy.layout(0, 0, 120, 120)
        for (m in BuddyMood.entries) {
            buddy.mood = m
            buddy.draw(canvas)
        }
        val cursor = SkyDroidCursorView(activity)
        cursor.layout(0, 0, 96, 96)
        cursor.triggerClickRipple(gameMode = true)
        cursor.draw(canvas)
        val annotated = AiFrameAnnotator().annotateForAi(bmp, gameMode = true, lastDiffNote = "NO_CHANGE")
        assertEquals(360, annotated.width)
        assertEquals(640, annotated.height)
        annotated.recycle()
        bmp.recycle()

        // Switch back to Chat tab — verifies the "can't press Chat button" bug is 100% fixed!
        assertTrue(btnTabChat.performClick())
        assertEquals(View.VISIBLE, panelChat.visibility)
        assertEquals(View.GONE, panelModels.visibility)
        assertEquals(View.GONE, panelSetup.visibility)

        // Simulate Buddy drawer prompt -> verify it appears live in rvChat!
        val rvChat = activity.findViewById<RecyclerView>(R.id.rvChat)
        val chatEmptyBox = activity.findViewById<View>(R.id.chatEmptyBox)
        ChatStore.add(ChatRole.USER_BUDDY, "Play the game", tag = "Buddy")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        // 2 provider-switch system logs + 1 Buddy prompt = 3 messages
        assertEquals(3, rvChat.adapter?.itemCount)
        assertEquals("Play the game", ChatStore.snapshot().last().text)
        assertEquals(View.GONE, chatEmptyBox.visibility)

        // Click Clear -> empties chat and shows empty state again!
        assertTrue(activity.findViewById<View>(R.id.chipClear).performClick())
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, rvChat.adapter?.itemCount)
        assertEquals(View.VISIBLE, chatEmptyBox.visibility)

        // Toggle Mode: Chat -> Mode: Agent
        val chipRunMode = activity.findViewById<TextView>(R.id.chipRunMode)
        assertEquals("Mode: Chat", chipRunMode.text.toString())
        assertTrue(chipRunMode.performClick())
        assertEquals("Mode: Agent", chipRunMode.text.toString())
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.chipPlayArena).visibility)

        controller.destroy()
    }

    @Test
    fun playArenaActivity_bootsAndPlaysWithBuddy() {
        val controller = Robolectric.buildActivity(PlayArenaActivity::class.java).setup()
        val act = controller.get()
        assertTrue(act.findViewById<View>(android.R.id.content).visibility == View.VISIBLE)
        controller.destroy()
    }
}
