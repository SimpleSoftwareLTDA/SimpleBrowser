/* -*- Mode: Java; c-basic-offset: 4; tab-width: 20; indent-tabs-mode: nil; -*-
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 *
 * This file incorporates work covered by the following copyright and
 * permission notice:
 *
 *   Copyright (C) 2006 The Android Open Source Project
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License. */

package com.simplesoftware.browser.utils

import android.net.Uri
import android.webkit.MimeTypeMap

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.regex.Pattern

object DownloadUtils {

    /** `=?charset?Q?text?= or =?charset?B?text?=`, RFC 2047 */
    private val ENCODED_WORD_PATTERN = Pattern.compile("=\\?([^?\\s]+)\\?([bBqQ])\\?([^?\\s]*)\\?=")

    /**
     * Extensions of server scripts and download handlers. A url that ends with one of them
     * (`download.aspx`, `get.php`) does not name the file, so the type of the response does.
     */
    private val HANDLER_EXTENSIONS = setOf("aspx", "asp", "ashx", "asmx", "php", "php3", "php4", "php5", "phtml",
        "jsp", "jspx", "cgi", "cfm")

    private const val BINARY_MIME_TYPE = "application/octet-stream"
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    /**
     * Guess the name of the file that should be downloaded.
     *
     * The name comes from the `Content-Disposition` header ([contentDispositionFileName]), else from the last
     * segment of the path of the url. Its extension is kept: a name of the header always, a name of the url
     * unless it is the extension of a server handler ([HANDLER_EXTENSIONS]) and the type of the response gives
     * the real one. A name without an extension gets the one of [mimeType].
     */
    fun guessFileName(url: String,
                      contentDisposition: String?,
                      mimeType: String?): String {
        val mime = mimeType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }
        val fromHeader = contentDisposition?.let { contentDispositionFileName(it) }
            ?.substringAfterLast('/')?.substringAfterLast('\\')?.trim()?.takeIf { it.isNotEmpty() }
        var filename = fromHeader ?: fileNameFromUrl(url)?.takeIf { it.isNotEmpty() } ?: "downloadfile"

        //a trailing dot is no extension: it is dropped, so the extension of the type does not make a double dot
        filename = filename.trimEnd('.')
        if (filename.isEmpty()) filename = "downloadfile"
        val dot = filename.lastIndexOf('.')
        val extension = if (dot > 0 && dot < filename.length - 1) filename.substring(dot + 1) else null
        val result = if (extension == null) {
            filename + (extensionOfMimeType(mime)?.let { ".$it" } ?: defaultExtension(mime))
        } else if (fromHeader == null && extension.lowercase() in HANDLER_EXTENSIONS &&
            mime != null && !mime.equals(BINARY_MIME_TYPE, ignoreCase = true)) {
            val mimeExtension = extensionOfMimeType(mime)
            if (mimeExtension != null && !mimeExtension.equals(extension, ignoreCase = true)) {
                filename.substring(0, dot + 1) + mimeExtension
            } else {
                filename
            }
        } else {
            filename
        }
        return ensureApkExtension(result, mime)
    }

    /**
     * Appends `.apk` when the normalized [mimeType] is `application/vnd.android.package-archive`
     * and [filename] does not already end with `.apk` (case-insensitive).
     */
    fun ensureApkExtension(filename: String, mimeType: String?): String {
        val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase()
        if (normalized != APK_MIME_TYPE) return filename
        if (filename.endsWith(".apk", ignoreCase = true)) return filename
        return "$filename.apk"
    }

    /** The extension [MimeTypeMap] knows for [mime], null if it knows none */
    private fun extensionOfMimeType(mime: String?): String? =
        mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it.lowercase()) }?.takeIf { it.isNotEmpty() }

    /** The extension of a file whose type gives none: APK/text files get theirs, others `.bin` */
    private fun defaultExtension(mime: String?): String {
        val lower = mime?.lowercase() ?: return ".bin"
        return when {
            lower == APK_MIME_TYPE -> ".apk"
            lower.startsWith("text/") -> if (lower == "text/html") ".html" else ".txt"
            else -> ".bin"
        }
    }

    /**
     * The last segment of the path of [url], decoded, null if the path ends with `/` or has no segment.
     * Only the segment is decoded, so a `%2F` in it does not become a folder separator.
     */
    private fun fileNameFromUrl(url: String): String? {
        val path = try {
            Uri.parse(url).encodedPath
        } catch (e: Exception) {
            null
        } ?: return null
        if (path.endsWith("/")) return null
        val segment = path.substringAfterLast('/')
        if (segment.isEmpty()) return null
        return Uri.decode(segment)
    }

    /**
     * The file name of a `Content-Disposition` header (RFC 6266), null if it gives none. The parameters may
     * come in any order and after others (`attachment; size=1; filename="a.pdf"`). `filename*` (RFC 5987,
     * or RFC 2231 continuations) is preferred over `filename`, which may also be an RFC 2047 encoded word.
     */
    fun contentDispositionFileName(contentDisposition: String): String? {
        val parameters = parametersOf(contentDisposition)
        extendedFileName(parameters)?.let { return it }
        val plain = parameters["filename"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return decodeEncodedWords(plain)
    }

    /** The parameters of a header, by lower case name, quoted values unquoted and unescaped */
    private fun parametersOf(header: String): Map<String, String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var quoted = false
        var escaped = false
        for (c in header) {
            when {
                escaped -> { current.append(c); escaped = false }
                quoted && c == '\\' -> { current.append(c); escaped = true }
                c == '"' -> { quoted = !quoted; current.append(c) }
                c == ';' && !quoted -> { parts.add(current.toString()); current.setLength(0) }
                else -> current.append(c)
            }
        }
        parts.add(current.toString())
        val parameters = LinkedHashMap<String, String>()
        //the first part is the disposition type, unless the header starts with a parameter
        val first = parts.firstOrNull()?.trim() ?: return parameters
        val start = if (first.contains('=') && !first.substringBefore('=').trim().contains(' ')) 0 else 1
        for (part in parts.drop(start)) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq).trim().lowercase()
            var value = part.substring(eq + 1).trim()
            if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) {
                value = unescapeQuoted(value.substring(1, value.length - 1))
            }
            if (name.isNotEmpty() && name !in parameters) parameters[name] = value
        }
        return parameters
    }

    private fun unescapeQuoted(value: String): String {
        val result = StringBuilder()
        var escaped = false
        for (c in value) {
            if (escaped) { result.append(c); escaped = false }
            else if (c == '\\') escaped = true
            else result.append(c)
        }
        if (escaped) result.append('\\')
        return result.toString()
    }

    /** The name of `filename*`, or of the RFC 2231 continuations `filename*0*`, `filename*1*`, ... */
    private fun extendedFileName(parameters: Map<String, String>): String? {
        parameters["filename*"]?.let { value ->
            decodeExtendedValue(value)?.second?.takeIf { it.isNotBlank() }?.let { return it }
        }
        if ("filename*0" !in parameters && "filename*0*" !in parameters) return null
        val bytes = ByteArrayOutputStream()
        var charset: String? = null
        var index = 0
        while (true) {
            val extended = parameters["filename*$index*"]
            val plain = parameters["filename*$index"]
            val piece = extended ?: plain ?: break
            if (index == 0 && extended != null) {
                charset = charsetOfExtendedValue(extended)
                appendPercentDecoded(encodedPartOfExtendedValue(extended) ?: return null, bytes)
            } else if (extended != null) {
                appendPercentDecoded(piece, bytes)
            } else {
                bytes.write(piece.toByteArray(Charsets.ISO_8859_1))
            }
            index++
        }
        if (bytes.size() == 0) return null
        return decodeBytes(bytes.toByteArray(), charset)?.takeIf { it.isNotBlank() }
    }

    /** The charset and the decoded text of an RFC 5987 value `charset'language'percent-encoded` */
    private fun decodeExtendedValue(value: String): Pair<String?, String?>? {
        val encoded = encodedPartOfExtendedValue(value) ?: return null
        val bytes = ByteArrayOutputStream()
        appendPercentDecoded(encoded.trim(), bytes)
        if (bytes.size() == 0) return null
        val charset = charsetOfExtendedValue(value)
        return charset to decodeBytes(bytes.toByteArray(), charset)
    }

    private fun charsetOfExtendedValue(value: String): String? {
        val first = value.indexOf('\'')
        val second = if (first >= 0) value.indexOf('\'', first + 1) else -1
        if (first < 0 || second < 0) return null
        return value.substring(0, first).trim().takeIf { it.isNotEmpty() }
    }

    /**
     * The percent-encoded part of an RFC 5987 value; the whole value if it has no apostrophe (some servers send
     * the percent-encoded name alone). Null if it has only one apostrophe: the value is malformed.
     */
    private fun encodedPartOfExtendedValue(value: String): String? {
        val first = value.indexOf('\'')
        val second = if (first >= 0) value.indexOf('\'', first + 1) else -1
        return when {
            first >= 0 && second >= 0 -> value.substring(second + 1)
            first < 0 -> value
            else -> null
        }
    }

    private fun appendPercentDecoded(encoded: String, out: ByteArrayOutputStream) {
        var i = 0
        while (i < encoded.length) {
            val c = encoded[i]
            if (c == '%' && i + 2 < encoded.length) {
                val hex = encoded.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    out.write(hex)
                    i += 3
                    continue
                }
            }
            out.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
    }

    private fun decodeBytes(bytes: ByteArray, charset: String?): String? = try {
        String(bytes, Charset.forName(charset ?: "UTF-8"))
    } catch (e: Exception) {
        String(bytes, Charsets.UTF_8)
    }

    /** Decodes the RFC 2047 encoded words of [text], the white space between two of them dropped */
    private fun decodeEncodedWords(text: String): String {
        if (!text.contains("=?")) return text
        val matcher = ENCODED_WORD_PATTERN.matcher(text)
        val result = StringBuilder()
        var end = 0
        var previousWasWord = false
        while (matcher.find()) {
            val between = text.substring(end, matcher.start())
            val decoded = decodeEncodedWord(matcher.group(1)!!.substringBefore('*'), matcher.group(2)!!, matcher.group(3)!!)
            if (decoded == null) {
                result.append(between).append(matcher.group())
                previousWasWord = false
            } else {
                if (!(previousWasWord && between.isBlank())) result.append(between)
                result.append(decoded)
                previousWasWord = true
            }
            end = matcher.end()
        }
        result.append(text.substring(end))
        return result.toString()
    }

    private fun decodeEncodedWord(charset: String, encoding: String, text: String): String? {
        val bytes = ByteArrayOutputStream()
        if (encoding.equals("B", ignoreCase = true)) {
            val decoded = try {
                android.util.Base64.decode(text, android.util.Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                return null
            }
            bytes.write(decoded)
        } else {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '_') {
                    bytes.write(' '.code)
                } else if (c == '=' && i + 2 < text.length) {
                    val hex = text.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
                    bytes.write(hex)
                    i += 2
                } else {
                    bytes.write(c.code)
                }
                i++
            }
        }
        return decodeBytes(bytes.toByteArray(), charset)
    }

    /**
     * [name] if [taken] says it is free, else the first free `name (1).ext`, `name (2).ext`, and so on.
     * The extension is the part after the last dot.
     */
    fun uniqueFileName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val candidate = "$stem ($i)$extension"
            if (!taken(candidate)) return candidate
            i++
        }
    }

    private const val MAX_FILE_NAME_BYTES = 120
    private const val DEFAULT_FILE_NAME = "file"

    /**
     * A name safe to be a file name written by the app: no folders (`../`), no control characters,
     * no characters FAT drives refuse, not hidden and not too long (its extension kept). Names come
     * from the page (the `download` attribute of a link, a `Content-Disposition` header), so they are
     * never trusted.
     */
    fun safeFileName(name: String?): String {
        val base = (name ?: "").substringAfterLast('/').substringAfterLast('\\')
        val clean = buildString(base.length) {
            var i = 0
            while (i < base.length) {
                val cp = base.codePointAt(i)
                val count = Character.charCount(cp)
                if (cp >= ' '.code && cp != 0x7f &&
                    !(count == 1 && base[i] in "<>:\"|?*") &&
                    Character.getType(cp) != Character.FORMAT.toInt()
                ) {
                    appendCodePoint(cp)
                }
                i += count
            }
        }.trim().trimStart('.').trim()
        if (clean.toByteArray(Charsets.UTF_8).size <= MAX_FILE_NAME_BYTES) return clean.ifEmpty { DEFAULT_FILE_NAME }
        val ext = clean.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 16 }
        val suffix = if (ext != null) ".$ext" else ""
        val stem = if (ext != null) clean.substring(0, clean.length - suffix.length) else clean
        val head = takeUtf8Bytes(stem, MAX_FILE_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size).trim()
        return (head + suffix).ifEmpty { DEFAULT_FILE_NAME }
    }

    /** The beginning of [text] that has at most [max] bytes of UTF-8, whole code points only */
    private fun takeUtf8Bytes(text: String, max: Int): String {
        var bytes = 0
        var end = 0
        while (end < text.length) {
            val codePoint = text.codePointAt(end)
            val size = when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (bytes + size > max) break
            bytes += size
            end += Character.charCount(codePoint)
        }
        return text.substring(0, end)
    }

}
