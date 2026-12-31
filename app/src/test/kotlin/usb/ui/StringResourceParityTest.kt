package usb.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Safety net for the screen pass: every English strings file and its Russian counterpart
 * must expose exactly the same keys, and no file may declare a key twice — the later
 * declaration would silently win at build time.
 */
class StringResourceParityTest {
    private fun resource(relative: String): File {
        var dir: File? = File("").absoluteFile
        repeat(6) {
            val current = dir ?: return@repeat
            for (candidate in listOf(File(current, relative))) {
                if (candidate.isFile) return candidate
            }
            dir = current.parentFile
        }
        throw AssertionError("cannot locate $relative from ${File("").absolutePath}")
    }

    private fun stringFiles(relative: String): List<File> {
        val dir = resource(relative).parentFile
            ?: throw AssertionError("cannot locate directory for $relative")
        return dir.listFiles()
            ?.filter { it.isFile && (it.name == "strings.xml" || it.name.startsWith("strings_")) && it.extension == "xml" }
            ?.sortedBy { it.name }
            ?: throw AssertionError("cannot list strings files in $dir")
    }

    private fun keys(file: File): List<String> =
        Regex("<(?:string|plurals) name=\"([^\"]+)\"")
            .findAll(file.readText())
            .map { it.groupValues[1] }
            .toList()

    @Test
    fun englishAndRussianDeclareTheSameKeys() {
        val englishDir = stringFiles("app/src/main/res/values/strings.xml")
        val russianDir = stringFiles("app/src/main/res/values-ru/strings.xml")
        assertEquals(
            "strings file sets differ",
            englishDir.map { it.name },
            russianDir.map { it.name },
        )
        assertTrue(
            "no string keys parsed in values",
            englishDir.any { keys(it).isNotEmpty() },
        )
        englishDir.zip(russianDir).forEach { (english, russian) ->
            val englishKeys = keys(english)
            val russianKeys = keys(russian)
            assertEquals(
                "missing in ${russian.name}",
                emptySet<String>(),
                englishKeys.toSet() - russianKeys.toSet(),
            )
            assertEquals(
                "missing in ${english.name}",
                emptySet<String>(),
                russianKeys.toSet() - englishKeys.toSet(),
            )
        }
    }

    @Test
    fun noKeyIsDeclaredTwice() {
        stringFiles("app/src/main/res/values/strings.xml").forEach { file ->
            val keys = keys(file)
            assertEquals(
                "duplicate resource key in ${file.name}",
                keys.size,
                keys.toSet().size,
            )
        }
        stringFiles("app/src/main/res/values-ru/strings.xml").forEach { file ->
            val keys = keys(file)
            assertEquals(
                "duplicate resource key in values-ru/${file.name}",
                keys.size,
                keys.toSet().size,
            )
        }
    }

    @Test
    fun noKeyIsDeclaredTwiceAcrossFiles() {
        listOf(
            "app/src/main/res/values/strings.xml" to "values",
            "app/src/main/res/values-ru/strings.xml" to "values-ru",
        ).forEach { (anchor, locale) ->
            val seen = mutableMapOf<String, String>()
            stringFiles(anchor).forEach { file ->
                keys(file).forEach { key ->
                    val previous = seen.put(key, file.name)
                    assertEquals(
                        "duplicate $locale key \"$key\" in ${file.name}, already in $previous",
                        null,
                        previous,
                    )
                }
            }
        }
    }

    // Java Formatter specifier: %[argument$][flags][width][.precision]conversion, or literal %%.
    // The full token is compared, so flags/width/precision differences (e.g. %3$.1f) also fail.
    private val formatSpecifierPattern =
        Regex("%(\\d+\\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z%]")

    private fun formatSpecifiersIn(body: String): Set<String> =
        formatSpecifierPattern.findAll(body).map { it.value }.toSet()

    private fun formatSpecifiers(file: File): Map<String, Set<String>> {
        val text = file.readText()
        val result = mutableMapOf<String, Set<String>>()
        val pattern = Regex("<(?:string|plurals) name=\"([^\"]+)\"[^>]*>(.*?)</(?:string|plurals)>", RegexOption.DOT_MATCHES_ALL)
        pattern.findAll(text).forEach { match ->
            result[match.groupValues[1]] = formatSpecifiersIn(match.groupValues[2])
        }
        return result
    }

    @Test
    fun formatSpecifierPatternIncludesFlagsWidthAndPrecision() {
        assertEquals(
            setOf("%3\$.1f", "%%"),
            formatSpecifiersIn("%3\$.1f%%"),
        )
        assertEquals(
            setOf("%1\$-10s", "%05d", "%+d", "%d", "%2\$s"),
            formatSpecifiersIn("%1\$-10s %05d %+d %d %2\$s"),
        )
        assertEquals(emptySet<String>(), formatSpecifiersIn("no placeholders here"))
    }

    @Test
    fun englishAndRussianFormatSpecifiersMatchPerKey() {
        val englishDir = stringFiles("app/src/main/res/values/strings.xml")
        val russianDir = stringFiles("app/src/main/res/values-ru/strings.xml")
        englishDir.zip(russianDir).forEach { (english, russian) ->
            val englishSpecs = formatSpecifiers(english)
            val russianSpecs = formatSpecifiers(russian)
            englishSpecs.forEach { (key, specifiers) ->
                assertEquals(
                    "format specifiers differ for \"$key\" in ${english.name}/${russian.name}",
                    specifiers,
                    russianSpecs[key],
                )
            }
        }
    }

    private fun pluralsByKey(file: File): Map<String, Map<String, String>> {
        val result = mutableMapOf<String, Map<String, String>>()
        val pluralsPattern = Regex(
            "<plurals name=\"([^\"]+)\"[^>]*>(.*?)</plurals>",
            RegexOption.DOT_MATCHES_ALL,
        )
        val itemPattern = Regex(
            "<item quantity=\"([^\"]+)\"[^>]*>(.*?)</item>",
            RegexOption.DOT_MATCHES_ALL,
        )
        pluralsPattern.findAll(file.readText()).forEach { match ->
            result[match.groupValues[1]] = itemPattern.findAll(match.groupValues[2])
                .associate { it.groupValues[1] to it.groupValues[2] }
        }
        return result
    }

    @Test
    fun russianPluralsDeclareAllQuantitiesWithMatchingPlaceholders() {
        val englishDir = stringFiles("app/src/main/res/values/strings.xml")
        val russianDir = stringFiles("app/src/main/res/values-ru/strings.xml")
        var checked = 0
        englishDir.zip(russianDir).forEach { (english, russian) ->
            val englishPlurals = pluralsByKey(english)
            pluralsByKey(russian).forEach { (key, quantities) ->
                checked++
                assertTrue(
                    "RU plurals \"$key\" in ${russian.name} must declare one/few/many/other, declares ${quantities.keys}",
                    quantities.keys.containsAll(setOf("one", "few", "many", "other")),
                )
                val englishQuantities = englishPlurals[key]
                assertTrue(
                    "no EN plurals \"$key\" for RU plurals in ${russian.name}",
                    englishQuantities != null,
                )
                quantities.forEach { (quantity, body) ->
                    // EN declares one/other; RU few/many fall back to the EN other form.
                    val expectedBody = englishQuantities!![quantity] ?: englishQuantities["other"]
                    assertTrue(
                        "EN plurals \"$key\" in ${english.name} has no \"$quantity\" or \"other\" form for RU quantity",
                        expectedBody != null,
                    )
                    assertEquals(
                        "placeholders differ for \"$key\" quantity \"$quantity\" in ${english.name}/${russian.name}",
                        formatSpecifiersIn(expectedBody!!),
                        formatSpecifiersIn(body),
                    )
                }
            }
        }
        assertTrue("no RU plurals parsed", checked > 0)
    }
}
