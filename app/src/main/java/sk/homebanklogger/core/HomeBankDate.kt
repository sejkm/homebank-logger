package sk.homebanklogger.core

import java.time.LocalDate

object HomeBankDate {
    private const val JULIAN_AT_UNIX_EPOCH = 719_163

    fun toJulianDay(date: LocalDate): Int =
        (date.toEpochDay() + JULIAN_AT_UNIX_EPOCH).toInt()

    fun fromJulianDay(julian: Int): LocalDate =
        LocalDate.ofEpochDay((julian - JULIAN_AT_UNIX_EPOCH).toLong())
}

object HomeBankBalances {
    fun isBalanceable(txn: Transaction): Boolean {
        if (txn.flags and (HomeBankFlags.OF_ISIMPORT or HomeBankFlags.OF_ISPAST) != 0) return false
        if (txn.status == HomeBankFlags.TXN_STATUS_VOID) return false
        return true
    }
}
