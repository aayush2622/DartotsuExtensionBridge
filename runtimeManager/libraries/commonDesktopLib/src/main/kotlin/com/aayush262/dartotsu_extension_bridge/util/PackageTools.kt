package com.aayush262.dartotsu_extension_bridge.util

import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.Bundle
import com.aayush262.dartotsu_extension_bridge.logger.LogLevel
import com.aayush262.dartotsu_extension_bridge.logger.Logger
import com.googlecode.d2j.dex.Dex2jar
import com.googlecode.d2j.reader.MultiDexFileReader
import com.googlecode.dex2jar.tools.BaksmaliBaseDexExceptionHandler
import net.dongliu.apk.parser.ApkFile
import net.dongliu.apk.parser.ApkParsers
import net.dongliu.apk.parser.bean.IconFace
import xyz.nulldev.androidcompat.pm.toPackageInfo
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.spi.FileSystemProvider
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.io.path.Path

object PackageTools {

    private val legacyConverterStamp: Long by lazy {
        runCatching {
            File(BytecodeEditor::class.java.protectionDomain.codeSource.location.toURI()).lastModified()
        }.getOrDefault(0L)
    }

    /**
     * Identifies the converter itself: a hash of the compiled [BytecodeEditor] and [PackageTools] plus the dex2jar library. A cached jar is only
     * stale when this changes, not on every plugin update — rebuilding a big extension takes minutes.
     */
    private val converterVersion: String by lazy {
        runCatching {
            val digest = java.security.MessageDigest.getInstance("SHA-1")
            for (type in listOf(BytecodeEditor::class.java, PackageTools::class.java)) {
                val name = type.name.substringAfterLast('.') + ".class"
                digest.update(type.getResourceAsStream(name)!!.use { it.readBytes() })
            }
            val dex2jar = runCatching {
                File(Dex2jar::class.java.protectionDomain.codeSource.location.toURI())
            }.getOrNull()
            if (dex2jar != null) digest.update("${dex2jar.name}:${dex2jar.length()}".toByteArray())
            digest.digest().joinToString("") { "%02x".format(it) }.take(16)
        }.getOrDefault("unknown")
    }

    private fun stampFile(converted: File) = File(converted.path + ".cv")

    /** Whether [converted] must be rebuilt from [source]: missing, older than it, or built by another converter. */
    fun needsConversion(source: File, converted: File): Boolean {
        if (!converted.exists() || source.lastModified() > converted.lastModified()) return true
        val stamp = stampFile(converted)
        val recorded = if (stamp.exists()) runCatching { stamp.readText().trim() }.getOrNull() else null
        if (recorded != null) return recorded != converterVersion
        if (legacyConverterStamp > converted.lastModified()) return true
        markConverted(converted)
        return false
    }

    fun markConverted(converted: File) {
        runCatching { stampFile(converted).writeText(converterVersion) }
    }

    /**
     * Convert dex to jar, a wrapper for the dex2jar library.
     *
     * The whole conversion (dex2jar + [BytecodeEditor]) runs against a private
     * temp file and is swapped into place with a single atomic move. The
     * desktop backends call [loadExtensions][com.aayush262.dartotsu_extension_bridge.aniyomi.MangaExtensionLoader.loadExtensions]
     * concurrently (the sidecar fans every request out, and the app polls), so
     * two threads can convert the same APK at once — an in-place write left the
     * jar half-formed and `URLClassLoader` then failed with
     * `ClassNotFoundException` on the source class. With the atomic swap a
     * reader always sees a complete jar (whichever conversion moved last).
     */
    fun dex2jar(
        dexFile: String,
        jarFile: String,
        onProgress: ((Double) -> Unit)? = null,
        skipMissingUi: Boolean = true,
        repairConstructions: Boolean = true,
    ) {
        // The jar being replaced may still be open (the previous version's
        // class loader); Windows refuses to overwrite a file that is open.
        invalidateClassLoader(File(jarFile).absolutePath)
        val finalPath = File(jarFile).toPath()
        val parent = finalPath.parent ?: Path("")
        Files.createDirectories(parent)
        val tmp = Files.createTempFile(parent, "dartotsu-d2j-", ".jar")
        try {
            val reader = MultiDexFileReader.open(Files.readAllBytes(File(dexFile).toPath()))
            val handler = BaksmaliBaseDexExceptionHandler()
            val converter = Dex2jar
                .from(reader)
                .withExceptionHandler(handler)
                .reUseReg(false)
                .topoLogicalSort()
                .skipDebug(true)
                .optimizeSynchronized(false)
                .printIR(false)
                .noCode(false)
                .skipExceptions(false)
                .dontSanitizeNames(true)
            onProgress?.invoke(0.02)
            val started = System.nanoTime()
            writeJar(converter, tmp)
            val dexMs = (System.nanoTime() - started) / 1_000_000
            onProgress?.invoke(0.3)
            if (handler.hasException()) {
                Logger.log("dex2jar reported exceptions while converting $dexFile; running bytecode fixups anyway", LogLevel.ERROR)
            }
            val editStarted = System.nanoTime()
            BytecodeEditor.fixAndroidClasses(tmp, File(dexFile).toPath(), skipMissingUi, repairConstructions) { onProgress?.invoke(0.3 + 0.7 * it) }
            Logger.log(
                "Converted ${File(dexFile).name}: dex2jar ${dexMs}ms, bytecode fixups ${(System.nanoTime() - editStarted) / 1_000_000}ms",
                LogLevel.INFO,
            )
            replaceJar(tmp, finalPath, File(jarFile).absolutePath)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    /** Retries the swap: Windows keeps refusing while the old jar is still being let go. */
    private fun replaceJar(tmp: Path, target: Path, loaderKey: String) {
        var attempt = 0
        while (true) {
            invalidateClassLoader(loaderKey)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                return
            } catch (e: java.io.IOException) {
                if (++attempt >= 5) throw e
                System.gc()
                Thread.sleep(200L * attempt)
            }
        }
    }

    fun cloudStreamToJar(
        dexFile: String,
        jarFile: String,
        onProgress: ((Double) -> Unit)? = null,
    ) = dex2jar(dexFile, jarFile, onProgress, skipMissingUi = false, repairConstructions = true)

    private val zipFsAvailable: Boolean by lazy {
        FileSystemProvider.installedProviders().any { it.scheme.equals("jar", ignoreCase = true) }
    }

    private fun writeJar(converter: Dex2jar, target: Path) {
        if (zipFsAvailable) {
            converter.to(target)
            return
        }
        val dir = Files.createTempDirectory(target.parent ?: Path(""), "dartotsu-d2j-")
        try {
            converter.to(dir)
            ZipOutputStream(BufferedOutputStream(Files.newOutputStream(target))).use { zip ->
                Files.walk(dir).use { paths ->
                    paths.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                        zip.putNextEntry(ZipEntry(dir.relativize(file).joinToString("/")))
                        Files.copy(file, zip)
                        zip.closeEntry()
                    }
                }
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    fun getPackageInfo(apkFilePath: String): ApkInfo {
        val apk = File(apkFilePath)

        val parsed = ApkFile(apk)

        val packageInfo = ApkParsers.getMetaInfo(apk).toPackageInfo(apk).apply {
            applicationInfo.metaData =
                Bundle().apply {
                    metaDataOf(parsed.manifestXml).forEach { (key, value) -> putString(key, value) }
                }

            signatures =
                parsed.apkSingers
                    .flatMap { it.certificateMetas }
                    .map { Signature(it.data) }
                    .toTypedArray()
        }

        return ApkInfo(packageInfo, parsed)
    }

    private val metaDataTag = Regex("""<meta-data\b[^>]*/>""")
    private val attribute = Regex("""([\w:.-]+)\s*=\s*"([^"]*)"""")

    /**
     * The `<meta-data name="…" value="…"/>` rows under `<application>` in
     * [manifestXml] (apk-parser's pretty-printed manifest). A hand-rolled scan
     * instead of [javax.xml.parsers.DocumentBuilderFactory]: the trimmed-down
     * JDK image this runs against on iOS has no `java.xml` module, and this is
     * the only thing in the loader that needs a DOM. apk-parser always emits
     * `meta-data` as a self-closing tag, so this doesn't need to track nesting.
     */
    private fun metaDataOf(manifestXml: String): Map<String, String> {
        val start = manifestXml.indexOf("<application")
        if (start < 0) return emptyMap()
        val end = manifestXml.indexOf("</application>", start).let { if (it < 0) manifestXml.length else it }
        val out = LinkedHashMap<String, String>()
        for (tag in metaDataTag.findAll(manifestXml, start).takeWhile { it.range.first < end }) {
            var name: String? = null
            var value: String? = null
            for (attr in attribute.findAll(tag.value)) {
                when (attr.groupValues[1].substringAfterLast(':')) {
                    "name" -> name = unescapeXml(attr.groupValues[2])
                    "value" -> value = unescapeXml(attr.groupValues[2])
                }
            }
            if (name != null && value != null) out[name] = value
        }
        return out
    }

    private fun unescapeXml(s: String) = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")


    // Concurrent: the desktop loaders call in from several request coroutines
    // at once. A plain mutableMap here threw ConcurrentModificationException
    // and let two loaders race to create a class loader for the same jar.
    val jarLoaderMap = ConcurrentHashMap<String, URLClassLoader>()

    /**
     * Evicts and closes the cached classloader for [jarPath], if any.
     *
     * [jarLoaderMap] is keyed by the jar's file path, which is stable across
     * extension versions — dex2jar names it after the package, not the
     * version — so updating an extension overwrites that same path's
     * *contents* via an atomic move, but a already-cached `URLClassLoader`
     * has its zip central directory built from the old bytes and never
     * notices the file underneath it changed. Reusing it after an update
     * then throws `ClassNotFoundException` for classes that are actually
     * present in the freshly written jar. Callers must invoke this after
     * regenerating a jar and before the next [loadExtensionSources] call.
     */
    fun invalidateClassLoader(jarPath: String) {
        jarLoaderMap.remove(jarPath)?.let {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * loads the extension main class called [className] from the jar located at [jarPath]
     * It may return an instance of HttpSource or SourceFactory depending on the extension.
     */
    fun loadExtensionSources(
        jarPath: String,
        className: String,
    ): Any {
        try {
            val classLoader = jarLoaderMap.computeIfAbsent(jarPath) {
                ChildFirstURLClassLoader(arrayOf(Path(jarPath).toUri().toURL()))
            }
            val classToLoad = Class.forName(className, false, classLoader)
            return classToLoad.getDeclaredConstructor().newInstance()
        } catch (e: Exception) {
            Logger.log("Failed to load jar with path: $jarPath, error: ${e.message}", LogLevel.ERROR)
            throw e
        }
    }
    fun getClassLoader(jarPath: String): URLClassLoader {
        return jarLoaderMap.computeIfAbsent(jarPath) {
            URLClassLoader(
                arrayOf(Path(jarPath).toUri().toURL()),
                this.javaClass.classLoader
            )
        }
    }
    fun extractIcon(
        apkParser: ApkFile,
        apkFile: File,
        outputDir: File,
        packageName: String
    ): File? {
        try {
            if (!outputDir.exists()) outputDir.mkdirs()

            val iconFile = File(outputDir, "$packageName.png")

            if (iconFile.exists() && iconFile.lastModified() >= apkFile.lastModified()) {
                return iconFile
            }

            val icons = apkParser.allIcons

            if (icons.isNullOrEmpty()) {
                Logger.log("No icons found in APK")
                return null
            }

            val densityPriority = listOf(
                "xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "mdpi", "ldpi"
            )

            val bestIcon = icons
                .filter { it.isFile }
                .sortedWith(
                    compareByDescending<IconFace> {
                        it.path.contains("mipmap")
                    }.thenByDescending {
                        val path = it.path.lowercase()
                        val index = densityPriority.indexOfFirst { d -> path.contains(d) }
                        if (index == -1) 0 else (densityPriority.size - index)
                    }
                )
                .firstOrNull()
                ?: icons.lastOrNull { it.isFile }

            if (bestIcon != null) {
                iconFile.outputStream().use { it.write(bestIcon.data) }
                Logger.log("Icon extracted → ${bestIcon.path}")
                return iconFile
            }

            return null

        } catch (e: Exception) {
            Logger.log("Icon extraction failed: ${e.message}")
            return null
        }
    }
    fun extractAssetsFromApk(apkPath: String, jarPath: String) {
        val apkFile = File(apkPath)
        val jarFile = File(jarPath)
        invalidateClassLoader(jarFile.absolutePath)

        // Private temp dir + jar so two threads staging the same APK / jar
        // (the loaders run concurrently) can't clobber each other's scratch
        // files; the result is swapped in with one atomic move.
        val assetsFolder = Files.createTempDirectory(
            jarFile.parentFile?.toPath() ?: Path(""),
            "dartotsu-assets-",
        ).toFile()
        val tempJarPath = Files.createTempFile(
            jarFile.parentFile?.toPath() ?: Path(""),
            "dartotsu-assets-", ".jar",
        )

        try {
            ZipInputStream(apkFile.inputStream()).use { zip ->
                generateSequence { zip.nextEntry }.forEach { entry ->
                    if (
                        !entry.isDirectory &&
                        (
                                entry.name == "manifest.json" ||
                                        entry.name.startsWith("assets/") ||
                                        entry.name.startsWith("res/") ||
                                        entry.name == "resources.arsc"
                                )
                    ) {
                        val out = File(assetsFolder, entry.name)
                        out.parentFile.mkdirs()
                        FileOutputStream(out).use { zip.copyTo(it) }
                    }
                }
            }

            ZipInputStream(jarFile.inputStream()).use { jarIn ->
                ZipOutputStream(Files.newOutputStream(tempJarPath)).use { jarOut ->
                    generateSequence { jarIn.nextEntry }.forEach { entry ->
                        if (!entry.name.startsWith("META-INF/")) {
                            jarOut.putNextEntry(ZipEntry(entry.name))
                            jarIn.copyTo(jarOut)
                        }
                    }

                    assetsFolder.walkTopDown().forEach { file ->
                        if (file.isFile) {
                            val name = file.relativeTo(assetsFolder).path.replace("\\", "/")
                            jarOut.putNextEntry(ZipEntry(name))
                            file.inputStream().use { it.copyTo(jarOut) }
                            jarOut.closeEntry()
                        }
                    }
                }
            }

            Files.move(tempJarPath, jarFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tempJarPath)
            assetsFolder.deleteRecursively()
        }
    }
}
data class ApkInfo(
    val packageInfo: PackageInfo,
    val apkFile: ApkFile
)