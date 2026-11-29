package app.rekorder.conference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TlsTest {

    @Test
    fun fingerprintIsSha256HexAndStable() {
        val rc = Tls.generateRoomCert()
        assertEquals(64, rc.fingerprint.length)
        assertTrue(rc.fingerprint.all { it in "0123456789abcdef" })
        assertEquals(rc.fingerprint, Tls.fingerprint(rc.certificate))
    }

    @Test
    fun differentRoomsHaveDifferentFingerprints() {
        assertTrue(Tls.generateRoomCert().fingerprint != Tls.generateRoomCert().fingerprint)
    }
}
