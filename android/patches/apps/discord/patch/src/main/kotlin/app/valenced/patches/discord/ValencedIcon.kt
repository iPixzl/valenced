// SPDX-FileCopyrightText: 2026 Cossale <hello@auna.li>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.valenced.patches.discord

import app.reseam.patch.patch

/** Discord's launcher icons, adaptive icons, and the Valenced copies made of them. */
private val LAUNCHER_ICONS = listOf(
    "ic_logo_square" to "valenced_logo_square",
    "ic_logo_round" to "valenced_logo_round",
)

private const val BACKGROUND = "valenced_icon_background"
private const val FOREGROUND = "valenced_icon_foreground"

/** Discord's own launcher entry, and the one this patch adds; Valenced's settings switch between them. */
private const val MAIN_ACTIVITY = "com.discord.main.MainActivity"
private const val DEFAULT_ALIAS = "com.discord.main.MainDefault"
const val VALENCED_ICON_ALIAS = "com.discord.main.MainValenced"

/**
 * Adds Discord's icon on Valenced's cyan as an extra launcher entry, off by default, the way
 * Discord offers its own alternative app icons. Discord keeps its normal icon until it's chosen.
 */
val valencedIcon = patch(Strings.iconTitle) {
    description(Strings.iconDescription)
    compatibleWith(DISCORD)

    execute {
        resources.addColor(BACKGROUND, "#FF37EBFF")
        resources.addColor(FOREGROUND, "#FF000000")

        for ((icon, copy) in LAUNCHER_ICONS) {
            // The adaptive icon is the anydpi-v26 configuration; the density ones are plain PNGs.
            val adaptive = resources.paths("mipmap", icon).singleOrNull { it.endsWith(".xml") }
                ?: error("mipmap/$icon has no adaptive icon")
            val path = "res/mipmap-anydpi-v26/$copy.xml"
            resources.addFile("mipmap", copy, path, files.read(adaptive) ?: error("Can’t read $adaptive"), "anydpi-v26")
            files.editXml(path) {
                val background = findByTag("background").singleOrNull() ?: error("$path has no background layer")
                background["android:drawable"] = "@color/$BACKGROUND"

                // The foreground is a PNG mipmap shared with the rest of the app, so tint an inline
                // copy rather than the mipmap itself. A layer without android:drawable inflates its child.
                val foreground = findByTag("foreground").singleOrNull() ?: error("$path has no foreground layer")
                val drawable = foreground["android:drawable"] ?: error("$path has no foreground drawable")
                foreground.removeAttribute("android:drawable")
                foreground.appendChild(createElement("bitmap").apply {
                    this["android:src"] = drawable
                    this["android:tint"] = "@color/$FOREGROUND"
                })
            }
        }

        manifest.addActivityAlias(MAIN_ACTIVITY, VALENCED_ICON_ALIAS, enabled = false)
        manifest.copyIntentFilters(DEFAULT_ALIAS, VALENCED_ICON_ALIAS)
        manifest.edit {
            val alias = findByAttribute("android:name", VALENCED_ICON_ALIAS).single()
            alias["android:icon"] = "@mipmap/${LAUNCHER_ICONS[0].second}"
            alias["android:roundIcon"] = "@mipmap/${LAUNCHER_ICONS[1].second}"
            alias.setBool("android:exported", true)
        }
    }
}
