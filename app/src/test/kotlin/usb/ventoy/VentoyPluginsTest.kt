package usb.ventoy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VentoyPluginsTest {

    private fun json(text: String): Map<*, *> = MiniJson.parse(text) as Map<*, *>

    private fun section(root: Map<*, *>, key: String): Any? = root[key]

    @Test
    fun parseReadsAllKnownSections() {
        val document = VentoyPlugins.parse(
            """
            {
              "theme": {
                "file": "/ventoy/theme/theme.txt",
                "gfxmode": "1920x1080",
                "display_mode": "cli",
                "ventoy_left": "5%",
                "ventoy_top": "95%",
                "ventoy_color": "#0000ff"
              },
              "menu_alias": [{"image": "/ISO/ubuntu.iso", "alias": "Ubuntu"}],
              "auto_memdisk": ["/ISO/memdisk.img"],
              "injection": [{"image": "/ISO/win.iso", "archive": "/ventoy/injection/drivers.zip"}]
            }
            """.trimIndent(),
        )

        val theme = requireNotNull(document.theme)
        assertEquals("/ventoy/theme/theme.txt", theme.file)
        assertEquals("1920x1080", theme.gfxmode)
        assertEquals(VentoyPlugins.DisplayMode.CLI, theme.displayMode)
        assertEquals("5%", theme.ventoyLeft)
        assertEquals("95%", theme.ventoyTop)
        assertEquals("#0000ff", theme.ventoyColor)
        assertEquals(listOf(VentoyPlugins.MenuAlias("/ISO/ubuntu.iso", "Ubuntu")), document.menuAlias)
        assertEquals(listOf("/ISO/memdisk.img"), document.autoMemdisk)
        assertEquals(
            listOf(VentoyPlugins.Injection("/ISO/win.iso", "/ventoy/injection/drivers.zip")),
            document.injection,
        )
    }

    @Test
    fun unknownSectionsSurviveEveryWriter() {
        var text =
            """
            {
              "control": [{"VTOY_DEFAULT_MENU_MODE": "1"}],
              "auto_install": [{"image": "/ISO/a.iso", "template": "/ventoy/auto/a.xml"}],
              "persistence": [{"image": "/ISO/p.iso", "backend": "/persistence.dat"}],
              "conf_replace": [{"org": "/grub/x.cfg", "new": "/grub/y.cfg"}],
              "vendor_extension": {"keep": [1, 2, 3]}
            }
            """.trimIndent()

        text = VentoyPlugins.applyTheme(
            text,
            VentoyPlugins.Theme(file = "/ventoy/theme/t.txt", displayMode = VentoyPlugins.DisplayMode.GUI),
        )
        text = VentoyPlugins.applyMenuAlias(text, listOf(VentoyPlugins.MenuAlias("/ISO/a.iso", "A")))
        text = VentoyPlugins.applyAutoMemdisk(text, listOf("/ISO/memdisk.img"))
        text = VentoyPlugins.applyInjection(
            text,
            listOf(VentoyPlugins.Injection("/ISO/a.iso", "/ventoy/injection/i.zip")),
        )

        val root = json(text)
        assertTrue(root.containsKey("control"))
        assertTrue(root.containsKey("auto_install"))
        assertTrue(root.containsKey("persistence"))
        assertTrue(root.containsKey("conf_replace"))
        assertEquals(mapOf("keep" to listOf(1L, 2L, 3L)), root["vendor_extension"])
    }

    @Test
    fun themeMergePreservesUnknownThemeKeysAndUntouchedFields() {
        val updated = VentoyPlugins.applyTheme(
            """{"theme":{"file":"/ventoy/theme/a.txt","vendor_mode":3}}""",
            VentoyPlugins.Theme(gfxmode = "1024x768", displayMode = VentoyPlugins.DisplayMode.SERIAL),
        )
        val theme = json(updated)["theme"] as Map<*, *>
        assertEquals("/ventoy/theme/a.txt", theme["file"])
        assertEquals(3L, theme["vendor_mode"])
        assertEquals("1024x768", theme["gfxmode"])
        assertEquals("serial", theme["display_mode"])
    }

    @Test
    fun nullThemeRemovesSectionButKeepsOtherContent() {
        val updated = VentoyPlugins.applyTheme(
            """{"theme":{"file":"/ventoy/theme/a.txt"},"control":[{"X":"1"}]}""",
            null,
        )
        val root = json(updated)
        assertFalse(root.containsKey("theme"))
        assertTrue(root.containsKey("control"))
    }

    @Test
    fun menuAliasReplacesEntriesAndNormalizesPaths() {
        val updated = VentoyPlugins.applyMenuAlias(
            """{"menu_alias":[{"image":"/old.iso","alias":"Old"},{"image":"/keep.iso","alias":"Keep"}]}""",
            listOf(VentoyPlugins.MenuAlias("\\ISO\\new.iso", "New")),
        )
        val entries = json(updated)["menu_alias"] as List<*>
        assertEquals(1, entries.size)
        val entry = entries[0] as Map<*, *>
        assertEquals("/ISO/new.iso", entry["image"])
        assertEquals("New", entry["alias"])
    }

    @Test
    fun emptyMenuAliasAndInjectionRemoveSections() {
        val withoutAlias = VentoyPlugins.applyMenuAlias(
            """{"menu_alias":[{"image":"/a.iso","alias":"A"}],"control":[]}""",
            emptyList(),
        )
        assertFalse(json(withoutAlias).containsKey("menu_alias"))
        assertTrue(json(withoutAlias).containsKey("control"))

        val withoutInjection = VentoyPlugins.applyInjection(
            """{"injection":[{"image":"/a.iso","archive":"/b.zip"}]}""",
            emptyList(),
        )
        assertFalse(json(withoutInjection).containsKey("injection"))
    }

    @Test
    fun duplicateMenuAliasImageRejected() {
        val failure = assertThrows(IllegalArgumentException::class.java) {
            VentoyPlugins.applyMenuAlias(
                "{}",
                listOf(
                    VentoyPlugins.MenuAlias("/ISO/a.iso", "One"),
                    VentoyPlugins.MenuAlias("/iso/A.ISO", "Two"),
                ),
            )
        }
        assertTrue(failure.message!!.contains("Duplicate"))
    }

    @Test
    fun autoMemdiskNormalizesAndDeduplicates() {
        val updated = VentoyPlugins.applyAutoMemdisk(
            "{}",
            listOf("/ISO//a.img", "\\ISO\\a.img", "/ISO/b.img"),
        )
        assertEquals(listOf("/ISO/a.img", "/ISO/b.img"), json(updated)["auto_memdisk"])
    }

    @Test
    fun injectionNormalizesAndDropsExactDuplicates() {
        val updated = VentoyPlugins.applyInjection(
            "{}",
            listOf(
                VentoyPlugins.Injection("/ISO/a.iso", "/ventoy/injection/i.zip"),
                VentoyPlugins.Injection("\\ISO\\a.iso", "\\ventoy\\injection\\i.zip"),
            ),
        )
        assertEquals(
            listOf(mapOf("image" to "/ISO/a.iso", "archive" to "/ventoy/injection/i.zip")),
            json(updated)["injection"],
        )
    }

    @Test
    fun pathRulesRejectRelativeParentAndControlCharacters() {
        assertEquals("/ISO/a.iso", VentoyPlugins.normalizePath("  /ISO//a.iso  "))
        assertThrows(IllegalArgumentException::class.java) { VentoyPlugins.normalizePath("ISO/a.iso") }
        assertThrows(IllegalArgumentException::class.java) { VentoyPlugins.normalizePath("/ISO/../a.iso") }
        assertThrows(IllegalArgumentException::class.java) { VentoyPlugins.normalizePath("/ISO/./a.iso") }
        assertThrows(IllegalArgumentException::class.java) { VentoyPlugins.normalizePath("/ISO/a\u0001.iso") }
        assertThrows(IllegalArgumentException::class.java) { VentoyPlugins.normalizePath("   ") }
        assertThrows(IllegalArgumentException::class.java) { VentoyPlugins.normalizePath("/") }
    }

    @Test
    fun malformedJsonAndWrongRootAreRejected() {
        assertThrows(IllegalStateException::class.java) { VentoyPlugins.parse("{") }
        assertThrows(IllegalStateException::class.java) { VentoyPlugins.parse("{\"a\":}") }
        assertThrows(IllegalStateException::class.java) { VentoyPlugins.parse("[]") }
        assertThrows(IllegalStateException::class.java) {
            VentoyPlugins.applyTheme("not json", VentoyPlugins.Theme(file = "/a"))
        }
    }

    @Test
    fun wrongSectionTypeIsNotOverwritten() {
        assertThrows(IllegalStateException::class.java) {
            VentoyPlugins.applyTheme("""{"theme":[]}""", VentoyPlugins.Theme(file = "/ventoy/t.txt"))
        }
        assertThrows(IllegalStateException::class.java) {
            VentoyPlugins.applyMenuAlias(
                """{"menu_alias":{}}""",
                listOf(VentoyPlugins.MenuAlias("/ISO/a.iso", "A")),
            )
        }
        assertThrows(IllegalStateException::class.java) {
            VentoyPlugins.applyAutoMemdisk("""{"auto_memdisk":"/x"}""", listOf("/x"))
        }
        assertThrows(IllegalStateException::class.java) {
            VentoyPlugins.applyInjection("""{"injection":{}}""", listOf(VentoyPlugins.Injection("/a", "/b")))
        }
    }

    @Test
    fun serializeRoundTripsEveryKnownSection() {
        val document = VentoyPlugins.Document(
            theme = VentoyPlugins.Theme(
                file = "/ventoy/theme/t.txt",
                gfxmode = "1920x1080",
                displayMode = VentoyPlugins.DisplayMode.GUI,
                ventoyLeft = "5%",
                ventoyTop = "95%",
                ventoyColor = "#00ff00",
            ),
            menuAlias = listOf(VentoyPlugins.MenuAlias("/ISO/a.iso", "Alpha")),
            autoMemdisk = listOf("/ISO/memdisk.img"),
            injection = listOf(VentoyPlugins.Injection("/ISO/a.iso", "/ventoy/injection/i.zip")),
        )
        assertEquals(document, VentoyPlugins.parse(VentoyPlugins.serialize(document)))
    }

    @Test
    fun emptyInputYieldsEmptyDocument() {
        assertEquals(VentoyPlugins.Document(), VentoyPlugins.parse(null))
        assertEquals(VentoyPlugins.Document(), VentoyPlugins.parse(""))
        assertEquals(VentoyPlugins.Document(), VentoyPlugins.parse("   "))
        assertEquals("{}", VentoyPlugins.serialize(VentoyPlugins.Document()))
    }

    @Test
    fun displayModeParsesCaseInsensitivelyAndRejectsUnknown() {
        assertEquals(
            VentoyPlugins.DisplayMode.GUI,
            VentoyPlugins.DisplayMode.fromToken(" gui "),
        )
        assertEquals(
            VentoyPlugins.DisplayMode.SERIAL,
            VentoyPlugins.DisplayMode.fromToken("SERIAL"),
        )
        assertNull(VentoyPlugins.DisplayMode.fromToken("graphical"))
        assertThrows(IllegalStateException::class.java) {
            VentoyPlugins.parse("""{"theme":{"display_mode":"graphical"}}""")
        }
    }

    @Test
    fun nonStringThemeFieldIsRejected() {
        assertThrows(IllegalStateException::class.java) {
            VentoyPlugins.parse("""{"theme":{"gfxmode":1080}}""")
        }
        assertThrows(IllegalStateException::class.java) {
            VentoyPlugins.parse("""{"menu_alias":[{"image":1,"alias":"A"}]}""")
        }
    }

    @Test
    fun blankThemeFieldIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPlugins.applyTheme("{}", VentoyPlugins.Theme(gfxmode = "  "))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPlugins.applyMenuAlias(
                "{}",
                listOf(VentoyPlugins.MenuAlias("/ISO/a.iso", " ")),
            )
        }
    }

    @Test
    fun applyEditsMergesIntoExistingSectionsAndKeepsOtherKeys() {
        val existing = """
            {"control":[{"VTOY_DEFAULT_MENU_MODE":"1"}],
             "menu_alias":[{"image":"/ISO/a.iso","alias":"A"}],
             "auto_memdisk":["/ISO/mem.iso"]}
        """.trimIndent()
        val updated = VentoyPlugins.applyEdits(
            existingJson = existing,
            edits = VentoyPlugins.Edits(
                menuAlias = VentoyPlugins.MenuAlias("/ISO/b.iso", "B"),
                autoMemdiskImage = "/ISO/mem2.iso",
            ),
        )
        val root = json(updated)
        val aliases = root["menu_alias"] as List<*>
        assertEquals(2, aliases.size)
        assertEquals(2, (root["auto_memdisk"] as List<*>).size)
        assertTrue(root.containsKey("control"))
    }

    @Test
    fun removalFlagsDeleteWholeSectionsAndWinOverValues() {
        val existing = """
            {"theme":{"file":"/ventoy/theme/a.txt"},
             "menu_alias":[{"image":"/ISO/a.iso","alias":"A"},{"image":"/ISO/b.iso","alias":"B"}],
             "auto_memdisk":["/ISO/mem.iso"],
             "injection":[{"image":"/ISO/i.iso","archive":"/ventoy/i.zip"}],
             "control":[{"VTOY_DEFAULT_MENU_MODE":"1"}]}
        """.trimIndent()
        val updated = VentoyPlugins.applyEdits(
            existingJson = existing,
            edits = VentoyPlugins.Edits(
                themeFile = "/ventoy/theme/b.txt",
                removeTheme = true,
                menuAlias = VentoyPlugins.MenuAlias("/ISO/c.iso", "C"),
                removeMenuAlias = true,
                removeAutoMemdisk = true,
                removeInjection = true,
            ),
        )
        val root = json(updated)
        assertNull(root["theme"])
        assertNull(root["menu_alias"])
        assertNull(root["auto_memdisk"])
        assertNull(root["injection"])
        // Unmodelled keys survive a removal of every editable section.
        assertTrue(root.containsKey("control"))
    }

    @Test
    fun removalOnlyEditIsNotEmptyAndWritesFromMissingFile() {
        val edits = VentoyPlugins.Edits(removeTheme = true)
        assertFalse(edits.isEmpty)
        assertTrue(VentoyPlugins.Edits().isEmpty)
        val root = json(VentoyPlugins.applyEdits(null, edits))
        assertNull(root["theme"])
    }
}
