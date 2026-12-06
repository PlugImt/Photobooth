package com.photobooth.share

import com.photobooth.domain.model.DesignLayer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesignImporterTest {
    /** Shaped like the server's answer to GET /photobooth/booth/designs/:code. */
    private val answer = """
        {"code":"PWWXHQ","name":"Gala","revision":20,"photo_count":2,
         "document":{"version":1,"width":1800,"height":1200,"background":{"color":"#112233","asset":"3"},
          "layers":[
           {"id":"a","kind":"image","x":360,"y":330,"w":1080,"h":540,"rotation":0,"opacity":0.5,"asset":"2"},
           {"id":"b","kind":"photo","x":576,"y":384,"w":648,"h":432,"rotation":0,"opacity":1,"shot":1},
           {"id":"c","kind":"photo","x":900,"y":0,"w":900,"h":600,"rotation":48,"opacity":1,"shot":2},
           {"id":"d","kind":"text","x":360,"y":980,"w":1080,"h":165,"rotation":0,"opacity":1,"asset":"1",
            "text":{"content":"Gala","font":"Poppins","color":"#FFFFFF","size":110,"align":"center"}},
           {"id":"e","kind":"text","x":0,"y":0,"w":100,"h":40,"rotation":0,"opacity":1,
            "text":{"content":"pas encore dessiné","font":"Poppins","color":"#FFFFFF","size":20,"align":"center"}},
           {"id":"f","kind":"image","x":0,"y":0,"w":100,"h":100,"rotation":0,"opacity":1,"hidden":true,"asset":"2"},
           {"id":"g","kind":"photo","x":0,"y":600,"w":600,"h":400,"rotation":0,"opacity":1,"shot":1}
          ]},
         "assets":[{"id":"1","mime":"image/png","sha256":"s1"},{"id":"2","mime":"image/png","sha256":"s2"},
                   {"id":"3","mime":"image/jpeg","sha256":"s3"}]}
    """.trimIndent()

    @Test
    fun readsTheCollageAsTheBoothDrawsIt() {
        val downloads = mutableListOf<String>()
        val design = DesignImporter.parse(JSONObject(answer), "PWWXHQ") { id, sha, mime ->
            downloads += "$id:$sha:$mime"
            "/frames/$id"
        }
        // Each picture once, even when two layers draw it; the hidden layer and the undrawn text are left out.
        assertEquals(listOf("3:s3:image/jpeg", "2:s2:image/png", "1:s1:image/png"), downloads.sortedDescending())
        assertEquals("/frames/3", design.backgroundImagePath)
        assertEquals("#112233", design.backgroundColorHex)
        assertEquals(listOf("image", "photo", "photo", "image", "photo"), design.layers.map { it.kind })
        assertEquals(0.5f, design.layers[0].opacity)
        assertEquals("/frames/1", design.layers[3].imagePath)

        // One slot per photo layer, in order; the repeated shot points at the same photo.
        val slots = design.photoSlots()
        assertEquals(3, slots.size)
        assertEquals(listOf(0, 1, 0), slots.map { it.sourceIndex })
        assertEquals(0.5f, slots[1].x, 1e-6f)
        assertEquals(0.5f, slots[1].width, 1e-6f)
        assertEquals(48f, slots[1].rotation)
        assertEquals(1.5f, slots[1].aspectRatio, 1e-6f)
        assertEquals(design.files().toSet(), setOf("/frames/1", "/frames/2", "/frames/3"))
        assertEquals(DesignLayer.KIND_PHOTO, design.photoLayers.first().kind)
    }

    @Test
    fun codesAreReadAsTyped() {
        assertEquals("ABC234", DesignImporter.normalizeCode(" abc-234 "))
        assertNull(DesignImporter.normalizeCode("ABC10O")) // 0, 1 and O are never in a code
        assertNull(DesignImporter.normalizeCode("ABC23"))
    }
}
