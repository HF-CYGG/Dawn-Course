package com.dawncourse.core.data.repository

import com.dawncourse.core.data.local.startup.DatabaseRecoveryWebDavPathPolicy
import com.dawncourse.core.domain.model.WebDavBackupEntry
import com.dawncourse.core.domain.model.WebDavBackupSource
import java.io.StringReader
import java.net.URI
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.SAXParserFactory
import okhttp3.HttpUrl
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** 只读 DAV 目录解析。href 仅用于校验与选项映射，后续请求仍从已配置地址构造。 */
internal object WebDavDirectoryListing {
    /** 大目录无法读取时回退到已知的版本文件。 */
    const val MAX_XML_BYTES = 512 * 1024
    val historyId = Regex("[0-9a-f]{64}")
    private val supportedVersions = DatabaseRecoveryWebDavPathPolicy.VERSIONS.associateBy {
        DatabaseRecoveryWebDavPathPolicy.fileName(it)
    }

    fun sourceForFileName(name: String): WebDavBackupSource? {
        supportedVersions[name]?.let { return WebDavBackupSource.Version(it) }
        if (!name.startsWith("history_") || !name.endsWith(".json")) return null
        val id = name.removePrefix("history_").removeSuffix(".json")
        return id.takeIf(historyId::matches)?.let { WebDavBackupSource.History(it) }
    }

    fun entries(xml: String, directory: HttpUrl): List<WebDavBackupEntry> {
        val resources = parse(xml)
        require(resources.any { it.isCollection && responseUrl(directory, it.href)?.samePath(directory) == true })
        return resources.mapNotNull { resource ->
            val url = responseUrl(directory, resource.href) ?: return@mapNotNull null
            if (resource.isCollection || url.encodedPath.substringBeforeLast('/') != directory.encodedPath.trimEnd('/')) {
                return@mapNotNull null
            }
            val fileName = url.encodedPath.substringAfterLast('/')
            val source = sourceForFileName(fileName) ?: return@mapNotNull null
            WebDavBackupEntry(source, fileName, resource.lastModifiedMillis)
        }.distinctBy(WebDavBackupEntry::source)
            .sortedWith(compareByDescending<WebDavBackupEntry> { it.lastModifiedMillis }
                .thenByDescending { (it.source as? WebDavBackupSource.Version)?.version }
                .thenBy(WebDavBackupEntry::fileName))
    }

    fun hasCollection(xml: String, target: HttpUrl): Boolean = parse(xml).any {
        it.isCollection && responseUrl(target, it.href)?.samePath(target) == true
    }

    fun lastModified(value: String?): Long? = value?.let {
        runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
            .getOrNull()
    }

    private fun parse(xml: String): List<Resource> {
        // 输入已限长且解码为字符流。XML 的 DOCTYPE 关键字区分大小写，拒绝整个声明。
        require("<!DOCTYPE" !in xml)
        val handler = MultiStatusHandler()
        SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().xmlReader.apply {
            contentHandler = handler
            errorHandler = handler
            entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("禁止解析外部实体") }
        }.parse(InputSource(StringReader(xml.removePrefix("\uFEFF"))))
        return handler.resources
    }

    private fun responseUrl(target: HttpUrl, href: String): HttpUrl? {
        val uri = runCatching { URI(href) }.getOrNull() ?: return null
        if (!uri.isAbsolute && (!href.startsWith('/') || href.startsWith("//"))) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null || uri.isOpaque) return null
        // 避免 URL 解析器先折叠点段，再把超出 Depth:1 的路径当作直接子项。
        if (uri.rawPath.orEmpty().split('/').any { it.replace("%2e", ".", ignoreCase = true) in setOf(".", "..") }) return null
        return target.resolve(href)?.takeIf {
            it.scheme == target.scheme && it.host == target.host && it.port == target.port
        }
    }

    private fun HttpUrl.samePath(target: HttpUrl): Boolean =
        encodedPath.trimEnd('/') == target.encodedPath.trimEnd('/')

    private data class Resource(val href: String, val isCollection: Boolean, val lastModifiedMillis: Long?)

    private class MultiStatusHandler : DefaultHandler() {
        val resources = mutableListOf<Resource>()
        private val path = mutableListOf<String?>()
        private val text = StringBuilder()
        private var href: String? = null
        private var responseStatus: String? = null
        private var propertyStatus: String? = null
        private var sawResourceType = false
        private var isCollection = false
        private var modified: String? = null
        private var confirmedType: Boolean? = null
        private var confirmedModified: Long? = null

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            path += localName.takeIf { uri == "DAV:" }
            require(path.size <= 32 && path.first() == "multistatus") { "无效的 WebDAV 目录响应" }
            when (path) {
                response -> {
                    href = null
                    responseStatus = null
                    confirmedType = null
                    confirmedModified = null
                }
                propstat -> {
                    propertyStatus = null
                    sawResourceType = false
                    isCollection = false
                    modified = null
                }
                resourceType -> sawResourceType = true
                collection -> isCollection = true
                responseHref, responseStatusPath, propertyStatusPath, lastModifiedPath -> text.clear()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            when (path) {
                responseHref, responseStatusPath, propertyStatusPath, lastModifiedPath -> text.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            when (path) {
                responseHref -> href = text.toString().trim()
                responseStatusPath -> responseStatus = text.toString().trim()
                propertyStatusPath -> propertyStatus = text.toString().trim()
                lastModifiedPath -> modified = text.toString().trim()
                propstat -> if (propertyStatus.isSuccessful()) {
                    if (sawResourceType) confirmedType = isCollection
                    modified?.let { confirmedModified = lastModified(it) }
                }
                response -> {
                    val name = href
                    val type = confirmedType
                    if (name != null && type != null && (responseStatus == null || responseStatus.isSuccessful())) {
                        resources += Resource(name, type, confirmedModified)
                    }
                }
            }
            path.removeAt(path.lastIndex)
        }

        private fun String?.isSuccessful(): Boolean =
            this?.let { statusLine.matches(it) } == true
    }

    private val statusLine = Regex("HTTP/\\d(?:\\.\\d)?\\s+2\\d{2}(?:\\s+.*)?")
    private val response = listOf("multistatus", "response")
    private val responseHref = response + "href"
    private val responseStatusPath = response + "status"
    private val propstat = response + "propstat"
    private val propertyStatusPath = propstat + "status"
    private val resourceType = propstat + listOf("prop", "resourcetype")
    private val collection = resourceType + "collection"
    private val lastModifiedPath = propstat + listOf("prop", "getlastmodified")
}
