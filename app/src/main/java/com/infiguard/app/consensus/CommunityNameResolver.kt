package com.infiguard.app.consensus

import kotlin.math.exp
import kotlin.math.ln

data class ContactTagVote(val label: String, val trustScore: Double, val updatedAtSec: Long)
data class SuggestedNameResult(val displayName: String, val confidenceVotes: Int)

object CommunityNameResolver {
    private const val MIN_CONSENSUS_VOTES = 3
    private const val HALF_LIFE_SEC = 90.0 * 86_400.0

    private val BLOCKED_RELATIONSHIP_AND_GENERIC = setOf(
        // English & Generic
        "mom", "mama", "mommy", "mummy", "mother", "dad", "daddy", "papa", "father",
        "bro", "brother", "sis", "sister", "wife", "wifey", "wifi", "waifu", "husband", "hubby", "hubbi", "spouse", "bae", "babu", "betu", "shona", "sona", "bivi", "bibi", "ghar",
        "son", "daughter", "uncle", "aunt", "aunty", "auntie", "cousin", "nephew", "niece",
        "grandma", "grandpa", "grandmother", "grandfather", "granny", "baby", "babe",
        "dear", "sweetheart", "darling", "love", "lover", "partner", "friend", "bestie",
        "boss", "home", "office", "work", "myself", "my number", "unknown", "caller",
        "test", "spam", "scam", "none", "null", "private", "family",

        // South Asian (Hindi, Urdu, Punjabi, Bengali, Marathi, Gujarati, Tamil, Telugu, Kannada, Malayalam)
        "maa", "mammi", "mami", "mamiji", "mama", "mamaji", "pappa", "abba", "abbu", "ammi", "amma",
        "appa", "anna", "akka", "dada", "dadaji", "dadi", "dadiji", "nana", "nanaji", "nani", "naniji",
        "chacha", "chachaji", "chachi", "chachiji", "kaka", "kaki", "mausa", "mausaji", "mausi", "mausiji",
        "bua", "buaji", "fufa", "fufaji", "fufi", "tau", "tauji", "tai", "taiji", "bhaiya", "bhai", "bhabhi",
        "didi", "behen", "behna", "beta", "beti", "jiju", "jija", "jijaji", "saala", "saali",
        "bhatija", "bhatiji", "bhanja", "bhanji", "pati", "patni", "biwi", "sasur", "saas",
        "nanad", "devar", "jeth", "jethani", "baba", "pita", "pitaji", "mata", "mataji",
        "jaan", "jaanu", "aai", "baba", "ba", "bapu", "mota", "moti", "thatha", "paati", "ammamma", "nanamma",
        "मम्मी", "पापा", "माँ", "माता", "माताजी", "पिता", "पिताजी", "दादा", "दादाजी", "दादी", "दादीजी",
        "नाना", "नानाजी", "नानी", "नानीजी", "मामा", "मामी", "चाचा", "चाची", "भाई", "भैया", "दीदी", "बहन",
        "अम्मा", "अब्बा", "बीवी", "पति", "पत्नी", "भाभी", "जीजा", "बुआ", "फूफा",
        "মা", "বাবা", "দাদা", "দিদি", "দাদু", "দিদা", "কাকা", "কাকি", "মামা", "মামি", "ভাই", "বোন",
        "అమ్మ", "నాన్న", "అక్క", "అన్న", "తాత", "అమ్మమ్మ", "நான்", "அம்மா", "அப்பா", "அண்ணா", "அக்கா", "தம்பி", "தங்கை", "தாத்தா", "பாட்டி",

        // Spanish, Portuguese, French, Italian, Romanian
        "mamá", "madre", "papá", "padre", "hermano", "hermana", "esposo", "esposa", "marido", "mujer",
        "hijo", "hija", "tío", "tía", "tio", "tia", "abuelo", "abuela", "primo", "prima", "sobrino", "sobrina",
        "mãe", "pai", "irmão", "irmã", "avô", "avó", "filho", "filha",
        "maman", "mère", "père", "frère", "frere", "sœur", "soeur", "mari", "femme", "fils", "fille",
        "oncle", "tante", "grand-mère", "grand-père", "mamie", "papi", "cousine",
        "mamma", "madre", "papà", "papa", "fratello", "sorella", "marito", "moglie", "figlio", "figlia",
        "zio", "zia", "nonno", "nonna", "cugino", "cugina", "amore",

        // German, Dutch, Nordic
        "mutter", "mutti", "vater", "vati", "bruder", "schwester", "ehemann", "ehefrau", "mann", "frau",
        "sohn", "tochter", "onkel", "tante", "oma", "opa", "großmutter", "großvater",
        "moeder", "vader", "broer", "zus", "echtgenoot", "echtgenote", "oom",
        "mamma", "pappa", "mor", "far", "bror", "syster", "søster", "farmor", "farfar", "mormor", "morfar",

        // Russian, Ukrainian, Polish (Cyrillic & Latin)
        "мама", "мать", "папа", "отец", "брат", "сестра", "муж", "жена", "сын", "дочь",
        "дядя", "тётя", "тетя", "бабушка", "дедушка", "дед", "баба", "семья", "дом", "офис",
        "mama", "tata", "ojciec", "matka", "brat", "siostra", "mąż", "żona", "babcia", "dziadek",

        // Arabic, Persian, Turkish
        "أمي", "امي", "أبي", "ابي", "ماما", "بابا", "أخي", "اخي", "أختي", "اختي",
        "زوجي", "زوجتي", "ابني", "بنتي", "عمي", "خالي", "خالتي", "جدي", "جدتي", "حبيبي", "حبيبتي",
        "مادر", "پدر", "برادر", "خواهر", "همسر", "شوهر", "عمو", "خاله", "دایی", "پدربزرگ", "مادربزرگ",
        "anne", "annem", "baba", "babam", "kardeş", "abi", "abla", "eşim", "karım", "kocam",
        "oğlum", "kızım", "amca", "dayı", "teyze", "hala", "dede", "nine", "babaanne", "anneanne",

        // East & Southeast Asian (Chinese, Japanese, Korean, Indonesian/Malay, Vietnamese, Thai, Tagalog)
        "妈妈", "媽媽", "爸爸", "父亲", "母亲", "哥哥", "姐姐", "弟弟", "妹妹", "老公", "老婆",
        "儿子", "女儿", "爷爷", "奶奶", "外公", "外婆", "叔叔", "阿姨",
        "おかあさん", "お母さん", "おとうさん", "お父さん", "ママ", "パパ", "あに", "あね", "おにいちゃん", "おねえちゃん",
        "엄마", "어머니", "아빠", "아버지", "오빠", "형", "언니", "누나", "동생", "남편", "아내", "할머니", "할아버지",
        "ibu", "emak", "bapak", "ayah", "abang", "kakak", "adik", "suami", "istri", "nenek", "kakek", "paman", "bibi",
        "mẹ", "bố", "ba", "anh", "chị", "em", "chồng", "vợ", "ông", "bà",
        "แม่", "พ่อ", "พี่", "น้อง", "สามี", "ภรรยา", "ปู่", "ย่า", "ตา", "ยาย",
        "nanay", "tatay", "inay", "itay", "kuya", "ate", "asawa", "lolo", "lola", "tito", "tita",

        // African (Swahili, etc.)
        "mama", "baba", "kaka", "dada", "mke", "mume", "mtoto", "bibi", "babu", "mjomba", "shangazi"
    )

    private val NON_LETTER_OR_DIGIT_REGEX = Regex("[\\p{P}\\p{S}\\p{N}]")


    private val BLOCKED_PHONETIC_KEYS = setOf(
        "vifi", "vifu", "hubi", "mami", "mumi", "papa", "dadi", "dada",
        "nana", "nani", "bivi", "babi", "babu", "baba", "janu", "sona",
        "didi", "jiju", "jija", "kaka", "kaki", "chacha", "chachi",
        "mausa", "mausi", "bhaiya", "baya", "bhabhi", "fufa", "fufi",
        "husbnd", "brutr", "sistr", "mutr", "fatr", "grndma", "grndpa"
    )

    private fun phoneticKey(word: String): String {
        val w = word.lowercase()
            .replace("ph", "f")
            .replace("bh", "b")
            .replace("dh", "d")
            .replace("th", "t")
            .replace("kh", "k")
            .replace("sh", "s")
            .replace("ee", "i")
            .replace("ie", "i")
            .replace("ey", "i")
            .replace("oo", "u")
            .replace("w", "v")
            .replace("y", "i")
        val sb = StringBuilder(w.length)
        var prev = '\u0000'
        for (ch in w) {
            if (ch != prev) {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    fun cleanContactLabel(raw: String): String? {
        val cleaned = raw.replace(Regex("[\\p{Cntrl}✓✔☑]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(40)

        // Must have at least 4 alphabet letters in ANY Unicode script/language
        val letterCount = cleaned.count { it.isLetter() }
        if (letterCount < 4) return null

        // Reject phone-number-like or digit-heavy strings across all Unicode numeral systems
        val digitCount = cleaned.count { it.isDigit() }
        if (digitCount > letterCount) return null

        // Check full normalized phrase and individual words against global relationship/generic blocklist
        val normalizedWhole = cleaned.replace(NON_LETTER_OR_DIGIT_REGEX, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase()
        if (normalizedWhole in BLOCKED_RELATIONSHIP_AND_GENERIC) return null

        val tokens = normalizedWhole.split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null
        if (tokens.any { it in BLOCKED_RELATIONSHIP_AND_GENERIC || phoneticKey(it) in BLOCKED_PHONETIC_KEYS }) return null

        return cleaned
    }

    fun resolveBestName(votes: List<ContactTagVote>, nowSec: Long, minVotes: Int = 1): SuggestedNameResult? {
        if (votes.size < minVotes) return null
        val lambda = ln(2.0) / HALF_LIFE_SEC
        val buckets = HashMap<String, MutableList<ContactTagVote>>()

        for (v in votes) {
            val clean = cleanContactLabel(v.label) ?: continue
            buckets.getOrPut(clean.lowercase()) { mutableListOf() }.add(v.copy(label = clean))
        }

        var bestLabel: String? = null
        var bestWeight = 0.0
        var bestCount = 0

        for ((_, group) in buckets) {
            if (group.size < minVotes) continue
            val weight = group.sumOf { vote ->
                val age = (nowSec - vote.updatedAtSec).coerceAtLeast(0L).toDouble()
                vote.trustScore.coerceIn(0.1, 1.0) * exp(-lambda * age)
            }
            if (weight > bestWeight) {
                bestWeight = weight
                bestCount = group.size
                bestLabel = group.groupingBy { it.label }.eachCount().maxByOrNull { it.value }?.key
            }
        }
        return bestLabel?.let { SuggestedNameResult(it, bestCount) }
    }
}
