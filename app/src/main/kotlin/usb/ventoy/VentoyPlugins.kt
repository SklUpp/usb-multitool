package usb.ventoy

/**
 * Pure `ventoy.json` plugin-section model and writer.
 *
 * The reader understands only the sections the editor can round-trip
 * ([VentoyPluginDocument]). Every writer re-serializes the *whole* root object, so
 * `control`, `auto_install`, `persistence`, `conf_replace` and any vendor section that
 * this file does not model survive untouched.
 *
 * Paths are strict: they must be absolute on the Ventoy data partition, must not climb
 * with `.`/`..`, and must not contain control characters. Ventoy itself resolves these
 * paths from the partition root, so a relative or escaping path is refused before it can
 * be written.
 */
object VentoyPlugins {

    /** `theme.display_mode`; Ventoy accepts exactly these tokens. */
    enum class DisplayMode(val token: String) {
        GUI("GUI"),
        CLI("CLI"),
        SERIAL("serial"),
        ;

        companion object {
            fun fromToken(value: String): DisplayMode? =
                entries.firstOrNull { it.token.equals(value.trim(), ignoreCase = true) }
        }
    }

    data class Theme(
        val file: String? = null,
        val gfxmode: String? = null,
        val displayMode: DisplayMode? = null,
        val ventoyLeft: String? = null,
        val ventoyTop: String? = null,
        val ventoyColor: String? = null,
    )

    data class MenuAlias(val imagePath: String, val alias: String)

    data class Injection(val imagePath: String, val archivePath: String)

    data class Document(
        val theme: Theme? = null,
        val menuAlias: List<MenuAlias> = emptyList(),
        val autoMemdisk: List<String> = emptyList(),
        val injection: List<Injection> = emptyList(),
    )

    /** Normalize one absolute Ventoy data-partition path or throw. */
    fun normalizePath(reference: String): String {
        val trimmed = reference.trim()
        require(trimmed.isNotEmpty()) { "Ventoy path is empty" }
        require(trimmed.none { it.isISOControl() }) { "Ventoy path contains a control character" }
        val slashed = trimmed.replace('\\', '/')
        require(slashed.startsWith('/')) { "Ventoy path must be absolute: $reference" }
        val segments = slashed.split('/').filter { it.isNotEmpty() }
        require(segments.isNotEmpty()) { "Ventoy path is empty" }
        require(segments.none { it == "." || it == ".." }) {
            "Ventoy path must not contain . or .. segments: $reference"
        }
        return "/" + segments.joinToString("/")
    }

    /** Parse the known plugin sections; absent sections become empty defaults. */
    fun parse(existingJson: String?): Document {
        val root = parseRootOrNull(existingJson) ?: return Document()
        return Document(
            theme = parseTheme(root["theme"]),
            menuAlias = parseMenuAlias(root["menu_alias"]),
            autoMemdisk = parseAutoMemdisk(root["auto_memdisk"]),
            injection = parseInjection(root["injection"]),
        )
    }

    /**
     * Merge [theme] into the existing `theme` object. Null fields stay untouched, and
     * unknown theme keys survive. A null [theme] removes the section.
     */
    fun applyTheme(existingJson: String?, theme: Theme?): String {
        val root = parseRootOrThrow(existingJson)
        if (theme == null) {
            root.remove("theme")
            return MiniJson.stringify(root)
        }
        val rawTheme = root["theme"]
        if (rawTheme != null && rawTheme !is Map<*, *>) {
            throw IllegalStateException("\"theme\" is not a JSON object; refusing to overwrite it")
        }
        val merged = rawTheme?.let(::stringKeyedCopy) ?: linkedMapOf()
        theme.file?.let { merged["file"] = normalizePath(it) }
        theme.gfxmode?.let { merged["gfxmode"] = requireText("theme.gfxmode", it) }
        theme.displayMode?.let { merged["display_mode"] = it.token }
        theme.ventoyLeft?.let { merged["ventoy_left"] = requireText("theme.ventoy_left", it) }
        theme.ventoyTop?.let { merged["ventoy_top"] = requireText("theme.ventoy_top", it) }
        theme.ventoyColor?.let { merged["ventoy_color"] = requireText("theme.ventoy_color", it) }
        if (merged.isEmpty()) root.remove("theme") else root["theme"] = merged
        return MiniJson.stringify(root)
    }

    /**
     * Replace the `menu_alias` array. Every entry is validated; duplicate image paths are
     * refused because Ventoy would resolve only one alias for the image. An empty list
     * removes the section.
     */
    fun applyMenuAlias(existingJson: String?, aliases: List<MenuAlias>): String {
        val root = parseRootOrThrow(existingJson)
        requireArrayOrAbsent(root, "menu_alias")
        if (aliases.isEmpty()) {
            root.remove("menu_alias")
            return MiniJson.stringify(root)
        }
        val seen = HashSet<String>()
        val entries = aliases.map { alias ->
            val image = normalizePath(alias.imagePath)
            require(seen.add(image.lowercase())) { "Duplicate menu_alias image: $image" }
            linkedMapOf<String, Any?>(
                "image" to image,
                "alias" to requireText("menu_alias.alias", alias.alias),
            )
        }
        root["menu_alias"] = entries
        return MiniJson.stringify(root)
    }

    /** Replace the `auto_memdisk` path array; an empty list removes the section. */
    fun applyAutoMemdisk(existingJson: String?, imagePaths: List<String>): String {
        val root = parseRootOrThrow(existingJson)
        requireArrayOrAbsent(root, "auto_memdisk")
        if (imagePaths.isEmpty()) {
            root.remove("auto_memdisk")
            return MiniJson.stringify(root)
        }
        root["auto_memdisk"] = imagePaths.map(::normalizePath).distinct()
        return MiniJson.stringify(root)
    }

    /** Replace the `injection` array; an empty list removes the section. */
    fun applyInjection(existingJson: String?, entries: List<Injection>): String {
        val root = parseRootOrThrow(existingJson)
        requireArrayOrAbsent(root, "injection")
        if (entries.isEmpty()) {
            root.remove("injection")
            return MiniJson.stringify(root)
        }
        root["injection"] = entries
            .map { entry ->
                linkedMapOf<String, Any?>(
                    "image" to normalizePath(entry.imagePath),
                    "archive" to normalizePath(entry.archivePath),
                )
            }
            .distinctBy { entry -> "${entry["image"]}\u0000${entry["archive"]}".lowercase() }
        return MiniJson.stringify(root)
    }

    /**
     * One editor submission. A `remove*` flag wins over the matching value: clearing a
     * section must never silently re-add the value that was still visible in a field.
     */
    data class Edits(
        val themeFile: String? = null,
        val removeTheme: Boolean = false,
        val menuAlias: MenuAlias? = null,
        val removeMenuAlias: Boolean = false,
        val autoMemdiskImage: String? = null,
        val removeAutoMemdisk: Boolean = false,
        val injection: Injection? = null,
        val removeInjection: Boolean = false,
    ) {
        val isEmpty: Boolean
            get() = !removeTheme && themeFile.isNullOrBlank() &&
                !removeMenuAlias && menuAlias == null &&
                !removeAutoMemdisk && autoMemdiskImage.isNullOrBlank() &&
                !removeInjection && injection == null
    }

    /**
     * Merge [edits] into the existing document. Sections without a value or removal flag
     * stay untouched, and every writer keeps unknown keys and vendor sections.
     */
    fun applyEdits(existingJson: String?, edits: Edits): String {
        val document = parse(existingJson)
        var json: String = existingJson ?: "{}"
        if (edits.removeTheme) {
            json = applyTheme(json, null)
        } else if (!edits.themeFile.isNullOrBlank()) {
            json = applyTheme(json, Theme(file = edits.themeFile))
        }
        if (edits.removeMenuAlias) {
            json = applyMenuAlias(json, emptyList())
        } else {
            edits.menuAlias?.let { alias ->
                val aliases = document.menuAlias.filterNot {
                    it.imagePath.equals(alias.imagePath, ignoreCase = true)
                } + alias
                json = applyMenuAlias(json, aliases)
            }
        }
        if (edits.removeAutoMemdisk) {
            json = applyAutoMemdisk(json, emptyList())
        } else {
            edits.autoMemdiskImage?.takeIf { it.isNotBlank() }?.let { image ->
                val images = document.autoMemdisk.filterNot {
                    it.equals(image, ignoreCase = true)
                } + image
                json = applyAutoMemdisk(json, images)
            }
        }
        if (edits.removeInjection) {
            json = applyInjection(json, emptyList())
        } else {
            edits.injection?.let { entry ->
                val entries = document.injection.filterNot {
                    it.imagePath.equals(entry.imagePath, ignoreCase = true) &&
                        it.archivePath.equals(entry.archivePath, ignoreCase = true)
                } + entry
                json = applyInjection(json, entries)
            }
        }
        return json
    }

    /** Serialize [document] through the same validating writers used for edits. */
    fun serialize(document: Document): String {
        var json = "{}"
        if (document.theme != null) json = applyTheme(json, document.theme)
        json = applyMenuAlias(json, document.menuAlias)
        json = applyAutoMemdisk(json, document.autoMemdisk)
        json = applyInjection(json, document.injection)
        return json
    }

    private fun parseTheme(raw: Any?): Theme? {
        if (raw == null) return null
        val map = raw as? Map<*, *>
            ?: throw IllegalStateException("\"theme\" is not a JSON object")
        val mode = optionalString(map, "display_mode", "theme")?.let { token ->
            DisplayMode.fromToken(token)
                ?: throw IllegalStateException("Unsupported theme.display_mode: $token")
        }
        return Theme(
            file = optionalString(map, "file", "theme")?.let(::normalizePath),
            gfxmode = optionalString(map, "gfxmode", "theme"),
            displayMode = mode,
            ventoyLeft = optionalString(map, "ventoy_left", "theme"),
            ventoyTop = optionalString(map, "ventoy_top", "theme"),
            ventoyColor = optionalString(map, "ventoy_color", "theme"),
        )
    }

    private fun parseMenuAlias(raw: Any?): List<MenuAlias> {
        if (raw == null) return emptyList()
        val list = raw as? List<*>
            ?: throw IllegalStateException("\"menu_alias\" is not a JSON array")
        return list.map { item ->
            val map = item as? Map<*, *>
                ?: throw IllegalStateException("\"menu_alias\" entry is not a JSON object")
            MenuAlias(
                imagePath = normalizePath(requiredString(map, "image", "menu_alias")),
                alias = requireText("menu_alias.alias", requiredString(map, "alias", "menu_alias")),
            )
        }
    }

    private fun parseAutoMemdisk(raw: Any?): List<String> {
        if (raw == null) return emptyList()
        val list = raw as? List<*>
            ?: throw IllegalStateException("\"auto_memdisk\" is not a JSON array")
        return list.map { item ->
            val value = item as? String
                ?: throw IllegalStateException("\"auto_memdisk\" entry is not a JSON string")
            normalizePath(value)
        }
    }

    private fun parseInjection(raw: Any?): List<Injection> {
        if (raw == null) return emptyList()
        val list = raw as? List<*>
            ?: throw IllegalStateException("\"injection\" is not a JSON array")
        return list.map { item ->
            val map = item as? Map<*, *>
                ?: throw IllegalStateException("\"injection\" entry is not a JSON object")
            Injection(
                imagePath = normalizePath(requiredString(map, "image", "injection")),
                archivePath = normalizePath(requiredString(map, "archive", "injection")),
            )
        }
    }

    private fun requiredString(map: Map<*, *>, key: String, section: String): String =
        map[key] as? String
            ?: throw IllegalStateException("\"$section.$key\" is not a JSON string")

    private fun optionalString(map: Map<*, *>, key: String, section: String): String? {
        if (!map.containsKey(key)) return null
        return map[key] as? String
            ?: throw IllegalStateException("\"$section.$key\" is not a JSON string")
    }

    private fun requireText(field: String, value: String): String {
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "$field is empty" }
        require(trimmed.none { it.isISOControl() }) { "$field contains a control character" }
        return trimmed
    }

    private fun requireArrayOrAbsent(root: MutableMap<String, Any?>, key: String) {
        val raw = root[key]
        if (raw != null && raw !is List<*>) {
            throw IllegalStateException("\"$key\" is not a JSON array; refusing to overwrite it")
        }
    }

    private fun stringKeyedCopy(map: Map<*, *>): MutableMap<String, Any?> {
        val copy = linkedMapOf<String, Any?>()
        for ((key, value) in map) copy[key.toString()] = value
        return copy
    }

    private fun parseRootOrNull(json: String?): MutableMap<String, Any?>? {
        if (json.isNullOrBlank()) return null
        val parsed = try {
            MiniJson.parse(json)
        } catch (e: Exception) {
            throw IllegalStateException(
                "ventoy.json is not valid JSON; refusing to destroy existing config: ${e.message}",
                e,
            )
        }
        @Suppress("UNCHECKED_CAST")
        return parsed as? MutableMap<String, Any?>
            ?: throw IllegalStateException(
                "ventoy.json parsed but root is not an object; refusing to overwrite",
            )
    }

    private fun parseRootOrThrow(json: String?): MutableMap<String, Any?> =
        parseRootOrNull(json) ?: linkedMapOf()
}
