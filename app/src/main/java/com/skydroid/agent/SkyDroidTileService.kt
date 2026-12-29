package com.skydroid.agent

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile (inspired by fundotinc/joyride's StartTile).
 * Lets you start or stop SkyDroid directly over ANY app or game without leaving it.
 */
class SkyDroidTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val svc = SkyDroidAccessibilityService.instance
        if (svc == null) {
            qsTile?.apply {
                state = Tile.STATE_INACTIVE
                subtitle = "Enable Accessibility"
                updateTile()
            }
            return
        }
        if (svc.isAgentRunning()) {
            svc.stopAgent("Stopped from tile")
        } else if (svc.isOverlayShowing()) {
            svc.hideOverlay()
        } else {
            // Stay right inside the current app (do NOT go home) and expand quick command bar.
            svc.showOverlay(startExpanded = true)
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val svc = SkyDroidAccessibilityService.instance
        val active = svc != null && (svc.isAgentRunning() || svc.isOverlayShowing())
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = when {
            svc == null -> "Setup needed"
            svc.isAgentRunning() -> "Running"
            svc.isOverlayShowing() -> "Bar active"
            else -> "Ready"
        }
        tile.updateTile()
    }
}
