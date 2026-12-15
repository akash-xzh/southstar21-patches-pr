package app.southstar21.patches.instagram.misc.packagename

import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.stringOption
import app.southstar21.patches.instagram.shared.Constants.COMPATIBILITY_INSTAGRAM
import app.southstar21.patches.instagram.shared.Constants.COMPATIBILITY_INSTAGRAM_LITE
import org.w3c.dom.Element

@Suppress("unused")
val changePackageNamePatch = resourcePatch(
    name = "Change package name",
    description = "Changes the app package name, provider authorities, and permissions so multiple copies can be installed side-by-side.",
    default = false,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM, COMPATIBILITY_INSTAGRAM_LITE)

    val packageNameOption = stringOption(
        key = "packageName",
        default = "com.instagram.lite.c1",
        title = "Package name",
        description = "Unique Android package name for side-by-side install (e.g. com.instagram.lite.c1).",
        required = true,
    ) {
        it != null && Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$").matches(it.trim())
    }

    val appNameOption = stringOption(
        key = "appName",
        default = "",
        title = "App name (optional)",
        description = "Custom launcher label (e.g. IG Lite 1). Leave blank to keep original.",
        required = false,
    )

    execute {
        val newPkg = packageNameOption.value?.trim().orEmpty()
        val newAppName = appNameOption.value?.trim().orEmpty()
        if (newPkg.isEmpty()) return@execute

        document("AndroidManifest.xml").use { doc ->
            val manifest = doc.documentElement
            val oldPkg = manifest.getAttribute("package").trim()
            if (oldPkg.isEmpty() || oldPkg == newPkg) return@use
            manifest.setAttribute("package", newPkg)

            val nodes = doc.getElementsByTagName("*")
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                val tag = el.tagName

                // Expand relative component names so Android still resolves the original classes.
                if (tag == "activity" || tag == "activity-alias" || tag == "service" || tag == "receiver" || tag == "provider") {
                    val compName = el.getAttribute("android:name")
                    if (compName.startsWith(".")) {
                        el.setAttribute("android:name", oldPkg + compName)
                    }
                    if (tag == "activity-alias") {
                        val target = el.getAttribute("android:targetActivity")
                        if (target.startsWith(".")) {
                            el.setAttribute("android:targetActivity", oldPkg + target)
                        }
                    }
                }

                // Make package-scoped permissions unique per clone (avoid INSTALL_FAILED_DUPLICATE_PERMISSION).
                if (tag == "permission" || tag == "uses-permission") {
                    val permName = el.getAttribute("android:name")
                    if (permName.startsWith("$oldPkg.")) {
                        el.setAttribute("android:name", newPkg + permName.substring(oldPkg.length))
                    }
                }

                // Make all ContentProvider authorities unique per clone (avoid INSTALL_FAILED_CONFLICTING_PROVIDER).
                if (tag == "provider") {
                    val auth = el.getAttribute("android:authorities")
                    if (auth.contains(oldPkg)) {
                        el.setAttribute("android:authorities", auth.replace(oldPkg, newPkg))
                    }
                }

                // Update C2DM/shortcut category matching the package name.
                if (tag == "category") {
                    val catName = el.getAttribute("android:name")
                    if (catName == oldPkg) {
                        el.setAttribute("android:name", newPkg)
                    }
                }

                if (tag == "application" && newAppName.isNotEmpty()) {
                    el.setAttribute("android:label", newAppName)
                }
            }
        }
    }
}
