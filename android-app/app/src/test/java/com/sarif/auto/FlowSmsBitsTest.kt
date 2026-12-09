package com.sarif.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

class FlowSmsBitsTest {
    private val inUsd = "Tix: EF261210.0018.99989189.Waxaad lacag dhan 0.25 Dollar oo u dhiganta 2,737.5 Shilling u sarriftay KHALID MOHAMED ABDULAHI  (654411977) . Hadhaagaaga waa : 0.25 Dollar. Tar: 10-12-2026 00:18 AM [eDahab Service-Dollar]"
    private val inShl = "Tix: EF261210.0018.99989189.Waxaad lacag dhan 2,737.5 Shilling oo u dhiganta 0.25 Dollar u sarriftay KHALID MOHAMED ABDULAHI  (654411977) . Hadhaagaaga waa : 1,944,128.53 Shilling. Tar: 10-12-2026 00:18 AM [eDahab Service-Shilling]"
    private val outUsd = "Tix: EE261210.0038.99947930.Waxaad lacag dhan 0.12 Dollar oo u dhiganta 1,314 Shilling u sarriftay KHAALID MAXAMED CABDILAHI CABDIRAXMAN  (659227275) . Hadhaagaaga waa : 0.07 Dollar. Tar: 10-12-2026 00:38 AM [eDahab Service-Dollar]"

    @Test
    fun readsDollarWalletOnly() {
        assertEquals(BigDecimal("0.25"), FlowSmsBits.dollarBalanceIn(inUsd))
        assertNull(FlowSmsBits.dollarBalanceIn(inShl))
        // Money taken out: wallet after (0.07) is below the amount (0.12).
        assertEquals(BigDecimal("0.07"), FlowSmsBits.dollarBalanceIn(outUsd))
    }

    @Test
    fun readsCounterparty() {
        assertEquals("654411977", FlowSmsBits.counterpartyIn(inUsd))
        assertEquals("659227275", FlowSmsBits.counterpartyIn(outUsd))
    }
}
