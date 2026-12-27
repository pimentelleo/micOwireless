package dev.micowireless.micowireless_mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairedComputerStoreTest {

    private val homePc = PairedComputer(
        hostId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        name = "PC-Casa",
        lastKnownIp = "192.168.1.10",
        port = 49000,
        pairCode = "HOME1234",
        secureMode = true,
    )

    private val workPc = PairedComputer(
        hostId = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
        name = """Notebook "Trabalho" \01""",
        lastKnownIp = "10.0.0.20",
        port = 49000,
        pairCode = "WORK5678",
        secureMode = false,
    )

    private val studioPc = PairedComputer(
        hostId = "cccccccccccccccccccccccccccccccc",
        name = "Studio-PC",
        lastKnownIp = "192.168.42.5",
        port = 49050,
        pairCode = "STUD9999",
        secureMode = true,
    )

    private fun online(pc: PairedComputer, ip: String) = DesktopDiscovery.DiscoveredDesktop(
        hostId = pc.hostId,
        name = pc.name,
        ip = ip,
        port = pc.port,
        secureRequired = pc.secureMode,
    )

    @Test
    fun encodeAndDecodeList_roundtripsSpecialCharsAndDeduplicates() {
        val encoded = PairedComputerStore.encodeList(listOf(homePc, workPc, homePc.copy(lastKnownIp = "192.168.1.99")))
        val decoded = PairedComputerStore.decodeList(encoded)
        assertEquals(2, decoded.size)
        assertEquals(homePc.hostId, decoded[0].hostId)
        assertEquals("192.168.1.99", decoded[0].lastKnownIp)
        assertEquals(workPc, decoded[1])

        assertTrue(PairedComputerStore.decodeList("").isEmpty())
        assertTrue(PairedComputerStore.decodeList("not json").isEmpty())
    }

    @Test
    fun resolveTarget_connectsToSingleOnlineOrPreferredAndRefusesAmbiguous() {
        // 0 paired computers
        assertEquals(
            TargetResolution.NoPairedComputers,
            PairedComputerStore.resolveTarget(emptyList(), emptyMap(), ""),
        )

        val paired = listOf(homePc, workPc, studioPc)

        // 0 online
        assertEquals(
            TargetResolution.NoneOnline,
            PairedComputerStore.resolveTarget(paired, emptyMap(), homePc.hostId),
        )

        // 1 online (no preferred set) -> connects automatically to the online one with its live IP
        val oneOnline = PairedComputerStore.resolveTarget(
            paired = paired,
            onlineByHostId = mapOf(workPc.hostId to online(workPc, "192.168.42.129")),
            preferredHostId = "",
        )
        assertEquals(TargetResolution.Resolved(workPc, "192.168.42.129"), oneOnline)

        // 2 online and NO preferred -> refuses to connect
        val twoOnlineMap = mapOf(
            homePc.hostId to online(homePc, "192.168.1.50"),
            workPc.hostId to online(workPc, "192.168.1.60"),
        )
        val ambiguous = PairedComputerStore.resolveTarget(
            paired = paired,
            onlineByHostId = twoOnlineMap,
            preferredHostId = "",
        )
        assertTrue(ambiguous is TargetResolution.MultipleOnlineNoPreferred)
        assertEquals(2, (ambiguous as TargetResolution.MultipleOnlineNoPreferred).online.size)

        // 2 online WITH preferred pointing to offline 3rd PC -> still refuses to connect
        val offlinePreferred = PairedComputerStore.resolveTarget(
            paired = paired,
            onlineByHostId = twoOnlineMap,
            preferredHostId = studioPc.hostId,
        )
        assertTrue(offlinePreferred is TargetResolution.MultipleOnlineNoPreferred)

        // 2 online WITH preferred matching one of them -> connects to preferred
        val withPreferred = PairedComputerStore.resolveTarget(
            paired = paired,
            onlineByHostId = twoOnlineMap,
            preferredHostId = homePc.hostId,
        )
        assertEquals(TargetResolution.Resolved(homePc, "192.168.1.50"), withPreferred)

        // 2 online with explicit selection -> connects to explicit PC
        val explicit = PairedComputerStore.resolveTarget(
            paired = paired,
            onlineByHostId = twoOnlineMap,
            preferredHostId = homePc.hostId,
            explicitHostId = workPc.hostId,
        )
        assertEquals(TargetResolution.Resolved(workPc, "192.168.1.60"), explicit)
    }
}
