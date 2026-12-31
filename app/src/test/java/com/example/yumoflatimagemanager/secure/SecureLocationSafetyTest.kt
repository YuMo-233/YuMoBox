package com.example.yumoflatimagemanager.secure

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SecureLocationSafetyTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun mediaExtensionCannotMakeDirectoryEligible() {
        val child = temporary.newFolder("sub.jpg")
        val nested = File(child, "1.jpg").apply { writeText("child") }
        assertFalse(DirectMedia.eligible(child))
        assertFalse(DirectMedia.eligible(temporary.newFile(".pending.jpg")))
        assertFalse(DirectMedia.eligible(temporary.newFile("invoice.pdf")))
        assertTrue(DirectMedia.eligible(temporary.newFile("Photo.HEIC")))
        assertTrue(DirectMedia.eligible(temporary.newFile("movie.MP4")))
        assertEquals("child", nested.readText())
    }

    @Test fun publicHiddenPairDoesNotProveOwnership() {
        val location = SecureLocations.Location(temporary.newFolder("A"), temporary.newFolder(".A"), "our-key")
        location.nomedia.createNewFile()
        File(location.hidden, ".ym-another-key").createNewFile()
        val other = File(location.hidden, "external.jpg").apply { writeText("foreign") }
        assertFalse(location.ready())
        location.marker.createNewFile()
        assertTrue(location.ready())
        assertEquals("foreign", other.readText())
    }
}
