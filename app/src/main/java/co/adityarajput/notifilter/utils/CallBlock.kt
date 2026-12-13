package co.adityarajput.notifilter.utils

import android.content.Context
import android.content.SharedPreferences
import android.telephony.TelephonyManager
import androidx.core.content.edit
import java.util.Locale

/**
 * NotiFilter SMS: call blocking by number prefix (used by [co.adityarajput.notifilter.services.CallBlocker]).
 * Settings live in their own small SharedPreferences file, which Android caches in memory,
 * so the screening service reads them instantly without any polling or background work.
 */
object CallBlock {
    private const val FILE = "call_block"
    private const val ENABLED = "enabled"
    private const val PREFIXES = "prefixes"
    private const val BLOCKED_COUNT = "blocked_count"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isEnabled(context: Context) = prefs(context).getBoolean(ENABLED, false)
    fun setEnabled(context: Context, value: Boolean) = prefs(context).edit { putBoolean(ENABLED, value) }

    fun prefixes(context: Context): List<String> =
        prefs(context).getString(PREFIXES, null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()

    fun setPrefixes(context: Context, list: List<String>) =
        prefs(context).edit { putString(PREFIXES, list.joinToString("\n")) }

    fun blockedCount(context: Context) = prefs(context).getInt(BLOCKED_COUNT, 0)
    fun incrementBlocked(context: Context) =
        prefs(context).run { edit { putInt(BLOCKED_COUNT, getInt(BLOCKED_COUNT, 0) + 1) } }

    /** Keeps digits and a leading '+'; drops spaces, dashes, parentheses and anything else. */
    fun normalize(raw: String): String {
        val digits = raw.filter { it in '0'..'9' }
        return if (raw.trimStart().startsWith('+')) "+$digits" else digits
    }

    /** A valid prefix is '+' followed by at least one digit, or at least one digit. */
    fun isValidPrefix(p: String) = p.isNotEmpty() && p != "+"

    /**
     * True if [number] starts with any of [prefixes], also comparing the national form (0...)
     * of a home-country international number and vice versa, using [homeCode] (e.g. "98").
     */
    fun matches(number: String, prefixes: List<String>, homeCode: String?): Boolean {
        var n = normalize(number)
        // INFO: Treat the 00 international dialing prefix like '+'
        if (n.startsWith("00")) n = "+" + n.substring(2)
        if (n.isEmpty() || n == "+" || prefixes.isEmpty()) return false
        val forms = ArrayList<String>(3)
        forms.add(n)
        if (homeCode != null) {
            val intl = "+$homeCode"
            if (n.startsWith(intl)) {
                val rest = n.substring(intl.length)
                forms.add("0$rest")
                // INFO: Countries like Italy keep their leading 0 after the country code
                if (rest.startsWith('0')) forms.add(rest)
            } else if (n.startsWith('0') && !n.startsWith("00")) {
                forms.add(intl + n.substring(1))
            }
        }
        return prefixes.any { p -> forms.any { it.startsWith(p) } }
    }

    /** Country calling code of the SIM (or network, or locale) country, without '+'. */
    fun homeCallingCode(context: Context): String? {
        val tm = context.getSystemService(TelephonyManager::class.java)
        val iso = listOfNotNull(tm?.simCountryIso, tm?.networkCountryIso, Locale.getDefault().country)
            .firstOrNull { it.length == 2 }?.uppercase(Locale.ROOT) ?: return null
        val i = CODES.indexOf(iso)
        if (i < 0) return null
        var end = i + 2
        while (end < CODES.length && CODES[end].isDigit()) end++
        return CODES.substring(i + 2, end).ifEmpty { null }
    }

    // INFO: ISO 3166 region + country calling code, concatenated (generated from libphonenumber metadata)
    private const val CODES =
        "AC247AD376AE971AF93AG1AI1AL355AM374AO244AR54AS1AT43AU61AW297AX358AZ994BA387BB1BD880BE32BF226BG359BH973BI257BJ229BL590BM1BN673BO591BQ599BR55BS1BT975BW267BY375BZ501CA1CC61CD243CF236CG242CH41CI225CK682CL56CM237CN86CO57CR506CU53CV238CW599CX61CY357CZ420DE49DJ253DK45DM1DO1DZ213EC593EE372EG20EH212ER291ES34ET251FI358FJ679FK500FM691FO298FR33GA241GB44GD1GE995GF594GG44GH233GI350GL299GM220GN224GP590GQ240GR30GT502GU1GW245GY592HK852HN504HR385HT509HU36ID62IE353IL972IM44IN91IO246IQ964IR98IS354IT39JE44JM1JO962JP81KE254KG996KH855KI686KM269KN1KP850KR82KW965KY1KZ7LA856LB961LC1LI423LK94LR231LS266LT370LU352LV371LY218MA212MC377MD373ME382MF590MG261MH692MK389ML223MM95MN976MO853MP1MQ596MR222MS1MT356MU230MV960MW265MX52MY60MZ258NA264NC687NE227NF672NG234NI505NL31NO47NP977NR674NU683NZ64OM968PA507PE51PF689PG675PH63PK92PL48PM508PR1PS970PT351PW680PY595QA974RE262RO40RS381RU7RW250SA966SB677SC248SD249SE46SG65SH290SI386SJ47SK421SL232SM378SN221SO252SR597SS211ST239SV503SX1SY963SZ268TA290TC1TD235TG228TH66TJ992TK690TL670TM993TN216TO676TR90TT1TV688TW886TZ255UA380UG256US1UY598UZ998VA39VC1VE58VG1VI1VN84VU678WF681WS685XK383YE967YT262ZA27ZM260ZW263"
}
