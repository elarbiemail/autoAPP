package com.elarbi.omnilive

import org.junit.Assert.assertEquals
import org.junit.Test

class ObsAuthTest {
    @Test
    fun authMatchesProtocolExample() {
        // Exemple officiel de la documentation du protocole obs-websocket v5
        assertEquals(
            "1Ct943GAT+6YQUUX47Ia/ncufilbe6+oD6lY+5kaCu4=",
            ObsClient.authString(
                "supersecretpassword",
                "lM1GncleQOaCu9lT1yeUZhFYnqhsLLP1G5lAGo3ixaI=",
                "+IxH4CnCiqpX1rM9scsNynZzbOe4KhDeYcTNS3PDaeY="
            )
        )
    }
}
