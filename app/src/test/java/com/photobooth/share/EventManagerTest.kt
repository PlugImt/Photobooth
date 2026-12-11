package com.photobooth.share

import com.photobooth.domain.model.LayoutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class EventManagerTest {
    @Test
    fun onlyWhatChangedOnTheSiteIsDownloadedOrRemoved() {
        val local = listOf(
            LocalCollage(LayoutType.CUSTOM_1, "AAAAAA", 3), // unchanged
            LocalCollage(LayoutType.CUSTOM_2, "BBBBBB", 1), // edited on the site
            LocalCollage(LayoutType.CUSTOM_3, "CCCCCC", 2), // removed from the event on the site
            LocalCollage(LayoutType.CUSTOM_4, null, null), // a layout left without design
        )
        val remote = listOf(
            RemoteDesign("AAAAAA", "Gala", 3),
            RemoteDesign("BBBBBB", "Cocktail", 2),
            RemoteDesign("DDDDDD", "Nouveau", 1),
        )
        val plan = EventManager.planCollages(local, remote)
        assertEquals(listOf("DDDDDD"), plan.toAdd.map { it.code })
        assertEquals(listOf("BBBBBB"), plan.toUpdate.map { it.code })
        assertEquals(listOf(LayoutType.CUSTOM_3, LayoutType.CUSTOM_4), plan.toRemove)
        assertEquals(listOf(LayoutType.CUSTOM_1), plan.upToDate)
    }

    @Test
    fun anEventWithoutCollagesOnTheSiteLosesThemAll() {
        val plan = EventManager.planCollages(listOf(LocalCollage(LayoutType.CUSTOM_1, "AAAAAA", 1)), emptyList())
        assertEquals(listOf(LayoutType.CUSTOM_1), plan.toRemove)
        assertTrue(plan.toAdd.isEmpty() && plan.toUpdate.isEmpty())
    }

    @Test
    fun aCodeListedTwiceIsDownloadedOnce() {
        val plan = EventManager.planCollages(emptyList(), listOf(RemoteDesign("AAAAAA", "", 1), RemoteDesign("AAAAAA", "", 1)))
        assertEquals(1, plan.toAdd.size)
    }

    @Test
    fun summariesSayWhatChanged() {
        assertEquals("« Gala » est déjà à jour.", RefreshResult().summary("Gala"))
        assertFalse(RefreshResult().changed)
        assertEquals(
            "« Gala » : 2 collages ajoutés, 1 mis à jour, 1 retiré.",
            RefreshResult(added = 2, updated = 1, removed = 1).summary("Gala"),
        )
        assertEquals("« Gala » : réglages mis à jour.", RefreshResult(settingsChanged = true).summary("Gala"))
        assertTrue(RefreshResult(failed = listOf("Cocktail : boom")).summary("Gala").endsWith("Problème : Cocktail : boom"))
    }

    @Test
    fun pendingPrintsOrUploadsBlockDeletion() {
        val free = DeletionCheck("e", "Gala", pendingPrints = 0, uploading = false, guestFiles = 12, isActive = true)
        assertFalse(free.blocked)
        assertNull(free.blocker)
        val printing = free.copy(pendingPrints = 2)
        assertTrue(printing.blocked)
        assertTrue(printing.blocker!!.startsWith("2 impressions"))
        assertNotNull(free.copy(uploading = true).blocker)
    }

    @Test
    fun failuresAreExplainedToTheOperator() {
        assertEquals(EventManager.NO_NETWORK, EventManager.friendly(UnknownHostException("photobooth.transat.dev")).message)
        assertTrue(EventManager.friendly(ApiException(401, "HTTP 401")).message!!.contains("clé de la borne"))
        assertTrue(EventManager.friendly(ApiException(503, "HTTP 503")).message!!.contains("momentanément"))
        // Messages written for the operator pass through untouched.
        val own = IOException("Code introuvable")
        assertSame(own, EventManager.friendly(own))
        val state = IllegalStateException(EventManager.NOT_CONFIGURED)
        assertSame(state, EventManager.friendly(state))
    }

    @Test
    fun codesAreShownAsOnTheSite() {
        assertEquals("ABC DEF", EventManager.pretty("ABCDEF"))
    }
}
