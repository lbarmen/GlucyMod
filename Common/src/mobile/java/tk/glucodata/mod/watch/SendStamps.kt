package tk.glucodata.mod.watch

/**
 * JugglucoNGmod, watch block: send times of the phone's alarm messages ([AlarmRelay]) - the phone clock, but never at or
 * below the last one given in this process: the watch goes by the newer message, and a clock set back a few minutes
 * would otherwise have it drop everything the phone says for those minutes (critic finding M1 of part 7d).
 */
class SendStamps {

    private var last = Long.MIN_VALUE

    /** A stamp for [nowMs]: [nowMs], or one more than the last stamp when that is not below. */
    @Synchronized
    fun next(nowMs: Long): Long {
        last = if (last == Long.MIN_VALUE || nowMs > last) nowMs else last + 1
        return last
    }
}
