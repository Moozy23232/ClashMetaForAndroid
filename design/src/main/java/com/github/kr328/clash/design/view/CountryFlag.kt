package com.github.kr328.clash.design.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipInputStream

/** HatScripts Circle Flags, MIT. See assets/country_flags_license.txt. */
internal object CountryFlag {
    private val cache = LruCache<String, Bitmap>(6)

    fun cached(code: String) = cache.get(code)

    // Read only the matching 144 px image on a worker. No whole-atlas allocation,
    // asset extraction, network request or emoji font dependency.
    fun read(context: Context, code: String): Bitmap? {
        if (code.length != 2 || code.any { it !in 'A'..'Z' }) return null
        cached(code)?.let { return it }
        val name = code.lowercase(Locale.ROOT) + ".webp"
        try {
            ZipInputStream(context.assets.open("country_flags.zip").buffered()).use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    if (entry.name != name) continue
                    val image = BitmapFactory.decodeStream(archive) ?: return null
                    cache.put(code, image)
                    return image
                }
            }
        } catch (_: IOException) {
            // The caller keeps a readable two-letter code if the local artwork is unavailable.
        }
        return null
    }
}
