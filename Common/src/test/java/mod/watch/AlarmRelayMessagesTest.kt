package mod.watch

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.watch.AlarmRelayMessages
import tk.glucodata.mod.watch.AlarmRelayMessages.Act
import tk.glucodata.mod.watch.AlarmRelayMessages.Alarm
import tk.glucodata.mod.watch.AlarmRelayMessages.Ask
import tk.glucodata.mod.watch.AlarmRelayMessages.End
import tk.glucodata.mod.watch.AlarmRelayMessages.Got
import tk.glucodata.mod.watch.AlarmRelayMessages.None
import tk.glucodata.mod.watch.ModWatchMessages
import tk.glucodata.mod.watch.ModWatchMessages.Forecast
import tk.glucodata.mod.watch.ModWatchMessages.ForecastPoint
import tk.glucodata.mod.watch.ModWatchMessages.PumpIob
import tk.glucodata.mod.watch.ModWatchMessages.Tick

/**
 * JugglucoNGmod, alarms together (build 43): the byte format of `/mod/alarm...` and the mark "the phone decides about
 * the alarms" in a tick and a forecast (runs in both test tasks). Made-up values.
 */
class AlarmRelayMessagesTest {

    private val at = 1_800_000_000_000L

    private fun alarm(
        kind: Int = AlertType.LOW.id, test: Boolean = false, custom: Boolean = false, quiet: Boolean = false,
        snooze: Int = 25, rate: Float = -2.5f, value: String = "3,4", text: String = "Low 3,4",
    ) = Alarm(kind, at, at + 5_000L, at + 6_000L, test, custom, quiet, snooze, rate, value, text)

    private fun ByteArray.version(v: Int) = copyOf().also { it[0] = v.toByte() }

    // ------------------------------------------------------------------ the alarm messages

    @Test
    fun thePathsAreOursAndDifferent() {
        val paths = listOf(AlarmRelayMessages.PATH_ALARM, AlarmRelayMessages.PATH_GOT, AlarmRelayMessages.PATH_ASK,
            AlarmRelayMessages.PATH_ACT)
        assertEquals(paths.size, paths.toSet().size)
        paths.forEach { assertTrue(it, it.startsWith(ModWatchMessages.PATH_PREFIX)) }
    }

    @Test
    fun anAlarmOfEveryKindRoundTrips() {
        for (type in AlertType.settingsEntries) {
            val m = alarm(kind = type.id)
            assertEquals(type.name, m, AlarmRelayMessages.decode(AlarmRelayMessages.encode(m)))
        }
    }

    @Test
    fun everyCombinationOfTheFlagsRoundTrips() {
        for (bits in 0..7) {
            val m = alarm(test = bits and 1 != 0, custom = bits and 2 != 0, quiet = bits and 4 != 0)
            val back = AlarmRelayMessages.decode(AlarmRelayMessages.encode(m)) as Alarm
            assertEquals("flags $bits", m, back)
            assertEquals("flags $bits", bits and 3 == 0, back.ordinary)
        }
    }

    @Test
    fun anEndAndNoAlarmRoundTrip() {
        for (type in AlertType.settingsEntries) {
            for (m in listOf(End(type.id, at), None(type.id, at))) {
                assertEquals(m, AlarmRelayMessages.decode(AlarmRelayMessages.encode(m)))
            }
        }
    }

    @Test
    fun theWatchsMessagesRoundTrip() {
        for (got in listOf(Got(AlarmRelayMessages.WHAT_ALARM, at, at + 1), Got(AlarmRelayMessages.WHAT_END, at, 0L))) {
            assertEquals(got, AlarmRelayMessages.decodeGot(AlarmRelayMessages.encodeGot(got)))
        }
        for (type in AlertType.settingsEntries) {
            assertEquals(Ask(type.id), AlarmRelayMessages.decodeAsk(AlarmRelayMessages.encodeAsk(Ask(type.id))))
        }
        for (act in listOf(Act(at, AlarmRelayMessages.ACTION_SNOOZE, 25), Act(at, AlarmRelayMessages.ACTION_DISMISS, 1),
            Act(at, AlarmRelayMessages.ACTION_SNOOZE, AlarmRelayMessages.MAX_SNOOZE_MINUTES))) {
            assertEquals(act, AlarmRelayMessages.decodeAct(AlarmRelayMessages.encodeAct(act)))
        }
    }

    @Test
    fun aCutMessageIsNull() {
        for (m in listOf(alarm(), End(AlertType.LOW.id, at), None(AlertType.LOW.id, at))) {
            val good = AlarmRelayMessages.encode(m)
            assertNotNull(AlarmRelayMessages.decode(good))
            for (n in 0 until good.size) assertNull("$n bytes of $m", AlarmRelayMessages.decode(good.copyOf(n)))
        }
        val got = AlarmRelayMessages.encodeGot(Got(AlarmRelayMessages.WHAT_ALARM, at, at))
        for (n in 0 until got.size) assertNull("got $n", AlarmRelayMessages.decodeGot(got.copyOf(n)))
        val ask = AlarmRelayMessages.encodeAsk(Ask(AlertType.LOW.id))
        for (n in 0 until ask.size) assertNull("ask $n", AlarmRelayMessages.decodeAsk(ask.copyOf(n)))
        val act = AlarmRelayMessages.encodeAct(Act(at, AlarmRelayMessages.ACTION_SNOOZE, 15))
        for (n in 0 until act.size) assertNull("act $n", AlarmRelayMessages.decodeAct(act.copyOf(n)))
        assertNull(AlarmRelayMessages.decode(null))
        assertNull(AlarmRelayMessages.decodeGot(null))
        assertNull(AlarmRelayMessages.decodeAsk(null))
        assertNull(AlarmRelayMessages.decodeAct(null))
    }

    @Test
    fun anotherVersionIsNull() {
        for (v in listOf(0, ModWatchMessages.VERSION + 1, 255)) {
            assertNull(AlarmRelayMessages.decode(AlarmRelayMessages.encode(alarm()).version(v)))
            assertNull(AlarmRelayMessages.decode(AlarmRelayMessages.encode(End(0, at)).version(v)))
            assertNull(AlarmRelayMessages.decodeGot(AlarmRelayMessages.encodeGot(Got(1, at, at)).version(v)))
            assertNull(AlarmRelayMessages.decodeAsk(AlarmRelayMessages.encodeAsk(Ask(0)).version(v)))
            assertNull(AlarmRelayMessages.decodeAct(AlarmRelayMessages.encodeAct(Act(at, 1, 15)).version(v)))
        }
    }

    @Test
    fun anUnknownKindIsNull() {
        for (kind in listOf(-1, AlertType.AVAILABLE.id, AlertType.AMOUNT.id, 15, 1000)) {
            assertNull("$kind", AlarmRelayMessages.decode(AlarmRelayMessages.encode(alarm(kind = kind))))
            assertNull("$kind", AlarmRelayMessages.decode(AlarmRelayMessages.encode(End(kind, at))))
            assertNull("$kind", AlarmRelayMessages.decode(AlarmRelayMessages.encode(None(kind, at))))
            assertNull("$kind", AlarmRelayMessages.decodeAsk(AlarmRelayMessages.encodeAsk(Ask(kind))))
        }
    }

    @Test
    fun anUnknownPartIsNull() {
        val bytes = AlarmRelayMessages.encode(alarm())
        for (what in listOf(0, 4, 255)) assertNull(AlarmRelayMessages.decode(bytes.copyOf().also { it[1] = what.toByte() }))
        for (what in listOf(0, AlarmRelayMessages.WHAT_NONE, 9)) {
            assertNull(AlarmRelayMessages.decodeGot(AlarmRelayMessages.encodeGot(Got(what, at, at))))
        }
        for (action in listOf(0, 3)) {
            assertNull(AlarmRelayMessages.decodeAct(AlarmRelayMessages.encodeAct(Act(at, action, 15))))
        }
    }

    @Test
    fun aNumberOrATimeThatCannotBeIsNull() {
        val good = alarm()
        for (bad in listOf(good.copy(id = 0L), good.copy(id = -1L), good.copy(ringAtMs = 0L), good.copy(sentAtMs = -5L),
            End(AlertType.LOW.id, 0L))) {
            assertNull("$bad", AlarmRelayMessages.decode(AlarmRelayMessages.encode(bad)))
        }
        assertNull(AlarmRelayMessages.decodeGot(AlarmRelayMessages.encodeGot(Got(1, 0L, at))))
        assertNull(AlarmRelayMessages.decodeAct(AlarmRelayMessages.encodeAct(Act(0L, 1, 15))))
    }

    @Test
    fun aLongerTailIsIgnored() {
        val tail = ByteArray(30) { 0x41 }
        for (m in listOf(alarm(), End(AlertType.LOW.id, at), None(AlertType.LOW.id, at))) {
            assertEquals(m, AlarmRelayMessages.decode(AlarmRelayMessages.encode(m) + tail))
        }
        val got = Got(AlarmRelayMessages.WHAT_END, at, 0L)
        assertEquals(got, AlarmRelayMessages.decodeGot(AlarmRelayMessages.encodeGot(got) + tail))
        assertEquals(Ask(5), AlarmRelayMessages.decodeAsk(AlarmRelayMessages.encodeAsk(Ask(5)) + tail))
        val act = Act(at, AlarmRelayMessages.ACTION_DISMISS, 15)
        assertEquals(act, AlarmRelayMessages.decodeAct(AlarmRelayMessages.encodeAct(act) + tail))
    }

    @Test
    fun aTextInCyrillicRoundTripsAndALongOneIsCut() {
        val text = "Низкий сахар: 3,4 ммоль/л ↘"
        val m = alarm(value = "3,4 ↘", text = text)
        assertEquals(m, AlarmRelayMessages.decode(AlarmRelayMessages.encode(m)))
        val long = "ж".repeat(AlarmRelayMessages.MAX_TEXT + 50)
        val back = AlarmRelayMessages.decode(AlarmRelayMessages.encode(alarm(value = long, text = long))) as Alarm
        assertEquals("ж".repeat(AlarmRelayMessages.MAX_TEXT), back.value)
        assertEquals("ж".repeat(AlarmRelayMessages.MAX_TEXT), back.text)
        val empty = alarm(value = "", text = "")
        assertEquals(empty, AlarmRelayMessages.decode(AlarmRelayMessages.encode(empty)))
    }

    @Test
    fun aTextLengthBeyondTheMessageIsNull() {
        val bytes = AlarmRelayMessages.encode(alarm(value = "", text = ""))
        // the value's length (two bytes) is four bytes before the end: "", ""
        for (length in listOf(1, 120, 0x7fff, 0xffff)) {
            val bad = bytes.copyOf()
            bad[bytes.size - 4] = (length shr 8).toByte()
            bad[bytes.size - 3] = length.toByte()
            assertNull("$length", AlarmRelayMessages.decode(bad))
        }
    }

    @Test
    fun aRateThatIsNoneStaysNoneAndTheSnoozeStaysInRange() {
        for (rate in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val back = AlarmRelayMessages.decode(AlarmRelayMessages.encode(alarm(rate = rate))) as Alarm
            assertTrue(back.rate.isNaN())
        }
        fun minutes(snooze: Int) = (AlarmRelayMessages.decode(AlarmRelayMessages.encode(alarm(snooze = snooze))) as Alarm).snoozeMinutes
        assertEquals(1, minutes(0))
        assertEquals(1, minutes(-7))
        assertEquals(AlarmRelayMessages.MAX_SNOOZE_MINUTES, minutes(1_000_000))
        // a peer that wrote nonsense: the usual snooze
        val bytes = AlarmRelayMessages.encodeAct(Act(at, 1, 15)).also { it[it.size - 1] = 0; it[it.size - 2] = 0 }
        assertEquals(AlarmRelayMessages.DEFAULT_SNOOZE_MINUTES, AlarmRelayMessages.decodeAct(bytes)!!.snoozeMinutes)
    }

    // ------------------------------------------------------------------ the mark "the phone decides"

    private val iob = PumpIob(23, 45)

    private fun tick(iob: PumpIob? = null, leads: Boolean = false) =
        Tick(57, true, at, ModWatchMessages.REASON_CYCLE, iob, leads)

    private fun forecast(iob: PumpIob? = null, leads: Boolean = false) = Forecast(
        ModWatchMessages.FORECAST_ON, at, true, ModWatchMessages.LANE_AUTO,
        (0 until 5).map { ForecastPoint(at + it * 300_000L, 6f + it) }, iob, leads,
    )

    private fun off(iob: PumpIob? = null, leads: Boolean = false) =
        Forecast(ModWatchMessages.FORECAST_OFF, at, true, ModWatchMessages.LANE_AUTO, emptyList(), iob, leads)

    @Test
    fun theMarkRoundTripsWithAndWithoutTheActiveInsulin() {
        for (active in listOf(null, iob)) {
            for (leads in listOf(false, true)) {
                assertEquals(tick(active, leads), ModWatchMessages.decodeTick(ModWatchMessages.encodeTick(tick(active, leads))))
                for (f in listOf(forecast(active, leads), off(active, leads))) {
                    assertEquals(f, ModWatchMessages.decodeForecast(ModWatchMessages.encodeForecast(f)))
                }
            }
        }
    }

    @Test
    fun withoutTheMarkTheBytesAreAsBeforeIt() {
        // the wire of build 42, by hand
        val head = byteArrayOf(1, 57, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1).also {
            java.nio.ByteBuffer.wrap(it).putLong(3, at)
        }
        assertArrayEquals(head, ModWatchMessages.encodeTick(tick()))
        assertArrayEquals(head + byteArrayOf(0x49, 0, 0, 0, 23, 0, 0, 0, 45), ModWatchMessages.encodeTick(tick(iob)))
        assertEquals(1 + 21 + 5 * 8, ModWatchMessages.encodeForecast(forecast()).size)
        assertEquals(1 + 21 + 5 * 8 + 9, ModWatchMessages.encodeForecast(forecast(iob)).size)
        assertEquals(1 + 21, ModWatchMessages.encodeForecast(off()).size)
    }

    @Test
    fun theMarkIsOneByteAtTheEndSoAnOlderWatchReadsTheSameTick() {
        for (active in listOf(null, iob)) {
            val plain = ModWatchMessages.encodeTick(tick(active))
            assertArrayEquals(plain + byteArrayOf(0x41), ModWatchMessages.encodeTick(tick(active, leads = true)))
            for (make in listOf(::forecast, ::off)) {
                val line = ModWatchMessages.encodeForecast(make(active, false))
                assertArrayEquals(line + byteArrayOf(0x41), ModWatchMessages.encodeForecast(make(active, true)))
            }
        }
        // the older reader: the active insulin only behind its own mark and with all its bytes - 'A' alone is neither
        val noIob = ModWatchMessages.encodeTick(tick(leads = true))
        assertEquals(1, noIob.size - 12)
        assertFalse(noIob[12].toInt() == ModWatchMessages.IOB_FIELD)
    }

    @Test
    fun aMessageOfAnOlderPhoneHasNoMark() {
        assertFalse(ModWatchMessages.decodeTick(ModWatchMessages.encodeTick(tick()))!!.leads)
        assertFalse(ModWatchMessages.decodeTick(ModWatchMessages.encodeTick(tick(iob)))!!.leads)
        assertFalse(ModWatchMessages.decodeForecast(ModWatchMessages.encodeForecast(forecast(iob)))!!.leads)
        // other bytes after the known fields are no mark; nor is an active insulin cut short
        for (tail in listOf(byteArrayOf(0x11), byteArrayOf(0x49), byteArrayOf(0x49, 0, 0, 0x41), byteArrayOf(0x11, 0x41))) {
            val back = ModWatchMessages.decodeTick(ModWatchMessages.encodeTick(tick()) + tail)!!
            assertFalse(tail.contentToString(), back.leads)
            assertNull(back.iob)
        }
    }

    @Test
    fun aTailAfterTheMarkIsIgnored() {
        for (active in listOf(null, iob)) {
            val t = tick(active, leads = true)
            assertEquals(t, ModWatchMessages.decodeTick(ModWatchMessages.encodeTick(t) + ByteArray(20) { 0x11 }))
            val f = forecast(active, leads = true)
            assertEquals(f, ModWatchMessages.decodeForecast(ModWatchMessages.encodeForecast(f) + ByteArray(20) { 0x49 }))
        }
    }
}
