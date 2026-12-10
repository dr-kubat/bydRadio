package kg.carradio

/** Страна (ISO-код) → часть света. */
object Continents {
    val ORDER = listOf(
        "AS" to "Азия",
        "EU" to "Европа",
        "AF" to "Африка",
        "NA" to "Северная и Центральная Америка",
        "SA" to "Южная Америка",
        "OC" to "Австралия и Океания",
        "XX" to "Другие"
    )

    private val CODES = mapOf(
        "AS" to "AF AM AZ BH BD BT BN KH CN CY GE HK IN ID IR IQ IL JP JO KZ KW KG LA LB MO MY MV MN MM NP KP OM PK PS PH QA SA SG KR LK SY TW TJ TH TL TR TM AE UZ VN YE",
        "EU" to "AX AL AD AT BY BE BA BG HR CZ DK EE FO FI FR DE GI GR GG HU IS IE IM IT JE XK LV LI LT LU MT MD MC ME NL MK NO PL PT RO RU SM RS SK SI ES SJ SE CH UA GB VA",
        "AF" to "DZ AO BJ BW BF BI CM CV CF TD KM CG CD CI DJ EG GQ ER SZ ET GA GM GH GN GW KE LS LR LY MG MW ML MR MU YT MA MZ NA NE NG RE RW SH ST SN SC SL SO ZA SS SD TZ TG TN UG EH ZM ZW",
        "NA" to "AI AG AW BS BB BZ BM BQ VG CA KY CR CU CW DM DO SV GL GD GP GT HT HN JM MQ MX MS NI PA PR BL KN LC MF PM VC SX TT TC US VI",
        "SA" to "AR BO BR CL CO EC FK GF GY PY PE SR UY VE",
        "OC" to "AS AU CK FJ PF GU KI MH FM NR NC NZ NU NF MP PW PG PN WS SB TK TO TV UM VU WF"
    )

    private val BY_CODE: Map<String, String> =
        CODES.flatMap { (cont, list) -> list.split(" ").map { it to cont } }.toMap()

    fun of(code: String): String = BY_CODE[code.uppercase()] ?: "XX"
}
